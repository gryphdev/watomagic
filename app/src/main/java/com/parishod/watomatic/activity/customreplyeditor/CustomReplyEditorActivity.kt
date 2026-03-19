package com.parishod.watomagic.activity.customreplyeditor

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.parishod.watomagic.R
import com.parishod.watomagic.activity.BaseActivity
import com.parishod.watomagic.model.CustomRepliesData
import com.parishod.watomagic.model.preferences.PreferencesManager
import com.parishod.watomagic.utils.UnsavedChangesDialog
import com.parishod.watomagic.viewmodel.SwipeToKillAppDetectViewModel

class CustomReplyEditorActivity : BaseActivity() {
    companion object {
        private const val REPLY_METHOD_MANUAL = "manual"
        private const val REPLY_METHOD_BYOK = "byok"
    }

    private var autoReplyText: TextInputEditText? = null
    private var saveAutoReplyTextBtn: Button? = null
    private var customRepliesData: CustomRepliesData? = null
    private var preferencesManager: PreferencesManager? = null
    private var watoMessageLinkBtn: TextView? = null
    private var manualRepliesCard: MaterialCardView? = null
    private var manualSettingsIcon: android.widget.ImageView? = null
    private var manualCheckIcon: android.widget.ImageView? = null
    private var otherAiProviderCard: MaterialCardView? = null
    private var btnOtherAiEdit: android.widget.ImageView? = null
    private var otherAiCheckIcon: android.widget.ImageView? = null

    // BYOK card expanded content
    private var otherAiExpandedContent: android.view.View? = null

    private var selectedReplyMethod = REPLY_METHOD_MANUAL
    private var initialSelectedReplyMethod = REPLY_METHOD_MANUAL

    private val otherAiConfigLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val data = result.data
            if (data != null) {
                val provider = data.getStringExtra("provider")
                val apiKey = data.getStringExtra("apiKey")
                val model = data.getStringExtra("model")
                val systemPrompt = data.getStringExtra("systemPrompt")
                val baseUrl = data.getStringExtra("baseUrl")

                if (apiKey != null) preferencesManager?.saveOpenAIApiKey(apiKey)
                if (provider != null) preferencesManager?.saveOpenApiSource(provider)
                if (model != null) preferencesManager?.saveSelectedOpenAIModel(model)
                if (systemPrompt != null) preferencesManager?.saveOpenAICustomPrompt(systemPrompt)
                if (baseUrl != null) preferencesManager?.saveCustomOpenAIApiUrl(baseUrl)

                Toast.makeText(this, "AI Configuration Saved", Toast.LENGTH_SHORT).show()
                preferencesManager?.setEnableByokReplies(true)
                selectedReplyMethod = REPLY_METHOD_BYOK
                updateCardExpansionState(REPLY_METHOD_BYOK)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_custom_reply_editor)

        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        // Setup back button handler for unsaved selection changes
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Check if selection has changed
                if (hasSelectionChanged()) {
                    showUnsavedChangesDialog()
                } else {
                    // Default behavior - remove callback and trigger back
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        ViewModelProvider(this)[SwipeToKillAppDetectViewModel::class.java]

        customRepliesData = CustomRepliesData.getInstance(this)
        preferencesManager = PreferencesManager.getPreferencesInstance(this)

        initializeViews()
        setupClickListeners()
        handleDeepLink()

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.custom_reply_editor_scroll_view)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        // Restore the saved reply method and update UI
        restoreSelectedReplyMethod()
    }

    private fun initializeViews() {
        autoReplyText = findViewById(R.id.autoReplyTextInputEditText)
        saveAutoReplyTextBtn = findViewById(R.id.saveCustomReplyBtn)
        watoMessageLinkBtn = findViewById(R.id.tip_wato_message)
        manualRepliesCard = findViewById(R.id.manual_replies_card)
        manualSettingsIcon = findViewById(R.id.manual_settings_icon)
        manualCheckIcon = findViewById(R.id.manual_check_icon)
        otherAiProviderCard = findViewById(R.id.other_ai_provider_card)
        btnOtherAiEdit = findViewById(R.id.btn_other_ai_edit)
        otherAiCheckIcon = findViewById(R.id.other_ai_check_icon)

        // Expanded content views
        otherAiExpandedContent = findViewById(R.id.other_ai_expanded_content)
    }

    private fun handleDeepLink() {
        val intent = intent
        val data = intent.data

        autoReplyText?.setText(
            if ((data != null))
                data.getQueryParameter("message")
            else
                customRepliesData?.get() ?: ""
        )
    }

    private fun setupClickListeners() {
        saveAutoReplyTextBtn?.setOnClickListener {
            handleSaveClick()
        }

        watoMessageLinkBtn?.setOnClickListener {
            val url = getString(R.string.watomagic_wato_message_url)
            startActivity(
                Intent(Intent.ACTION_VIEW).setData(Uri.parse(url))
            )
        }

        // Manual Replies Card - Select this reply method
        manualRepliesCard?.setOnClickListener {
            selectReplyMethod(REPLY_METHOD_MANUAL)
        }

        // Manual Settings Icon - Edit manual reply
        manualSettingsIcon?.setOnClickListener {
            showEditAutoReplyDialog()
        }

        // Other AI Card - Select BYOK method
        otherAiProviderCard?.setOnClickListener {
            selectReplyMethod(REPLY_METHOD_BYOK)
        }

        // Other AI Settings Icon - Navigate to configuration
        btnOtherAiEdit?.setOnClickListener {
            val intent = Intent(this, OtherAiConfigurationActivity::class.java)
            otherAiConfigLauncher.launch(intent)
        }
    }

    /**
     * Centralized method to select a reply method and update UI
     */
    private fun selectReplyMethod(method: String) {
        Log.d("CustomReplyEditor", "selectReplyMethod reply method: $method")
        selectedReplyMethod = method

        // Update UI to reflect the selection
        updateCardExpansionState(method)
    }

    private fun getSelectedReplyMethod(): String {
        if (preferencesManager?.isByokRepliesEnabled == true) {
            return REPLY_METHOD_BYOK
        }
        return REPLY_METHOD_MANUAL
    }

    /**
     * Restore the previously selected reply method from preferences
     */
    private fun restoreSelectedReplyMethod() {
        val savedMethod = getSelectedReplyMethod()
        selectedReplyMethod = savedMethod
        Log.d("CustomReplyEditor", "Restoring selected reply method: $savedMethod")

        // Save initial selection state for unsaved changes detection
        initialSelectedReplyMethod = savedMethod

        // Update UI
        selectReplyMethod(savedMethod)
    }

    /**
     * Validate and save the selected reply method configuration
     */
    private fun handleSaveClick() {
        val selectedMethod = selectedReplyMethod

        // Validate the selected method is properly configured
        when (selectedMethod) {
            REPLY_METHOD_MANUAL -> {
                // Validate manual reply text
                val replyText = autoReplyText?.text
                if (!CustomRepliesData.isValidCustomReply(replyText)) {
                    Toast.makeText(
                        this,
                        "Please enter a valid auto reply message",
                        Toast.LENGTH_SHORT
                    ).show()
                    return
                }
                // Save manual reply
                customRepliesData?.set(replyText)
                preferencesManager?.setEnableByokReplies(false)
            }
            REPLY_METHOD_BYOK -> {
                // Validate BYOK configuration
                val apiKey = preferencesManager?.openAIApiKey
                if (apiKey.isNullOrEmpty() || apiKey == "PENDING_CONFIGURATION") {
                    Toast.makeText(
                        this,
                        "Please configure your AI provider settings",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                preferencesManager?.setEnableByokReplies(true)
            }
        }

        // Save successful, update initial selection to prevent unsaved changes dialog
        initialSelectedReplyMethod = selectedReplyMethod

        // Navigate back
        onNavigateUp()
    }

    private fun updateCardExpansionState(selectedMethod: String) {
        Log.d("CustomReplyEditor", "updateCardExpansionState reply method: $selectedMethod")
        val hasApiKey = !preferencesManager?.openAIApiKey.isNullOrEmpty() &&
                        preferencesManager?.openAIApiKey != "PENDING_CONFIGURATION"

        // Stroke widths for selection state
        val selectedStrokeWidth = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            2f,
            resources.displayMetrics
        ).toInt()
        val unselectedStrokeWidth = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            1f,
            resources.displayMetrics
        ).toInt()

        // Get colors for stroke
        val primaryColor = getThemeColor(androidx.appcompat.R.attr.colorPrimary)
        val defaultStrokeColor = 0xFF38383A.toInt() // Gray color for unselected

        // Determine which card is selected based on saved preference
        val isManualSelected = selectedMethod == REPLY_METHOD_MANUAL
        val isByokSelected = selectedMethod == REPLY_METHOD_BYOK

        // Update Manual Replies Card
        manualRepliesCard?.apply {
            strokeWidth = if (isManualSelected) selectedStrokeWidth else unselectedStrokeWidth
            strokeColor = if (isManualSelected) primaryColor else defaultStrokeColor
        }
        // Show/hide manual check icon
        manualCheckIcon?.visibility = if (isManualSelected) android.view.View.VISIBLE else android.view.View.GONE

        // Show/hide manual expanded content (text input)
        if (isManualSelected) {
            autoReplyText?.visibility = android.view.View.VISIBLE
            autoReplyText?.setText(customRepliesData?.get())
        } else {
            autoReplyText?.visibility = android.view.View.GONE
        }

        // Update Bring Your Own Key Card
        otherAiProviderCard?.apply {
            strokeWidth = if (isByokSelected) selectedStrokeWidth else unselectedStrokeWidth
            strokeColor = if (isByokSelected) primaryColor else defaultStrokeColor
        }
        // Show/hide BYOK check icon
        otherAiCheckIcon?.visibility = if (isByokSelected) android.view.View.VISIBLE else android.view.View.GONE

        if (isByokSelected) {
            // Show expanded content for BYOK
            otherAiExpandedContent?.visibility = android.view.View.VISIBLE

            // Update status text based on configuration
            if (hasApiKey) {
                // Configured - API key is set
                findViewById<TextView>(R.id.other_ai_status_text)?.apply {
                    text = "Status: Configured"
                    setTextColor(0xFF34C759.toInt()) // Green for configured
                }
            } else {
                // Not configured - API key not set or pending
                findViewById<TextView>(R.id.other_ai_status_text)?.apply {
                    text = "Status: Not Configured"
                    setTextColor(0xFFFF453A.toInt()) // Red for not configured
                }
            }
        } else {
            // Collapse BYOK card when not selected
            otherAiExpandedContent?.visibility = android.view.View.GONE
        }
    }

    private fun getThemeColor(attr: Int): Int {
        val typedValue = TypedValue()
        theme.resolveAttribute(attr, typedValue, true)
        return typedValue.data
    }

    private fun showEditAutoReplyDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_edit_auto_reply, null)
        val editText = dialogView.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.dialog_auto_reply_edit_text)

        // Set current text
        editText?.setText(customRepliesData?.get())

        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.mainAutoReplyLabel))
            .setView(dialogView)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val newText = editText?.text
                if (CustomRepliesData.isValidCustomReply(newText)) {
                    customRepliesData?.set(newText)
                    autoReplyText?.setText(newText)
                    Toast.makeText(this, "Auto reply updated", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Invalid auto reply text", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(getString(android.R.string.cancel), null)
            .create()

        dialog.show()

        // Request focus and show keyboard
        editText?.requestFocus()
        editText?.postDelayed({
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(editText, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }, 100)
    }

    /**
     * Check if the current selection has changed from the initial selection
     */
    private fun hasSelectionChanged(): Boolean {
        val changed = selectedReplyMethod != initialSelectedReplyMethod
        Log.d("CustomReplyEditor", "hasSelectionChanged: $changed (current: $selectedReplyMethod, initial: $initialSelectedReplyMethod)")
        return changed
    }

    /**
     * Show a dialog to confirm discarding unsaved selection changes
     */
    private fun showUnsavedChangesDialog() {
        UnsavedChangesDialog.show(
            context = this,
            onDiscard = {
                // Reset selection to initial state and navigate back
                finish()
            }
        )
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
