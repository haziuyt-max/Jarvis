package com.solvelab.jarvis

import android.content.Context

/** All user settings, stored only on this phone. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    var apiKey: String
        get() = p.getString("api_key", "") ?: ""
        set(v) = p.edit().putString("api_key", v.trim()).apply()

    /** "gemini-flash-latest" always points at Google's newest Flash model. */
    var model: String
        get() = p.getString("model", "gemini-flash-latest") ?: "gemini-flash-latest"
        set(v) = p.edit().putString("model", v.trim().ifEmpty { "gemini-flash-latest" }).apply()

    /** Language for understanding your commands, e.g. en-IN, en-US, ur-PK. */
    var language: String
        get() = p.getString("language", "en-IN") ?: "en-IN"
        set(v) = p.edit().putString("language", v.trim().ifEmpty { "en-IN" }).apply()

    var userName: String
        get() = p.getString("user_name", "Sir") ?: "Sir"
        set(v) = p.edit().putString("user_name", v.trim().ifEmpty { "Sir" }).apply()

    var wakeWordEnabled: Boolean
        get() = p.getBoolean("wake_word", true)
        set(v) = p.edit().putBoolean("wake_word", v).apply()

    /** When on, Jarvis asks "Shall I send it?" before sending messages or calling. */
    var confirmBeforeSending: Boolean
        get() = p.getBoolean("confirm_send", true)
        set(v) = p.edit().putBoolean("confirm_send", v).apply()

    var speechRate: Float
        get() = p.getFloat("speech_rate", 1.0f)
        set(v) = p.edit().putFloat("speech_rate", v).apply()
}
