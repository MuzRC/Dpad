package com.muzrc.dpad.data

import android.content.Context
import android.content.SharedPreferences

class DpadPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isOverlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()

    var isMinimized: Boolean
        get() = prefs.getBoolean(KEY_IS_MINIMIZED, false)
        set(value) = prefs.edit().putBoolean(KEY_IS_MINIMIZED, value).apply()

    var overlayScalePercent: Int
        get() = prefs.getInt(KEY_OVERLAY_SCALE, 100).coerceIn(65, 145)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_SCALE, value.coerceIn(65, 145)).apply()

    var overlayAlphaPercent: Int
        get() = prefs.getInt(KEY_OVERLAY_ALPHA, 88).coerceIn(30, 100)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_ALPHA, value.coerceIn(30, 100)).apply()

    var showVolumeButtons: Boolean
        get() = prefs.getBoolean(KEY_SHOW_VOLUME, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_VOLUME, value).apply()

    var hapticFeedbackEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC_FEEDBACK, value).apply()

    var autoRepeatIntervalMs: Long
        get() = prefs.getLong(KEY_REPEAT_INTERVAL_MS, 120L).coerceIn(60L, 300L)
        set(value) = prefs.edit().putLong(KEY_REPEAT_INTERVAL_MS, value.coerceIn(60L, 300L)).apply()

    var overlayX: Int
        get() = prefs.getInt(KEY_OVERLAY_X, 40)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_X, value).apply()

    var overlayY: Int
        get() = prefs.getInt(KEY_OVERLAY_Y, 260)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_Y, value).apply()

    var autoShowMode: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SHOW_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SHOW_MODE, value).apply()

    var targetPackages: Set<String>
        get() = prefs.getStringSet(KEY_TARGET_PACKAGES, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_TARGET_PACKAGES, value.toSet()).apply()

    var languageCode: String
        get() = prefs.getString(KEY_LANGUAGE, "ms") ?: "ms"
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value).apply()

    // --- Phase 4 & Phase 5: Cloud Voice Transcript, Gemini Live WS & Android SpeechRecognizer ---

    var cloudProvider: String
        get() = prefs.getString(KEY_CLOUD_PROVIDER, PROVIDER_GEMINI) ?: PROVIDER_GEMINI
        set(value) = prefs.edit().putString(KEY_CLOUD_PROVIDER, value).apply()

    var transcriptEngine: String
        get() = prefs.getString(KEY_TRANSCRIPT_ENGINE, ENGINE_HYBRID) ?: ENGINE_HYBRID
        set(value) = prefs.edit().putString(KEY_TRANSCRIPT_ENGINE, value).apply()

    var geminiApiKey: String
        get() = prefs.getString(KEY_GEMINI_API_KEY, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_GEMINI_API_KEY, value.trim()).apply()

    var geminiModel: String
        get() = prefs.getString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_MODEL)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_GEMINI_MODEL
        set(value) = prefs.edit().putString(
            KEY_GEMINI_MODEL,
            value.trim().ifEmpty { DEFAULT_GEMINI_MODEL }
        ).apply()

    var geminiLiveModel: String
        get() = prefs.getString(KEY_GEMINI_LIVE_MODEL, DEFAULT_GEMINI_LIVE_MODEL)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_GEMINI_LIVE_MODEL
        set(value) = prefs.edit().putString(
            KEY_GEMINI_LIVE_MODEL,
            value.trim().ifEmpty { DEFAULT_GEMINI_LIVE_MODEL }
        ).apply()

    var groqApiKey: String
        get() = prefs.getString(KEY_GROQ_API_KEY, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_GROQ_API_KEY, value.trim()).apply()

    var groqModel: String
        get() = prefs.getString(KEY_GROQ_MODEL, DEFAULT_GROQ_MODEL)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_GROQ_MODEL
        set(value) = prefs.edit().putString(
            KEY_GROQ_MODEL,
            value.trim().ifEmpty { DEFAULT_GROQ_MODEL }
        ).apply()

    var speechLanguage: String
        get() = prefs.getString(KEY_SPEECH_LANGUAGE, SPEECH_LANG_AUTO) ?: SPEECH_LANG_AUTO
        set(value) = prefs.edit().putString(KEY_SPEECH_LANGUAGE, value).apply()

    var transcriptSource: String
        get() = prefs.getString(KEY_TRANSCRIPT_SOURCE, SOURCE_MIC) ?: SOURCE_MIC
        set(value) = prefs.edit().putString(KEY_TRANSCRIPT_SOURCE, value).apply()

    var transcriptMode: String
        get() = prefs.getString(KEY_TRANSCRIPT_MODE, MODE_TRANSCRIBE) ?: MODE_TRANSCRIBE
        set(value) = prefs.edit().putString(KEY_TRANSCRIPT_MODE, value).apply()

    var transcriptChunkSeconds: Int
        get() = prefs.getInt(KEY_TRANSCRIPT_CHUNK_SEC, 3).coerceIn(2, 8)
        set(value) = prefs.edit().putInt(KEY_TRANSCRIPT_CHUNK_SEC, value.coerceIn(2, 8)).apply()

    var captionFontSizeSp: Int
        get() = prefs.getInt(KEY_CAPTION_FONT_SP, 15).coerceIn(12, 24)
        set(value) = prefs.edit().putInt(KEY_CAPTION_FONT_SP, value.coerceIn(12, 24)).apply()

    var autoCopyTranscript: Boolean
        get() = prefs.getBoolean(KEY_AUTO_COPY_TRANSCRIPT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_COPY_TRANSCRIPT, value).apply()

    var captionX: Int
        get() = prefs.getInt(KEY_CAPTION_X, 24)
        set(value) = prefs.edit().putInt(KEY_CAPTION_X, value).apply()

    var captionY: Int
        get() = prefs.getInt(KEY_CAPTION_Y, 120)
        set(value) = prefs.edit().putInt(KEY_CAPTION_Y, value).apply()

    fun getActiveApiKey(): String =
        if (cloudProvider == PROVIDER_GROQ) groqApiKey else geminiApiKey

    fun getActiveModel(): String =
        if (cloudProvider == PROVIDER_GROQ) groqModel else geminiModel

    fun resolveEffectiveEngine(
        source: String = transcriptSource,
        mode: String = transcriptMode
    ): String {
        val cloudRealtimeOrRest = if (cloudProvider == PROVIDER_GROQ) {
            ENGINE_REST_CHUNK
        } else {
            ENGINE_GEMINI_LIVE
        }
        return when (transcriptEngine) {
            ENGINE_SPEECH_RECOGNIZER -> {
                if (source == SOURCE_MIC) ENGINE_SPEECH_RECOGNIZER else cloudRealtimeOrRest
            }
            ENGINE_GEMINI_LIVE -> cloudRealtimeOrRest
            ENGINE_REST_CHUNK -> ENGINE_REST_CHUNK
            else -> {
                if (source == SOURCE_MIC && mode == MODE_TRANSCRIBE) {
                    ENGINE_SPEECH_RECOGNIZER
                } else {
                    cloudRealtimeOrRest
                }
            }
        }
    }

    fun requiresApiKey(
        source: String = transcriptSource,
        mode: String = transcriptMode
    ): Boolean {
        return resolveEffectiveEngine(source, mode) != ENGINE_SPEECH_RECOGNIZER
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val PREFS_NAME = "dpad_prefs"

        const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        const val KEY_IS_MINIMIZED = "is_minimized"
        const val KEY_OVERLAY_SCALE = "overlay_scale"
        const val KEY_OVERLAY_ALPHA = "overlay_alpha"
        const val KEY_SHOW_VOLUME = "show_volume"
        const val KEY_HAPTIC_FEEDBACK = "haptic_feedback"
        const val KEY_REPEAT_INTERVAL_MS = "repeat_interval_ms"
        const val KEY_OVERLAY_X = "overlay_x"
        const val KEY_OVERLAY_Y = "overlay_y"
        const val KEY_AUTO_SHOW_MODE = "auto_show_mode"
        const val KEY_TARGET_PACKAGES = "target_packages"
        const val KEY_LANGUAGE = "language_code"

        const val KEY_CLOUD_PROVIDER = "cloud_provider"
        const val KEY_TRANSCRIPT_ENGINE = "transcript_engine"
        const val KEY_GEMINI_API_KEY = "gemini_api_key"
        const val KEY_GEMINI_MODEL = "gemini_model"
        const val KEY_GEMINI_LIVE_MODEL = "gemini_live_model"
        const val KEY_GROQ_API_KEY = "groq_api_key"
        const val KEY_GROQ_MODEL = "groq_model"
        const val KEY_SPEECH_LANGUAGE = "speech_language"
        const val KEY_TRANSCRIPT_SOURCE = "transcript_source"
        const val KEY_TRANSCRIPT_MODE = "transcript_mode"
        const val KEY_TRANSCRIPT_CHUNK_SEC = "transcript_chunk_sec"
        const val KEY_CAPTION_FONT_SP = "caption_font_sp"
        const val KEY_AUTO_COPY_TRANSCRIPT = "auto_copy_transcript"
        const val KEY_CAPTION_X = "caption_x"
        const val KEY_CAPTION_Y = "caption_y"

        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_GROQ = "groq"
        const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
        const val DEFAULT_GEMINI_LIVE_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025"
        const val DEFAULT_GROQ_MODEL = "whisper-large-v3-turbo"

        const val ENGINE_HYBRID = "hybrid"
        const val ENGINE_GEMINI_LIVE = "gemini_live"
        const val ENGINE_SPEECH_RECOGNIZER = "speech_recognizer"
        const val ENGINE_REST_CHUNK = "rest_chunk"

        const val SPEECH_LANG_AUTO = "auto"
        const val SPEECH_LANG_MS = "ms-MY"
        const val SPEECH_LANG_EN = "en-US"

        const val SOURCE_MIC = "mic"
        const val SOURCE_APP_AUDIO = "app_audio"
        const val MODE_TRANSCRIBE = "transcribe"
        const val MODE_TRANSLATE_MS = "translate_ms"
    }
}
