package com.amirgil.ktav

import android.content.Context

/** Small wrapper around the app's settings. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("ktav", Context.MODE_PRIVATE)

    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()

    /** pause (ms) after the last stroke before the writing is converted to text */
    var idleMs: Long
        get() = sp.getLong("idleMs", 900L)
        set(v) = sp.edit().putLong("idleMs", v).apply()

    var padTall: Boolean
        get() = sp.getBoolean("padTall", false)
        set(v) = sp.edit().putBoolean("padTall", v).apply()

    /** last keyboard mode: "hw" (handwriting), "he", "en", "sym" */
    var mode: String
        get() = sp.getString("mode", "hw") ?: "hw"
        set(v) = sp.edit().putString("mode", v).apply()

    /** handwriting recognition language: "he" or "en" */
    var hwLang: String
        get() = sp.getString("hwLang", "he") ?: "he"
        set(v) = sp.edit().putString("hwLang", v).apply()

    /** font size for the date header (as a number; unit is decided by the insert method) */
    var dateSize: Int
        get() = sp.getInt("dateSize", 12)
        set(v) = sp.edit().putInt("dateSize", v).apply()

    /** last typing language, so ⌨ returns to it: "he" or "en" */
    var letters: String
        get() = sp.getString("letters", "he") ?: "he"
        set(v) = sp.edit().putString("letters", v).apply()

    /** timestamp of a clipboard item the user dismissed (so its chip is not shown again) */
    var dismissedClip: Long
        get() = sp.getLong("dismissedClip", 0L)
        set(v) = sp.edit().putLong("dismissedClip", v).apply()
}
