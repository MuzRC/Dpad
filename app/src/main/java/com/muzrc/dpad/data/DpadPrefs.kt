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
    }
}
