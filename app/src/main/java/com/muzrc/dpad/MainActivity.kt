package com.muzrc.dpad

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.muzrc.dpad.data.DpadPrefs
import com.muzrc.dpad.databinding.ActivityMainBinding
import com.muzrc.dpad.service.DpadAccessibilityService
import com.muzrc.dpad.ui.AppPickerDialog
import com.muzrc.dpad.updater.InstallLaunchResult
import com.muzrc.dpad.updater.UpdateInfo
import com.muzrc.dpad.updater.UpdateManager
import com.muzrc.dpad.updater.UpdateState
import com.muzrc.dpad.voice.CloudTranscriber
import com.muzrc.dpad.voice.GeminiLiveClient
import com.muzrc.dpad.voice.MediaProjectionRequestActivity
import com.muzrc.dpad.voice.TranscriptStateHolder
import com.muzrc.dpad.voice.TranscriptUiState
import com.muzrc.dpad.voice.VoiceTranscriptService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: DpadPrefs

    private var isUpdatingUiFromState = false
    private var pendingDownloadAfterNotifPerm: UpdateInfo? = null
    private var autoInstallHandledForPath: String? = null

    private val requestNotificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        val pendingInfo = pendingDownloadAfterNotifPerm
        pendingDownloadAfterNotifPerm = null
        if (pendingInfo != null) {
            UpdateManager.startBackgroundDownload(this, pendingInfo)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = DpadPrefs(this)

        setupStaticInfo()
        setupRemoteControls()
        setupAppearanceSliders()
        setupAutoShowControls()
        setupVoiceTranscriptControls()
        setupUpdaterControls()
        observeUpdateState()
        observeVoiceTranscriptState()

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        UpdateManager.isMainActivityInForeground = true
        DpadAccessibilityService.onStateChangedListener = {
            runOnUiThread { refreshServiceAndSwitchUi() }
        }
        refreshServiceAndSwitchUi()
        refreshSelectedAppsSummary()
        checkPendingAutoInstallOnResume()
    }

    override fun onPause() {
        UpdateManager.isMainActivityInForeground = false
        DpadAccessibilityService.onStateChangedListener = null
        super.onPause()
    }

    private fun setupStaticInfo() {
        binding.tvVersion.text = getString(
            R.string.version_format,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        binding.tvAndroidStatus.text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getString(R.string.android_supported_dpad)
        } else {
            getString(R.string.android_limited_dpad)
        }
        binding.btnOpenAccessibility.setOnClickListener {
            openAccessibilitySettings()
        }
    }

    private fun setupRemoteControls() {
        binding.switchOverlay.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUiFromState) return@setOnCheckedChangeListener
            if (isChecked && !DpadAccessibilityService.isRunning) {
                Toast.makeText(
                    this,
                    getString(R.string.accessibility_needed_toast),
                    Toast.LENGTH_LONG
                ).show()
                isUpdatingUiFromState = true
                binding.switchOverlay.isChecked = false
                isUpdatingUiFromState = false
                openAccessibilitySettings()
                return@setOnCheckedChangeListener
            }
            if (!DpadAccessibilityService.setOverlayEnabled(isChecked)) {
                prefs.isOverlayEnabled = isChecked
            }
        }

        binding.switchMinimized.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUiFromState) return@setOnCheckedChangeListener
            prefs.isMinimized = isChecked
        }

        binding.btnResetPosition.setOnClickListener {
            prefs.overlayX = 40
            prefs.overlayY = 260
            prefs.captionX = 24
            prefs.captionY = 120
            if (DpadAccessibilityService.isOverlayCurrentlyVisible) {
                DpadAccessibilityService.setOverlayEnabled(false)
                DpadAccessibilityService.setOverlayEnabled(true)
            }
            Toast.makeText(this, getString(R.string.toast_position_reset), Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupAppearanceSliders() {
        val initialScale = prefs.overlayScalePercent.coerceIn(65, 145)
        val initialAlpha = prefs.overlayAlphaPercent.coerceIn(30, 100)
        val initialRepeat = snapToStep(prefs.autoRepeatIntervalMs.toInt(), 60, 300, 10)

        binding.sliderSize.value = initialScale.toFloat()
        binding.tvSizeLabel.text = getString(R.string.label_remote_size, initialScale)
        binding.sliderSize.addOnChangeListener { _, value, fromUser ->
            val intVal = value.roundToInt().coerceIn(65, 145)
            binding.tvSizeLabel.text = getString(R.string.label_remote_size, intVal)
            if (fromUser) {
                prefs.overlayScalePercent = intVal
            }
        }

        binding.sliderAlpha.value = initialAlpha.toFloat()
        binding.tvAlphaLabel.text = getString(R.string.label_remote_alpha, initialAlpha)
        binding.sliderAlpha.addOnChangeListener { _, value, fromUser ->
            val intVal = value.roundToInt().coerceIn(30, 100)
            binding.tvAlphaLabel.text = getString(R.string.label_remote_alpha, intVal)
            if (fromUser) {
                prefs.overlayAlphaPercent = intVal
            }
        }

        binding.sliderRepeat.value = initialRepeat.toFloat()
        binding.tvRepeatLabel.text = getString(R.string.label_repeat_speed, initialRepeat)
        binding.sliderRepeat.addOnChangeListener { _, value, fromUser ->
            val intVal = snapToStep(value.roundToInt(), 60, 300, 10)
            binding.tvRepeatLabel.text = getString(R.string.label_repeat_speed, intVal)
            if (fromUser) {
                prefs.autoRepeatIntervalMs = intVal.toLong()
            }
        }

        binding.switchShowVolume.isChecked = prefs.showVolumeButtons
        binding.switchShowVolume.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUiFromState) {
                prefs.showVolumeButtons = isChecked
            }
        }

        binding.switchHaptic.isChecked = prefs.hapticFeedbackEnabled
        binding.switchHaptic.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUiFromState) {
                prefs.hapticFeedbackEnabled = isChecked
            }
        }
    }

    private fun setupAutoShowControls() {
        binding.switchAutoShow.isChecked = prefs.autoShowMode
        binding.switchAutoShow.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingUiFromState) return@setOnCheckedChangeListener
            prefs.autoShowMode = isChecked
            if (isChecked && prefs.targetPackages.isEmpty()) {
                openAppPicker()
            }
        }

        binding.btnPickApps.setOnClickListener {
            openAppPicker()
        }
    }

    // --- Phase 4 & 5: Real-Time Voice Transcript (Gemini Live WS + Android SpeechRecognizer + REST) ---

    private fun setupVoiceTranscriptControls() {
        val initialEngineChip = when (prefs.transcriptEngine) {
            DpadPrefs.ENGINE_GEMINI_LIVE -> R.id.chipEngineLive
            DpadPrefs.ENGINE_SPEECH_RECOGNIZER -> R.id.chipEngineSpeech
            DpadPrefs.ENGINE_REST_CHUNK -> R.id.chipEngineRest
            else -> R.id.chipEngineHybrid
        }
        binding.chipGroupEngine.check(initialEngineChip)
        binding.chipGroupEngine.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val nextEngine = when (checkedId) {
                R.id.chipEngineLive -> DpadPrefs.ENGINE_GEMINI_LIVE
                R.id.chipEngineSpeech -> DpadPrefs.ENGINE_SPEECH_RECOGNIZER
                R.id.chipEngineRest -> DpadPrefs.ENGINE_REST_CHUNK
                else -> DpadPrefs.ENGINE_HYBRID
            }
            if (prefs.transcriptEngine != nextEngine) {
                saveCurrentApiKeyFields(silent = true)
                prefs.transcriptEngine = nextEngine
                refreshVoiceEngineVisibility()
                binding.tvApiTestStatus.visibility = View.GONE
            }
        }

        val isGroq = prefs.cloudProvider == DpadPrefs.PROVIDER_GROQ
        binding.toggleProvider.check(if (isGroq) R.id.btnProviderGroq else R.id.btnProviderGemini)
        refreshProviderFields()

        binding.toggleProvider.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val newProvider = if (checkedId == R.id.btnProviderGroq) {
                DpadPrefs.PROVIDER_GROQ
            } else {
                DpadPrefs.PROVIDER_GEMINI
            }
            if (prefs.cloudProvider != newProvider) {
                saveCurrentApiKeyFields(silent = true)
                prefs.cloudProvider = newProvider
                refreshProviderFields()
                refreshVoiceEngineVisibility()
                binding.tvApiTestStatus.visibility = View.GONE
            }
        }

        binding.btnSaveApiKey.setOnClickListener {
            saveCurrentApiKeyFields(silent = false)
        }

        binding.btnTestApiKey.setOnClickListener {
            saveCurrentApiKeyFields(silent = true)
            val provider = prefs.cloudProvider
            val key = prefs.getActiveApiKey()
            val model = prefs.getActiveModel()
            val liveModel = prefs.geminiLiveModel
            val effectiveEngine = prefs.resolveEffectiveEngine()

            if (effectiveEngine == DpadPrefs.ENGINE_SPEECH_RECOGNIZER && key.isBlank()) {
                val available = SpeechRecognizer.isRecognitionAvailable(this)
                binding.tvApiTestStatus.visibility = View.VISIBLE
                binding.tvApiTestStatus.setTextColor(
                    ContextCompat.getColor(
                        this,
                        if (available) R.color.accent_ok else R.color.status_error
                    )
                )
                binding.tvApiTestStatus.text = getString(
                    if (available) R.string.speech_test_available else R.string.speech_test_unavailable
                )
                return@setOnClickListener
            }

            if (key.isBlank()) {
                Toast.makeText(this, getString(R.string.toast_api_key_missing), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            binding.tvApiTestStatus.visibility = View.VISIBLE
            binding.tvApiTestStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_primary))
            binding.tvApiTestStatus.text = getString(R.string.api_test_testing)
            binding.btnTestApiKey.isEnabled = false

            val shouldTestLiveWs = provider == DpadPrefs.PROVIDER_GEMINI &&
                (prefs.transcriptEngine == DpadPrefs.ENGINE_GEMINI_LIVE ||
                    prefs.transcriptEngine == DpadPrefs.ENGINE_HYBRID)

            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    if (shouldTestLiveWs) {
                        GeminiLiveClient.testHandshake(key, liveModel)
                    } else {
                        CloudTranscriber.testConnection(provider, key, model)
                    }
                }
                binding.btnTestApiKey.isEnabled = true
                res.onSuccess { label ->
                    binding.tvApiTestStatus.setTextColor(
                        ContextCompat.getColor(this@MainActivity, R.color.accent_ok)
                    )
                    binding.tvApiTestStatus.text = getString(R.string.api_test_success, label)
                }.onFailure { err ->
                    binding.tvApiTestStatus.setTextColor(
                        ContextCompat.getColor(this@MainActivity, R.color.status_error)
                    )
                    binding.tvApiTestStatus.text = getString(
                        R.string.api_test_failed,
                        err.localizedMessage ?: "Ralat rangkaian"
                    )
                }
            }
        }

        val initialLangBtn = when (prefs.speechLanguage) {
            DpadPrefs.SPEECH_LANG_MS -> R.id.btnLangMs
            DpadPrefs.SPEECH_LANG_EN -> R.id.btnLangEn
            else -> R.id.btnLangAuto
        }
        binding.toggleSpeechLang.check(initialLangBtn)
        binding.toggleSpeechLang.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            prefs.speechLanguage = when (checkedId) {
                R.id.btnLangMs -> DpadPrefs.SPEECH_LANG_MS
                R.id.btnLangEn -> DpadPrefs.SPEECH_LANG_EN
                else -> DpadPrefs.SPEECH_LANG_AUTO
            }
        }

        val isAppAudio = prefs.transcriptSource == DpadPrefs.SOURCE_APP_AUDIO
        binding.toggleAudioSource.check(if (isAppAudio) R.id.btnSourceAppAudio else R.id.btnSourceMic)
        binding.toggleAudioSource.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            prefs.transcriptSource = if (checkedId == R.id.btnSourceAppAudio) {
                DpadPrefs.SOURCE_APP_AUDIO
            } else {
                DpadPrefs.SOURCE_MIC
            }
            refreshVoiceEngineVisibility()
        }

        val isTranslate = prefs.transcriptMode == DpadPrefs.MODE_TRANSLATE_MS
        binding.toggleTranscriptMode.check(
            if (isTranslate) R.id.btnModeTranslateMs else R.id.btnModeTranscribe
        )
        binding.toggleTranscriptMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            prefs.transcriptMode = if (checkedId == R.id.btnModeTranslateMs) {
                DpadPrefs.MODE_TRANSLATE_MS
            } else {
                DpadPrefs.MODE_TRANSCRIBE
            }
            refreshVoiceEngineVisibility()
        }

        val initialChunk = prefs.transcriptChunkSeconds.coerceIn(2, 8)
        binding.sliderChunkSeconds.value = initialChunk.toFloat()
        binding.tvChunkSecondsLabel.text = getString(R.string.label_chunk_seconds, initialChunk)
        binding.sliderChunkSeconds.addOnChangeListener { _, value, fromUser ->
            val intVal = value.roundToInt().coerceIn(2, 8)
            binding.tvChunkSecondsLabel.text = getString(R.string.label_chunk_seconds, intVal)
            if (fromUser) {
                prefs.transcriptChunkSeconds = intVal
            }
        }

        val initialFont = prefs.captionFontSizeSp.coerceIn(12, 24)
        binding.sliderCaptionFont.value = initialFont.toFloat()
        binding.tvCaptionFontLabel.text = getString(R.string.label_caption_font_size, initialFont)
        binding.sliderCaptionFont.addOnChangeListener { _, value, fromUser ->
            val intVal = value.roundToInt().coerceIn(12, 24)
            binding.tvCaptionFontLabel.text = getString(R.string.label_caption_font_size, intVal)
            if (fromUser) {
                prefs.captionFontSizeSp = intVal
            }
        }

        binding.switchAutoCopy.isChecked = prefs.autoCopyTranscript
        binding.switchAutoCopy.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUiFromState) {
                prefs.autoCopyTranscript = isChecked
            }
        }

        binding.btnToggleVoiceTranscript.setOnClickListener {
            if (TranscriptStateHolder.state.value.isRunning) {
                VoiceTranscriptService.stop(this)
                return@setOnClickListener
            }

            saveCurrentApiKeyFields(silent = true)
            if (prefs.requiresApiKey() && prefs.getActiveApiKey().isBlank()) {
                Toast.makeText(this, getString(R.string.toast_api_key_missing), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            MediaProjectionRequestActivity.launch(this, prefs.transcriptSource)
        }

        refreshVoiceEngineVisibility()
    }

    private fun refreshProviderFields() {
        val isGroq = prefs.cloudProvider == DpadPrefs.PROVIDER_GROQ
        binding.tilApiKey.hint = getString(
            if (isGroq) R.string.hint_groq_api_key else R.string.hint_gemini_api_key
        )
        binding.etApiKey.setText(if (isGroq) prefs.groqApiKey else prefs.geminiApiKey)
        binding.etModelName.setText(if (isGroq) prefs.groqModel else prefs.geminiModel)
        binding.etLiveModelName.setText(prefs.geminiLiveModel)
    }

    private fun refreshVoiceEngineVisibility() {
        val isGroq = prefs.cloudProvider == DpadPrefs.PROVIDER_GROQ
        val engine = prefs.transcriptEngine
        val effective = prefs.resolveEffectiveEngine()

        val showLiveModel = !isGroq && engine != DpadPrefs.ENGINE_REST_CHUNK
        binding.tilLiveModelName.visibility = if (showLiveModel) View.VISIBLE else View.GONE

        val showRestModel = isGroq || engine == DpadPrefs.ENGINE_REST_CHUNK
        binding.tilModelName.visibility = if (showRestModel) View.VISIBLE else View.GONE

        val showSpeechLang = engine == DpadPrefs.ENGINE_HYBRID ||
            engine == DpadPrefs.ENGINE_SPEECH_RECOGNIZER
        binding.tvSpeechLangLabel.visibility = if (showSpeechLang) View.VISIBLE else View.GONE
        binding.toggleSpeechLang.visibility = if (showSpeechLang) View.VISIBLE else View.GONE

        val showChunkSlider = effective == DpadPrefs.ENGINE_REST_CHUNK
        binding.tvChunkSecondsLabel.visibility = if (showChunkSlider) View.VISIBLE else View.GONE
        binding.sliderChunkSeconds.visibility = if (showChunkSlider) View.VISIBLE else View.GONE

        val showGroqHint = isGroq && prefs.transcriptMode == DpadPrefs.MODE_TRANSLATE_MS
        binding.tvGroqTranslateHint.visibility = if (showGroqHint) View.VISIBLE else View.GONE

        binding.tvEngineHint.text = when (effective) {
            DpadPrefs.ENGINE_SPEECH_RECOGNIZER -> {
                if (prefs.transcriptMode == DpadPrefs.MODE_TRANSLATE_MS) {
                    getString(R.string.engine_hint_speech_no_translate)
                } else {
                    getString(R.string.engine_hint_speech_active)
                }
            }
            DpadPrefs.ENGINE_GEMINI_LIVE -> {
                if (prefs.transcriptSource == DpadPrefs.SOURCE_APP_AUDIO) {
                    getString(R.string.engine_hint_live_tv)
                } else {
                    getString(R.string.engine_hint_live_mic)
                }
            }
            else -> getString(R.string.engine_hint_rest_active)
        }
    }

    private fun saveCurrentApiKeyFields(silent: Boolean) {
        val key = binding.etApiKey.text?.toString()?.trim().orEmpty()
        val model = binding.etModelName.text?.toString()?.trim().orEmpty()
        val liveModel = binding.etLiveModelName.text?.toString()?.trim().orEmpty()
        if (prefs.cloudProvider == DpadPrefs.PROVIDER_GROQ) {
            prefs.groqApiKey = key
            prefs.groqModel = model.ifEmpty { DpadPrefs.DEFAULT_GROQ_MODEL }
        } else {
            prefs.geminiApiKey = key
            prefs.geminiModel = model.ifEmpty { DpadPrefs.DEFAULT_GEMINI_MODEL }
            prefs.geminiLiveModel = liveModel.ifEmpty { DpadPrefs.DEFAULT_GEMINI_LIVE_MODEL }
        }
        if (!silent) {
            Toast.makeText(this, getString(R.string.toast_api_key_saved), Toast.LENGTH_SHORT).show()
        }
    }

    private fun observeVoiceTranscriptState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TranscriptStateHolder.state.collect { state ->
                    renderVoiceTranscriptState(state)
                }
            }
        }
    }

    private fun renderVoiceTranscriptState(state: TranscriptUiState) {
        binding.btnToggleVoiceTranscript.text = getString(
            if (state.isRunning) {
                R.string.btn_stop_voice_transcript
            } else {
                R.string.btn_start_voice_transcript
            }
        )

        val previewText = when {
            state.displayTranscript.isNotBlank() -> state.displayTranscript
            !state.errorMessage.isNullOrBlank() -> state.errorMessage
            state.isRunning && state.statusDetail.isNotBlank() -> state.statusDetail
            state.isRunning -> getString(R.string.caption_status_listening)
            else -> ""
        }

        if (previewText.isBlank()) {
            binding.tvLiveTranscriptPreview.visibility = View.GONE
        } else {
            binding.tvLiveTranscriptPreview.visibility = View.VISIBLE
            binding.tvLiveTranscriptPreview.text = previewText
        }
    }

    private fun openAppPicker() {
        AppPickerDialog.show(
            context = this,
            scope = lifecycleScope,
            initiallySelected = prefs.targetPackages
        ) { selectedSet ->
            prefs.targetPackages = selectedSet
            refreshSelectedAppsSummary()
        }
    }

    private fun refreshSelectedAppsSummary() {
        val count = prefs.targetPackages.size
        binding.tvSelectedAppsSummary.text = if (count == 0) {
            getString(R.string.auto_show_none_selected)
        } else {
            getString(R.string.auto_show_count_selected, count)
        }
    }

    private fun refreshServiceAndSwitchUi() {
        val active = DpadAccessibilityService.isRunning
        val colorRes = if (active) R.color.accent_ok else R.color.status_warn
        val color = ContextCompat.getColor(this, colorRes)

        binding.viewStatusDot.backgroundTintList = ColorStateList.valueOf(color)
        binding.tvServiceStatus.setTextColor(color)
        binding.tvServiceStatus.text = getString(
            if (active) R.string.status_service_active else R.string.status_service_inactive
        )

        isUpdatingUiFromState = true
        binding.switchOverlay.isChecked = active && (
            DpadAccessibilityService.isOverlayCurrentlyVisible || prefs.isOverlayEnabled
        )
        binding.switchMinimized.isChecked = prefs.isMinimized
        binding.switchAutoShow.isChecked = prefs.autoShowMode
        isUpdatingUiFromState = false
    }

    // --- In-App Manual Updater (Peraturan 8) ---

    private fun setupUpdaterControls() {
        binding.btnUpdateAction.setOnClickListener {
            when (val current = UpdateManager.state.value) {
                is UpdateState.Idle,
                is UpdateState.UpToDate -> {
                    triggerManualUpdateCheck()
                }
                is UpdateState.Checking -> Unit
                is UpdateState.UpdateAvailable -> {
                    startDownloadWithPermissionCheck(current.info)
                }
                is UpdateState.Downloading -> {
                    UpdateManager.cancelDownload(this)
                }
                is UpdateState.ReadyToInstall -> {
                    triggerSafeInstall(File(current.apkPath), current.info)
                }
                is UpdateState.Installing -> {
                    triggerSafeInstall(File(current.apkPath), current.info)
                }
                is UpdateState.Error -> {
                    val retry = current.retryInfo
                    if (retry != null) {
                        startDownloadWithPermissionCheck(retry)
                    } else {
                        triggerManualUpdateCheck()
                    }
                }
            }
        }

        binding.btnUpdateSecondary.setOnClickListener {
            triggerManualUpdateCheck()
        }
    }

    private fun observeUpdateState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                UpdateManager.state.collect { state ->
                    renderUpdateState(state)
                }
            }
        }
    }

    private fun renderUpdateState(state: UpdateState) {
        when (state) {
            is UpdateState.Idle -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_idle_desc)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_check_update)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.Checking -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_checking)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.VISIBLE
                binding.progressUpdate.isIndeterminate = true
                binding.btnUpdateAction.isEnabled = false
                binding.btnUpdateAction.text = getString(R.string.btn_check_update)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.UpToDate -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_up_to_date, state.currentVersion)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_check_update)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.UpdateAvailable -> {
                binding.tvUpdateStatus.text = getString(
                    R.string.updater_available_title,
                    state.info.latestVersion,
                    state.info.versionCode
                )
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_download_install)
                binding.btnUpdateSecondary.visibility = View.VISIBLE
                binding.btnUpdateSecondary.text = getString(R.string.btn_check_update)
            }
            is UpdateState.Downloading -> {
                val sizeStr = if (state.totalBytes > 0L) {
                    "${UpdateManager.formatBytes(state.downloadedBytes)} / ${UpdateManager.formatBytes(state.totalBytes)}"
                } else {
                    UpdateManager.formatBytes(state.downloadedBytes)
                }
                binding.tvUpdateStatus.text = if (state.totalBytes > 0L) {
                    getString(
                        R.string.updater_downloading_progress,
                        state.info.latestVersion,
                        state.progressPercent,
                        sizeStr
                    )
                } else {
                    getString(
                        R.string.updater_downloading_indeterminate,
                        state.info.latestVersion,
                        sizeStr
                    )
                }
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.VISIBLE
                if (state.totalBytes > 0L) {
                    binding.progressUpdate.isIndeterminate = false
                    binding.progressUpdate.setProgressCompat(state.progressPercent, true)
                } else {
                    binding.progressUpdate.isIndeterminate = true
                }
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_cancel_download)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
            is UpdateState.ReadyToInstall -> {
                binding.tvUpdateStatus.text = getString(
                    R.string.updater_ready_to_install,
                    state.info.latestVersion
                )
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_install_now)
                binding.btnUpdateSecondary.visibility = View.VISIBLE
                binding.btnUpdateSecondary.text = getString(R.string.btn_check_update)

                if (autoInstallHandledForPath != state.apkPath && UpdateManager.isMainActivityInForeground) {
                    autoInstallHandledForPath = state.apkPath
                    triggerSafeInstall(File(state.apkPath), state.info)
                }
            }
            is UpdateState.Installing -> {
                binding.tvUpdateStatus.text = getString(
                    R.string.updater_launching_installer,
                    state.info.latestVersion
                )
                showReleaseNotes(state.info.releaseNotes)
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_install_now)
                binding.btnUpdateSecondary.visibility = View.VISIBLE
                binding.btnUpdateSecondary.text = getString(R.string.btn_check_update)
            }
            is UpdateState.Error -> {
                binding.tvUpdateStatus.text = getString(R.string.updater_error_format, state.message)
                binding.tvReleaseNotes.visibility = View.GONE
                binding.progressUpdate.visibility = View.GONE
                binding.btnUpdateAction.isEnabled = true
                binding.btnUpdateAction.text = getString(R.string.btn_retry)
                binding.btnUpdateSecondary.visibility = View.GONE
            }
        }
    }

    private fun showReleaseNotes(notes: String) {
        if (notes.isBlank()) {
            binding.tvReleaseNotes.visibility = View.GONE
        } else {
            binding.tvReleaseNotes.visibility = View.VISIBLE
            binding.tvReleaseNotes.text = notes
        }
    }

    private fun triggerManualUpdateCheck() {
        autoInstallHandledForPath = null
        lifecycleScope.launch {
            UpdateManager.checkForUpdate(this@MainActivity)
        }
    }

    private fun startDownloadWithPermissionCheck(info: UpdateInfo) {
        autoInstallHandledForPath = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingDownloadAfterNotifPerm = info
                requestNotificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        UpdateManager.startBackgroundDownload(this, info)
    }

    private fun triggerSafeInstall(apkFile: File, info: UpdateInfo) {
        val result = UpdateManager.launchApkInstallerSafely(this, apkFile, info)
        if (result == InstallLaunchResult.NEED_UNKNOWN_SOURCES_PERMISSION) {
            promptUnknownSourcesPermission()
        }
    }

    private fun promptUnknownSourcesPermission() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.updater_perm_unknown_sources_title)
            .setMessage(R.string.updater_perm_unknown_sources_msg)
            .setPositiveButton(R.string.btn_open_settings) { _, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName")
                    )
                    runCatching { startActivity(intent) }
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTO_INSTALL, false) == true) {
            intent.removeExtra(EXTRA_AUTO_INSTALL)
            UpdateManager.setAutoInstallPending(this, true)
            autoInstallHandledForPath = null
        }
    }

    private fun checkPendingAutoInstallOnResume() {
        val pending = UpdateManager.restorePendingUpdateIfValid(this) ?: return
        val (info, file) = pending
        if (UpdateManager.isAutoInstallPending(this) && UpdateManager.canRequestPackageInstalls(this)) {
            autoInstallHandledForPath = file.absolutePath
            triggerSafeInstall(file, info)
        }
    }

    private fun openAccessibilitySettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    private fun snapToStep(value: Int, min: Int, max: Int, step: Int): Int {
        val clamped = value.coerceIn(min, max)
        val steps = ((clamped - min).toFloat() / step).roundToInt()
        return (min + steps * step).coerceIn(min, max)
    }

    companion object {
        const val EXTRA_AUTO_INSTALL = "extra_auto_install"
    }
}
