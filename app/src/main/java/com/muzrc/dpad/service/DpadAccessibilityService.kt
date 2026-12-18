package com.muzrc.dpad.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.TileService
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import com.muzrc.dpad.MainActivity
import com.muzrc.dpad.R
import com.muzrc.dpad.data.DpadPrefs
import com.muzrc.dpad.overlay.FloatingCaptionOverlay
import com.muzrc.dpad.overlay.FloatingRemoteOverlay
import com.muzrc.dpad.voice.MediaProjectionRequestActivity
import com.muzrc.dpad.voice.TranscriptStateHolder
import com.muzrc.dpad.voice.TranscriptUiState
import com.muzrc.dpad.voice.VoiceTranscriptService
import java.lang.ref.WeakReference

class DpadAccessibilityService : AccessibilityService(),
    FloatingRemoteOverlay.RemoteActionCallback {

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var prefs: DpadPrefs
    private lateinit var audioManager: AudioManager
    private var overlay: FloatingRemoteOverlay? = null
    private var captionOverlay: FloatingCaptionOverlay? = null

    private var lastForegroundPackage: String? = null
    private var lastToastTimeMs: Long = 0L

    private val transcriptListener: (TranscriptUiState) -> Unit = { state ->
        mainHandler.post {
            overlay?.setVoiceActive(state.isRunning)
            if (state.isRunning) {
                captionOverlay?.show(state)
            } else {
                captionOverlay?.hide()
            }
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            DpadPrefs.KEY_OVERLAY_ENABLED,
            DpadPrefs.KEY_AUTO_SHOW_MODE,
            DpadPrefs.KEY_TARGET_PACKAGES -> {
                syncOverlayVisibility()
                requestTileUpdate()
                notifyStateChanged()
            }
            DpadPrefs.KEY_OVERLAY_SCALE,
            DpadPrefs.KEY_OVERLAY_ALPHA,
            DpadPrefs.KEY_SHOW_VOLUME -> {
                overlay?.applyVisualPrefs()
            }
            DpadPrefs.KEY_CAPTION_FONT_SP -> {
                captionOverlay?.applyVisualPrefs()
            }
            DpadPrefs.KEY_IS_MINIMIZED -> {
                if (overlay?.isShowing == true) {
                    overlay?.setMinimized(prefs.isMinimized)
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        prefs = DpadPrefs(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        overlay = FloatingRemoteOverlay(this, prefs, this)
        captionOverlay = FloatingCaptionOverlay(this, prefs) {
            VoiceTranscriptService.stop(this)
        }
        prefs.registerListener(prefsListener)
        TranscriptStateHolder.addListener(transcriptListener)

        syncOverlayVisibility()
        requestTileUpdate()
        notifyStateChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return

        if (pkg == packageName || pkg == "com.android.systemui" || pkg.contains("inputmethod")) {
            return
        }

        lastForegroundPackage = pkg
        if (prefs.autoShowMode) {
            syncOverlayVisibility()
        }
    }

    override fun onInterrupt() {
        // Tiada aliran pertuturan untuk dihentikan
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
        captionOverlay?.onConfigurationChanged()
    }

    override fun onDestroy() {
        TranscriptStateHolder.removeListener(transcriptListener)
        if (::prefs.isInitialized) {
            prefs.unregisterListener(prefsListener)
        }
        overlay?.hide()
        overlay = null
        captionOverlay?.hide()
        captionOverlay = null
        if (instanceRef?.get() === this) {
            instanceRef = null
        }
        requestTileUpdate()
        notifyStateChanged()
        super.onDestroy()
    }

    fun syncOverlayVisibility() {
        val currentOverlay = overlay ?: return
        val shouldShow = if (prefs.autoShowMode) {
            val targets = prefs.targetPackages
            val fg = lastForegroundPackage
            prefs.isOverlayEnabled && targets.isNotEmpty() && fg != null && fg in targets
        } else {
            prefs.isOverlayEnabled
        }

        if (shouldShow) {
            currentOverlay.show()
        } else {
            currentOverlay.hide()
        }
    }

    fun setOverlayEnabled(enabled: Boolean) {
        prefs.isOverlayEnabled = enabled
        if (enabled && prefs.autoShowMode) {
            overlay?.show()
        } else {
            syncOverlayVisibility()
        }
        // Anti-freeze Peraturan 8: jika overlay dimatikan untuk pemasangan APK, tutup juga kapsyen
        if (!enabled && captionOverlay?.isShowing == true) {
            VoiceTranscriptService.stop(this)
            captionOverlay?.hide()
        }
        requestTileUpdate()
        notifyStateChanged()
    }

    fun toggleOverlay() {
        val currentlyVisible = overlay?.isShowing == true
        if (currentlyVisible) {
            prefs.isOverlayEnabled = false
            overlay?.hide()
        } else {
            prefs.isOverlayEnabled = true
            overlay?.show()
        }
        requestTileUpdate()
        notifyStateChanged()
    }

    // --- RemoteActionCallback ---

    override fun onDpadUp() {
        performDpadAction(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                GLOBAL_ACTION_DPAD_UP
            } else {
                -1
            }
        )
    }

    override fun onDpadDown() {
        performDpadAction(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                GLOBAL_ACTION_DPAD_DOWN
            } else {
                -1
            }
        )
    }

    override fun onDpadLeft() {
        performDpadAction(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                GLOBAL_ACTION_DPAD_LEFT
            } else {
                -1
            }
        )
    }

    override fun onDpadRight() {
        performDpadAction(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                GLOBAL_ACTION_DPAD_RIGHT
            } else {
                -1
            }
        )
    }

    override fun onDpadOk() {
        performDpadAction(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                GLOBAL_ACTION_DPAD_CENTER
            } else {
                -1
            }
        )
    }

    override fun onBack() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    override fun onHome() {
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    override fun onVolumeUp() {
        runCatching {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_RAISE,
                AudioManager.FLAG_SHOW_UI
            )
        }
    }

    override fun onVolumeDown() {
        runCatching {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI
            )
        }
    }

    override fun onVolumeMute() {
        runCatching {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_TOGGLE_MUTE,
                AudioManager.FLAG_SHOW_UI
            )
        }
    }

    override fun onToggleVoiceTranscript() {
        if (TranscriptStateHolder.state.value.isRunning) {
            VoiceTranscriptService.stop(this)
            return
        }

        if (prefs.getActiveApiKey().isBlank()) {
            showThrottledToast(getString(R.string.toast_api_key_missing))
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            runCatching { startActivity(intent) }
            return
        }

        MediaProjectionRequestActivity.launch(this, prefs.transcriptSource)
    }

    override fun onUserClosedOverlay() {
        prefs.isOverlayEnabled = false
        overlay?.hide()
        requestTileUpdate()
        notifyStateChanged()
    }

    private fun performDpadAction(actionId: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && actionId != -1) {
            performGlobalAction(actionId)
        } else {
            showThrottledToast(getString(R.string.dpad_requires_android_13))
        }
    }

    private fun showThrottledToast(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastToastTimeMs > 2500L) {
            lastToastTimeMs = now
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestTileUpdate() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, DpadTileService::class.java)
            )
        }
    }

    private fun notifyStateChanged() {
        onStateChangedListener?.invoke()
    }

    companion object {
        @Volatile
        private var instanceRef: WeakReference<DpadAccessibilityService>? = null

        @Volatile
        var onStateChangedListener: (() -> Unit)? = null

        val instance: DpadAccessibilityService?
            get() = instanceRef?.get()

        val isRunning: Boolean
            get() = instanceRef?.get() != null

        val isOverlayCurrentlyVisible: Boolean
            get() {
                val svc = instanceRef?.get() ?: return false
                return svc.overlay?.isShowing == true || svc.captionOverlay?.isShowing == true
            }

        fun toggleOverlay(): Boolean {
            val svc = instanceRef?.get() ?: return false
            svc.toggleOverlay()
            return true
        }

        fun setOverlayEnabled(enabled: Boolean): Boolean {
            val svc = instanceRef?.get() ?: return false
            svc.setOverlayEnabled(enabled)
            return true
        }
    }
}
