package com.parishod.watomatic.activity.customreplyeditor

import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import com.parishod.watomagic.viewmodel.SwipeToKillAppDetectViewModel

class CustomReplyEditorActivity : BaseActivity() {
    private var autoReplyText: TextInputEditText? = null
    private var saveAutoReplyTextBtn: Button? = null
    private var customRepliesData: CustomRepliesData? = null
    private var preferencesManager: PreferencesManager? = null
    private var watoMessageLinkBtn: TextView? = null
    private var manualRepliesCard: MaterialCardView? = null
    private var manualSettingsIcon: android.widget.ImageView? = null
    private var otherAiProviderCard: MaterialCardView? = null
    private var btnOtherAiEdit: android.widget.ImageView? = null

    // BYOK card expanded content
    private var otherAiExpandedContent: android.view.View? = null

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
                updateCardExpansionState()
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

        ViewModelProvider(this)[SwipeToKillAppDetectViewModel::class.java]

        customRepliesData = CustomRepliesData.getInstance(this)
        preferencesManager = PreferencesManager.getPreferencesInstance(this)

        autoReplyText = findViewById(R.id.autoReplyTextInputEditText)
        saveAutoReplyTextBtn = findViewById(R.id.saveCustomReplyBtn)
        watoMessageLinkBtn = findViewById(R.id.tip_wato_message)
        manualRepliesCard = findViewById(R.id.manual_replies_card)
        manualSettingsIcon = findViewById(R.id.manual_settings_icon)
        otherAiProviderCard = findViewById(R.id.other_ai_provider_card)
        btnOtherAiEdit = findViewById(R.id.btn_other_ai_edit)

        // New UI elements
        otherAiExpandedContent = findViewById(R.id.other_ai_expanded_content)

        val intent = intent
        val data = intent.data

        autoReplyText?.setText(
            if ((data != null))
                data.getQueryParameter("message")
            else
                customRepliesData?.get()
        )

        saveAutoReplyTextBtn?.setOnClickListener {
            val isAIEnabled = preferencesManager?.isOpenAIRepliesEnabled ?: false

            if (isAIEnabled && preferencesManager?.openAIApiKey.isNullOrEmpty()) {
                Toast.makeText(
                    this,
                    getString(R.string.configure_other_ai_llm_s_info),
                    Toast.LENGTH_LONG
                ).show()
                preferencesManager?.setEnableOpenAIReplies(false)
                return@setOnClickListener
            }
            preferencesManager?.setEnableOpenAIReplies(isAIEnabled)
            val setString = customRepliesData?.set(autoReplyText?.getText())
            if (setString != null) {
                this.onNavigateUp()
            }
        }

        watoMessageLinkBtn?.setOnClickListener {
            val url = getString(R.string.watomagic_wato_message_url)
            startActivity(
                Intent(Intent.ACTION_VIEW).setData(Uri.parse(url))
            )
        }

        // Manual Replies Card - Toggle to disable AI (expand/collapse only)
        manualRepliesCard?.setOnClickListener {
            preferencesManager?.setEnableOpenAIReplies(false)
            updateCardExpansionState()
        }

        // Manual Settings Icon - Navigate to edit dialog
        manualSettingsIcon?.setOnClickListener {
            showEditAutoReplyDialog()
        }

        // Initial UI state - expand the active card on launch based on saved preferences
        updateCardExpansionState()

        // Other AI Card - Toggle to enable AI with BYOK mode
        otherAiProviderCard?.setOnClickListener {
            // Enable AI mode and mark as using BYOK
            preferencesManager?.setEnableOpenAIReplies(true)

            // If no API key is configured, set a placeholder to ensure BYOK card is selected
            // The user will configure the actual API key via settings icon
            if (preferencesManager?.openAIApiKey.isNullOrEmpty()) {
                preferencesManager?.saveOpenAIApiKey("PENDING_CONFIGURATION")
            }

            updateCardExpansionState()
        }

        // Other AI Settings Icon - Navigate to configuration
        btnOtherAiEdit?.setOnClickListener {
            // First enable AI mode
            preferencesManager?.setEnableOpenAIReplies(true)

            // Open configuration
            val intent = Intent(this, OtherAiConfigurationActivity::class.java)
            otherAiConfigLauncher.launch(intent)
        }

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.custom_reply_editor_scroll_view)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        updateCardExpansionState()
    }

    private fun updateCardExpansionState() {
        val isAIEnabled = preferencesManager?.isOpenAIRepliesEnabled ?: false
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

        // Determine which card should be selected/expanded
        val isManualSelected = !isAIEnabled
        val isByokSelected = isAIEnabled

        // Update Manual Replies Card
        manualRepliesCard?.strokeWidth = if (isManualSelected) selectedStrokeWidth else unselectedStrokeWidth

        // Update Bring Your Own Key Card
        otherAiProviderCard?.strokeWidth = if (isByokSelected) selectedStrokeWidth else unselectedStrokeWidth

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

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            onBackPressed()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
