package com.babycam

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/** All persistent settings of the camera phone. */
object Prefs {
    private lateinit var sp: SharedPreferences
    private val rnd = SecureRandom()

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.applicationContext.getSharedPreferences("babycam", Context.MODE_PRIVATE)
        if (sp.getString("pin", null).isNullOrEmpty()) regeneratePin()
        if (sp.getString("ntfyTopic", null).isNullOrEmpty()) regenerateTopic()
    }

    fun regeneratePin() {
        pin = (1..8).map { rnd.nextInt(10) }.joinToString("")
    }

    fun regenerateTopic() {
        val chars = "abcdefghijkmnpqrstuvwxyz23456789"
        ntfyTopic = "babycam-" + (1..16).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }

    private fun str(key: String, def: String) = sp.getString(key, def) ?: def
    private fun putStr(key: String, v: String) = sp.edit().putString(key, v).apply()

    var pin: String
        get() = str("pin", "")
        set(v) = putStr("pin", v)

    const val PORT = 8080

    var ntfyServer: String
        get() = str("ntfyServer", "https://ntfy.sh")
        set(v) = putStr("ntfyServer", v.trim().trimEnd('/'))

    var ntfyTopic: String
        get() = str("ntfyTopic", "")
        set(v) = putStr("ntfyTopic", v.trim())

    var alertsEnabled: Boolean
        get() = sp.getBoolean("alerts", true)
        set(v) = sp.edit().putBoolean("alerts", v).apply()

    /** How many dB above the room's background noise counts as "loud". Lower = more sensitive. */
    var margin: Int
        get() = sp.getInt("margin", 14)
        set(v) = sp.edit().putInt("margin", v.coerceIn(4, 40)).apply()

    var cooldownSec: Int
        get() = sp.getInt("cooldown", 60)
        set(v) = sp.edit().putInt("cooldown", v.coerceIn(10, 3600)).apply()

    /** low / medium / high */
    var quality: String
        get() = str("quality", "medium")
        set(v) = putStr("quality", if (v in listOf("low", "medium", "high")) v else "medium")

    var frontCamera: Boolean
        get() = sp.getBoolean("front", false)
        set(v) = sp.edit().putBoolean("front", v).apply()

    var night: Boolean
        get() = sp.getBoolean("night", false)
        set(v) = sp.edit().putBoolean("night", v).apply()

    var volume: Int
        get() = sp.getInt("volume", 50)
        set(v) = sp.edit().putInt("volume", v.coerceIn(0, 100)).apply()
}
