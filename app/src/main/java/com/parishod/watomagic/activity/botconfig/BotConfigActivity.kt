package com.parishod.watomagic.activity.botconfig

import android.os.Bundle as AndroidBundle
import android.net.Uri
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.parishod.watomagic.R
import com.parishod.watomagic.activity.BaseActivity
import com.parishod.watomagic.botjs.AttachmentPolicy
import com.parishod.watomagic.botjs.BotRepository
import com.parishod.watomagic.botjs.BotLogCapture
import com.parishod.watomagic.botjs.BotJsEngine
import com.parishod.watomagic.botjs.BotEnvParser
import com.parishod.watomagic.botjs.WhatsAppMediaResolver
import com.parishod.watomagic.botjs.WhatsAppStorageDiscovery
import com.parishod.watomagic.model.preferences.PreferencesManager
import com.parishod.watomagic.replyproviders.model.NotificationData
import com.parishod.watomagic.workers.AttachmentCleanupWorker
import com.parishod.watomagic.workers.BotUpdateWorker
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileReader
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.RemoteInput
import com.parishod.watomagic.NotificationWear
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class BotConfigActivity : BaseActivity() {
    private lateinit var preferencesManager: PreferencesManager
    private lateinit var botRepository: BotRepository

    private val whatsAppFolderPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            linkWhatsAppFolder(uri)
        }
    }
    
    private lateinit var enableBotSwitch: SwitchMaterial
    private lateinit var botUrlInput: TextInputEditText
    private lateinit var downloadBotButton: Button
    private lateinit var downloadProgress: ProgressBar
    private lateinit var botInfoCard: View
    private lateinit var botUrlText: TextView
    private lateinit var botHashText: TextView
    private lateinit var botLastUpdateText: TextView
    private lateinit var testBotButton: Button
    private lateinit var autoUpdateSwitch: SwitchMaterial
    private lateinit var attachmentAccessSwitch: SwitchMaterial
    private lateinit var whatsAppFolderButton: Button
    private lateinit var whatsAppFolderUnlinkButton: Button
    private lateinit var whatsAppFolderStatusText: TextView
    private lateinit var whatsAppFolderTypesText: TextView
    private lateinit var attachmentLimitsButton: Button
    private lateinit var attachmentLimitsSummary: TextView
    private var whatsAppIndexRefreshAttempted = false
    private lateinit var deleteBotButton: Button
    private lateinit var debugModeSwitch: SwitchMaterial
    private lateinit var viewLogsButton: Button
    private lateinit var testWebhookButton: Button
    private lateinit var botEnvInput: TextInputEditText

    override fun onCreate(savedInstanceState: AndroidBundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_bot_config)

        preferencesManager = PreferencesManager.getPreferencesInstance(this)
        botRepository = BotRepository(this)
        AttachmentPolicy.applyAttachmentLimits(this)

        setupToolbar()
        setupViews()
        supportFragmentManager.setFragmentResultListener(
            AttachmentLimitsDialogFragment.RESULT_KEY,
            this
        ) { _, _ ->
            AttachmentPolicy.applyAttachmentLimits(this)
            updateAttachmentLimitsSummary()
            showSuccess(getString(R.string.attachment_limits_saved))
        }
        loadBotInfo()
    }

    override fun onResume() {
        super.onResume()
        updateWhatsAppFolderStatus()
    }

    override fun onPause() {
        saveEnvVars()
        super.onPause()
    }

    private fun setupToolbar() {
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
    }

    private fun setupViews() {
        enableBotSwitch = findViewById(R.id.enableBotSwitch)
        botUrlInput = findViewById(R.id.botUrlInput)
        downloadBotButton = findViewById(R.id.downloadBotButton)
        downloadProgress = findViewById(R.id.downloadProgress)
        botInfoCard = findViewById(R.id.botInfoCard)
        botUrlText = findViewById(R.id.botUrlText)
        botHashText = findViewById(R.id.botHashText)
        botLastUpdateText = findViewById(R.id.botLastUpdateText)
        testBotButton = findViewById(R.id.testBotButton)
        autoUpdateSwitch = findViewById(R.id.autoUpdateSwitch)
        deleteBotButton = findViewById(R.id.deleteBotButton)

        enableBotSwitch.isChecked = preferencesManager.isBotJsEnabled()
        enableBotSwitch.setOnCheckedChangeListener { _, isChecked ->
            preferencesManager.setBotJsEnabled(isChecked)
            updateUIVisibility()
        }

        autoUpdateSwitch = findViewById(R.id.autoUpdateSwitch)
        autoUpdateSwitch.isChecked = preferencesManager.isBotJsAutoUpdateEnabled()
        autoUpdateSwitch.setOnCheckedChangeListener { _, isChecked ->
            preferencesManager.setBotJsAutoUpdate(isChecked)
            scheduleBotUpdateWorker(isChecked)
        }

        attachmentAccessSwitch = findViewById(R.id.attachmentAccessSwitch)
        attachmentAccessSwitch.isChecked = preferencesManager.isBotJsAttachmentAccessEnabled()
        attachmentAccessSwitch.setOnCheckedChangeListener { _, isChecked ->
            preferencesManager.setBotJsAttachmentAccessEnabled(isChecked)
            scheduleAttachmentCleanupWorker()
        }

        attachmentLimitsButton = findViewById(R.id.attachmentLimitsButton)
        attachmentLimitsSummary = findViewById(R.id.attachmentLimitsSummary)
        attachmentLimitsButton.setOnClickListener { showAttachmentLimitsDialog() }
        updateAttachmentLimitsSummary()

        whatsAppFolderButton = findViewById(R.id.whatsAppFolderButton)
        whatsAppFolderUnlinkButton = findViewById(R.id.whatsAppFolderUnlinkButton)
        whatsAppFolderStatusText = findViewById(R.id.whatsAppFolderStatusText)
        whatsAppFolderTypesText = findViewById(R.id.whatsAppFolderTypesText)
        whatsAppFolderButton.setOnClickListener { whatsAppFolderPicker.launch(null) }
        whatsAppFolderUnlinkButton.setOnClickListener { unlinkWhatsAppFolder() }
        updateWhatsAppFolderStatus()

        downloadBotButton.setOnClickListener { downloadBot() }
        testBotButton.setOnClickListener { testBot() }
        deleteBotButton.setOnClickListener { deleteBot() }

        // Debug UI
        debugModeSwitch = findViewById(R.id.debugModeSwitch)
        viewLogsButton = findViewById(R.id.viewLogsButton)
        testWebhookButton = findViewById(R.id.testWebhookButton)

        debugModeSwitch.isChecked = preferencesManager.isBotJsDebugModeEnabled()
        debugModeSwitch.setOnCheckedChangeListener { _, isChecked ->
            preferencesManager.setBotJsDebugMode(isChecked)
            BotLogCapture.setEnabled(isChecked)
            updateUIVisibility()
        }

        viewLogsButton.setOnClickListener { openLogViewer() }
        testWebhookButton.setOnClickListener { testWebhook() }

        // Inicializar BotLogCapture según preferencias
        BotLogCapture.setEnabled(preferencesManager.isBotJsDebugModeEnabled())

        // Cargar URL si existe
        preferencesManager.getBotJsUrl()?.let {
            botUrlInput.setText(it)
        }

        botEnvInput = findViewById(R.id.botEnvInput)
        botEnvInput.setText(preferencesManager.getBotJsEnvVars())
        botEnvInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveEnvVars()
        }
    }

    private fun saveEnvVars() {
        if (!::botEnvInput.isInitialized) return
        val text = botEnvInput.text?.toString() ?: ""
        preferencesManager.setBotJsEnvVars(text)
        val invalidCount = BotEnvParser.countInvalidLines(text)
        if (invalidCount > 0) {
            Snackbar.make(
                botEnvInput,
                "$invalidCount línea(s) con formato inválido (ignoradas)",
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    private fun downloadBot() {
        val url = botUrlInput.text?.toString()?.trim() ?: ""

        if (url.isEmpty()) {
            showError("Por favor ingresa una URL")
            return
        }

        if (!url.startsWith("https://")) {
            showError("Solo se permiten URLs HTTPS")
            return
        }

        downloadProgress.visibility = View.VISIBLE
        downloadBotButton.isEnabled = false

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                botRepository.downloadBot(url)
            }

            downloadProgress.visibility = View.GONE
            downloadBotButton.isEnabled = true

            if (result.isSuccess) {
                showSuccess("Bot descargado exitosamente")
                preferencesManager.setBotJsUrl(url)
                loadBotInfo()
            } else {
                showError("Error: ${result.getError()}")
            }
        }
    }

    private fun testBot() {
        val botInfo = botRepository.getInstalledBotInfo()
        if (botInfo == null) {
            showError("No hay bot instalado")
            return
        }

        // Habilitar debug temporalmente
        val wasDebugEnabled = BotLogCapture.isEnabled()
        BotLogCapture.setEnabled(true)
        BotLogCapture.clear()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    // Crear notificación de prueba
                    val testNotification = createTestNotification()

                    // Cargar código del bot
                    val jsCode = loadBotCode()

                    // Ejecutar bot
                    val botJsEngine = BotJsEngine(this@BotConfigActivity)
                    botJsEngine.initialize()
                    try {
                        val response = botJsEngine.executeBot(jsCode, testNotification)
                        Result.success(response)
                    } finally {
                        botJsEngine.cleanup()
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }

            // Restaurar modo debug
            if (!wasDebugEnabled) {
                BotLogCapture.setEnabled(false)
            }

            if (result.isSuccess) {
                showSuccess("Test exitoso. Ver logs para detalles.")
                openLogViewer()
            } else {
                showError("Test falló: ${result.exceptionOrNull()?.message}")
                openLogViewer()
            }
        }
    }

    private fun createTestNotification(): NotificationData {
        // Crear notificación dummy para testing
        // Crear un StatusBarNotification mock usando reflection
        val sbn = createMockStatusBarNotification()
        val notificationWear = NotificationWear(
            packageName = "com.whatsapp",
            pendingIntent = null,
            remoteInputs = emptyList(),
            bundle = null,
            tag = null,
            id = "test"
        )
        
        return NotificationData(
            sbn,
            notificationWear,
            "Hola, este es un mensaje de prueba",
            "Respuesta automática de prueba"
        )
    }
    
    private fun createMockStatusBarNotification(): StatusBarNotification {
        // Crear un Notification básico para testing
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        
        // Crear canal de notificación si no existe (requerido en API 26+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "test_channel",
                "Test Channel",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            notificationManager.createNotificationChannel(channel)
        }
        
        // Crear Notification con extras
        val notificationBuilder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, "test_channel")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        
        val notification = notificationBuilder
            .setContentTitle("Test WhatsApp Message")
            .setContentText("Hola, este es un mensaje de prueba")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .build()
        
        // Agregar extras al notification
        notification.extras.putCharSequence("android.title", "Test WhatsApp Message")
        notification.extras.putCharSequence("android.text", "Hola, este es un mensaje de prueba")
        notification.extras.putBoolean("android.isGroupConversation", false)
        
        // Crear StatusBarNotification usando reflection
        // Nota: StatusBarNotification no tiene constructor público en todas las versiones
        return try {
            val userHandle = android.os.Process.myUserHandle()
            val packageName = "com.whatsapp"
            val tag: String? = null
            val id = 1
            val uid = 1
            val initialPid = 1
            val postTime = System.currentTimeMillis()
            
            // Intentar con el constructor de API 24+ (que incluye postTime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val constructor = StatusBarNotification::class.java.getDeclaredConstructor(
                    String::class.java,
                    String::class.java,
                    Int::class.java,
                    String::class.java,
                    Int::class.java,
                    Int::class.java,
                    Notification::class.java,
                    android.os.UserHandle::class.java,
                    Long::class.java
                )
                constructor.isAccessible = true
                constructor.newInstance(
                    packageName,
                    tag,
                    id,
                    tag,
                    uid,
                    initialPid,
                    notification,
                    userHandle,
                    postTime
                ) as StatusBarNotification
            } else {
                // API 23 y anteriores
                @Suppress("DEPRECATION")
                val constructor = StatusBarNotification::class.java.getDeclaredConstructor(
                    String::class.java,
                    String::class.java,
                    Int::class.java,
                    String::class.java,
                    Int::class.java,
                    Int::class.java,
                    Notification::class.java,
                    android.os.UserHandle::class.java
                )
                constructor.isAccessible = true
                constructor.newInstance(
                    packageName,
                    tag,
                    id,
                    tag,
                    uid,
                    initialPid,
                    notification,
                    userHandle
                ) as StatusBarNotification
            }
        } catch (e: Exception) {
            throw IllegalStateException(
                "No se pudo crear StatusBarNotification mock. " +
                "Esto puede requerir permisos de NotificationListenerService. " +
                "Error: ${e.message}",
                e
            )
        }
    }

    private fun loadBotCode(): String {
        val botsDir = File(filesDir, "bots")
        val botFile = File(botsDir, "active-bot.js")
        return FileReader(botFile).use { it.readText() }
    }

    private fun testWebhook() {
        // Primero intentar usar la URL del bot instalado, luego la del campo de texto
        val botInfo = botRepository.getInstalledBotInfo()
        val url = botInfo?.url ?: botUrlInput.text?.toString()?.trim() ?: ""
        
        if (url.isEmpty()) {
            showError("Ingresa una URL primero")
            return
        }

        val urlSource = if (botInfo != null) "bot instalado" else "campo de texto"
        downloadProgress.visibility = View.VISIBLE

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val client = OkHttpClient()
                    val request = Request.Builder().url(url).build()
                    val response = client.newCall(request).execute()

                    if (response.isSuccessful) {
                        val body = response.body?.string()?.take(200) ?: ""
                        Result.success("HTTP ${response.code}: $body")
                    } else {
                        Result.failure(Exception("HTTP ${response.code}: ${response.message}"))
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }

            downloadProgress.visibility = View.GONE

            if (result.isSuccess) {
                showSuccess("Webhook OK (URL desde $urlSource): ${result.getOrNull()}")
            } else {
                showError("Webhook Error (URL desde $urlSource): ${result.exceptionOrNull()?.message}")
            }
        }
    }

    private fun openLogViewer() {
        val logs = BotLogCapture.getLogs()
        if (logs.isEmpty()) {
            showError("No hay logs disponibles")
            return
        }

        val logText = logs.joinToString("\n") { log ->
            val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
                .format(Date(log.timestamp))
            "[$time] [${log.level.uppercase()}] ${log.message}"
        }

        val dialogView = layoutInflater.inflate(R.layout.dialog_log_viewer, null)
        val logTextView = dialogView.findViewById<TextView>(R.id.logTextView)
        logTextView.text = logText

        AlertDialog.Builder(this)
            .setTitle("Logs de Ejecución (${logs.size})")
            .setView(dialogView)
            .setPositiveButton("Cerrar", null)
            .setNeutralButton("Limpiar") { _, _ ->
                BotLogCapture.clear()
                showSuccess("Logs limpiados")
            }
            .show()
    }

    private fun deleteBot() {
        AlertDialog.Builder(this)
            .setTitle("Eliminar Bot")
            .setMessage("¿Estás seguro de que quieres eliminar el bot instalado?")
            .setPositiveButton("Eliminar") { _, _ ->
                botRepository.deleteBot()
                preferencesManager.setBotJsUrl(null)
                preferencesManager.setBotJsEnabled(false)
                preferencesManager.setBotJsAutoUpdate(false)
                scheduleBotUpdateWorker(false)
                botUrlInput.setText("") // Limpiar campo de URL
                syncBotSwitchesWithPreferences()
                showSuccess("Bot eliminado")
                loadBotInfo()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun loadBotInfo() {
        val botInfo = botRepository.getInstalledBotInfo()
        
        if (botInfo != null) {
            botInfoCard.visibility = View.VISIBLE
            botUrlText.text = "URL: ${botInfo.url}"
            botHashText.text = "Hash: ${botInfo.hash.take(16)}..."
            
            val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            val dateStr = dateFormat.format(Date(botInfo.timestamp))
            botLastUpdateText.text = "Última actualización: $dateStr"
        } else {
            botInfoCard.visibility = View.GONE
        }
        
        updateUIVisibility()
    }

    private fun showAttachmentLimitsDialog() {
        if (supportFragmentManager.findFragmentByTag(AttachmentLimitsDialogFragment.TAG) != null) {
            return
        }
        AttachmentLimitsDialogFragment().show(
            supportFragmentManager,
            AttachmentLimitsDialogFragment.TAG
        )
    }

    private fun currentMegabytes(kind: AttachmentPolicy.Kind): Int {
        return AttachmentPolicy.toMegabytes(AttachmentPolicy.getMaxBytes(kind))
    }

    private fun updateAttachmentLimitsSummary() {
        if (!::attachmentLimitsSummary.isInitialized) return
        attachmentLimitsSummary.text = getString(
            R.string.attachment_limits_summary,
            currentMegabytes(AttachmentPolicy.Kind.IMAGE),
            currentMegabytes(AttachmentPolicy.Kind.DOCUMENT),
            currentMegabytes(AttachmentPolicy.Kind.AUDIO),
            AttachmentPolicy.toMegabytes(AttachmentPolicy.getMaxBase64Bytes())
        )
    }

    private fun linkWhatsAppFolder(uri: Uri) {
        lifecycleScope.launch {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: SecurityException) {
                showError(getString(R.string.whatsapp_folder_link_failed))
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                // Atomic discover + persist: the scan and the index write share the same lock,
                // so the UI cannot overwrite a newer index written by the worker.
                WhatsAppStorageDiscovery.discoverAndSave(this@BotConfigActivity, uri, null)
            }

            if (!result.valid) {
                releasePersistableGrant(uri)
                showError(whatsAppFolderErrorMessage(result))
                updateWhatsAppFolderStatus()
                return@launch
            }

            val previous = preferencesManager.getBotJsWhatsAppMediaTreeUri()
            if (previous != null && previous != uri.toString()) {
                releasePersistableGrant(Uri.parse(previous))
            }
            preferencesManager.setBotJsWhatsAppMediaTreeUri(uri.toString())

            updateWhatsAppFolderStatus()
            showSuccess(getString(R.string.whatsapp_folder_linked))
        }
    }

    private fun unlinkWhatsAppFolder() {
        val current = preferencesManager.getBotJsWhatsAppMediaTreeUri()
        preferencesManager.clearBotJsWhatsAppMedia()
        if (current != null) {
            releasePersistableGrant(Uri.parse(current))
        }
        updateWhatsAppFolderStatus()
        showSuccess(getString(R.string.whatsapp_folder_unlinked))
    }

    private fun releasePersistableGrant(uri: Uri) {
        try {
            contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            // The grant may already be gone.
        }
    }

    private fun whatsAppFolderErrorMessage(result: WhatsAppStorageDiscovery.DiscoveryResult): String {
        return when (result.reason) {
            WhatsAppStorageDiscovery.REASON_SELECTED_MEDIA_SUBFOLDER ->
                getString(R.string.whatsapp_folder_invalid_media_subfolder)
            WhatsAppStorageDiscovery.REASON_FOLDERS_TOO_DEEP ->
                getString(R.string.whatsapp_folder_invalid_too_deep)
            WhatsAppStorageDiscovery.REASON_BUDGET_EXHAUSTED ->
                getString(R.string.whatsapp_folder_invalid_budget)
            WhatsAppStorageDiscovery.REASON_NO_KNOWN_FOLDERS ->
                getString(R.string.whatsapp_folder_invalid_no_known_folders)
            WhatsAppStorageDiscovery.REASON_NOT_TREE_URI,
            WhatsAppStorageDiscovery.REASON_NOT_DIRECTORY,
            WhatsAppStorageDiscovery.REASON_EMPTY_TREE ->
                getString(R.string.whatsapp_folder_invalid_not_directory)
            else -> getString(R.string.whatsapp_folder_invalid_no_known_folders)
        }
    }

    private fun availableTypesSummary(index: WhatsAppStorageDiscovery.DiscoveryResult?): String {
        if (index == null) return ""
        val labels = ArrayList<String>()
        if (index.folderFor(AttachmentPolicy.Kind.IMAGE) != null) {
            labels.add(getString(R.string.whatsapp_media_type_images))
        }
        if (index.folderFor(AttachmentPolicy.Kind.DOCUMENT) != null) {
            labels.add(getString(R.string.whatsapp_media_type_documents))
        }
        if (index.folderFor(AttachmentPolicy.Kind.AUDIO) != null) {
            labels.add(getString(R.string.whatsapp_media_type_audio))
        }
        if (index.folders.containsKey(WhatsAppStorageDiscovery.KEY_VOICE_NOTES)) {
            labels.add(getString(R.string.whatsapp_media_type_voice_notes))
        }
        return if (labels.isEmpty()) {
            ""
        } else {
            getString(R.string.whatsapp_folder_types_summary, labels.joinToString(", "))
        }
    }

    private fun updateWhatsAppFolderStatus() {
        if (!::whatsAppFolderStatusText.isInitialized) return
        lifecycleScope.launch {
            // Persisted URI permissions and the cached index both hit the ContentResolver:
            // keep them off the main thread.
            val hasAccess = withContext(Dispatchers.IO) {
                WhatsAppMediaResolver(this@BotConfigActivity).hasMediaFolderAccess()
            }
            val index = if (hasAccess) {
                withContext(Dispatchers.IO) {
                    WhatsAppStorageDiscovery.loadCached(this@BotConfigActivity)
                }
            } else {
                null
            }

            renderWhatsAppFolderStatus(hasAccess, index)

            if (hasAccess && index == null && !whatsAppIndexRefreshAttempted) {
                whatsAppIndexRefreshAttempted = true
                val refreshed = withContext(Dispatchers.IO) {
                    WhatsAppStorageDiscovery.load(this@BotConfigActivity)
                }
                renderWhatsAppFolderStatus(hasAccess = true, index = refreshed)
            }
        }
    }

    private fun renderWhatsAppFolderStatus(
        hasAccess: Boolean,
        index: WhatsAppStorageDiscovery.DiscoveryResult?
    ) {
        if (isFinishing || isDestroyed) return
        if (hasAccess) {
            whatsAppFolderStatusText.text = getString(
                R.string.whatsapp_folder_status_linked,
                index?.availableKindCount() ?: 0
            )
            val summary = availableTypesSummary(index)
            whatsAppFolderTypesText.text = summary
            whatsAppFolderTypesText.isVisible = summary.isNotEmpty()
            whatsAppFolderButton.text = getString(R.string.whatsapp_folder_relink)
            whatsAppFolderUnlinkButton.isVisible = true
        } else {
            whatsAppFolderStatusText.text = getString(R.string.whatsapp_folder_status_none)
            whatsAppFolderTypesText.isVisible = false
            whatsAppFolderButton.text = getString(R.string.whatsapp_folder_select)
            whatsAppFolderUnlinkButton.isVisible = false
        }
    }

    /**
     * Mirrors the persisted bot preferences into the switches, so the UI can never keep
     * showing "bot enabled" (or auto-update on) after the state was reset elsewhere, for
     * example by {@code deleteBot()}.
     */
    private fun syncBotSwitchesWithPreferences() {
        val enabled = preferencesManager.isBotJsEnabled()
        if (enableBotSwitch.isChecked != enabled) {
            enableBotSwitch.isChecked = enabled
        }
        val autoUpdate = preferencesManager.isBotJsAutoUpdateEnabled()
        if (autoUpdateSwitch.isChecked != autoUpdate) {
            autoUpdateSwitch.isChecked = autoUpdate
        }
        updateUIVisibility()
    }

    private fun updateUIVisibility() {
        val isEnabled = enableBotSwitch.isChecked
        val hasBot = botRepository.getInstalledBotInfo() != null
        
        botInfoCard.visibility = if (hasBot) View.VISIBLE else View.GONE
        testBotButton.isEnabled = isEnabled && hasBot
        deleteBotButton.isEnabled = hasBot
        autoUpdateSwitch.isEnabled = hasBot
    }

    private fun scheduleBotUpdateWorker(enabled: Boolean) {
        val workManager = WorkManager.getInstance(this)
        
        // Cancelar trabajo existente
        workManager.cancelUniqueWork(BotUpdateWorker.WORK_NAME)
        
        if (enabled) {
            // Programar actualización periódica cada 6 horas
            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.UNMETERED) // WiFi
                .setRequiresBatteryNotLow(true)
                .build()
            
            val workRequest = PeriodicWorkRequestBuilder<BotUpdateWorker>(
                6, TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()
            
            workManager.enqueueUniquePeriodicWork(
                BotUpdateWorker.WORK_NAME,
                androidx.work.ExistingPeriodicWorkPolicy.KEEP,
                workRequest
            )
        }
    }

    private fun scheduleAttachmentCleanupWorker() {
        if (preferencesManager.isBotJsAttachmentAccessEnabled()) {
            AttachmentCleanupWorker.schedule(this)
        } else {
            AttachmentCleanupWorker.cancel(this)
        }
    }

    private fun showError(message: String) {
        Snackbar.make(findViewById(android.R.id.content), message, Snackbar.LENGTH_LONG).show()
    }

    private fun showSuccess(message: String) {
        Snackbar.make(findViewById(android.R.id.content), message, Snackbar.LENGTH_SHORT).show()
    }
}

