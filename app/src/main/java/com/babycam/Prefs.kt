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

    /** Cot area for movement / face detection, normalised to the camera image: x0,y0,x1,y1 */
    var roi: FloatArray
        get() = try {
            val v = str("roi", "0,0,1,1").split(',').map { it.toFloat() }
            if (v.size == 4 && v[2] > v[0] && v[3] > v[1]) v.toFloatArray() else floatArrayOf(0f, 0f, 1f, 1f)
        } catch (e: Exception) { floatArrayOf(0f, 0f, 1f, 1f) }
        set(v) = putStr("roi", v.joinToString(",") { "%.4f".format(java.util.Locale.US, it.coerceIn(0f, 1f)) })

    /** Minutes of calm (no real movement, no baby sounds, eyes not open) before we call it sleep. */
    var sleepAfterMin: Int
        get() = sp.getInt("sleepAfter", 5)
        set(v) = sp.edit().putInt("sleepAfter", v.coerceIn(1, 30)).apply()

    var wakeAlerts: Boolean
        get() = sp.getBoolean("wakeAlerts", true)
        set(v) = sp.edit().putBoolean("wakeAlerts", v).apply()

    /** Also alert on any loud noise, not only on recognised crying. */
    var noiseAlerts: Boolean
        get() = sp.getBoolean("noiseAlerts", false)
        set(v) = sp.edit().putBoolean("noiseAlerts", v).apply()

    /** Switch night view on/off automatically depending on how dark the room is. */
    var autoNight: Boolean
        get() = sp.getBoolean("autoNight", true)
        set(v) = sp.edit().putBoolean("autoNight", v).apply()

    /** Start a calming sound automatically when the baby fusses or cries. */
    var autoSoothe: Boolean
        get() = sp.getBoolean("autoSoothe", false)
        set(v) = sp.edit().putBoolean("autoSoothe", v).apply()

    /** What auto-soothe plays: a built-in id ("white") or "file:<name>". */
    var sootheSound: String
        get() = str("sootheSound", "white")
        set(v) = putStr("sootheSound", v)

    var sootheMinutes: Int
        get() = sp.getInt("sootheMinutes", 15)
        set(v) = sp.edit().putInt("sootheMinutes", v.coerceIn(1, 120)).apply()

    /** While auto-soothing, wait this many minutes of crying before alerting the parent (0 = alert right away). */
    var sootheGraceMin: Int
        get() = sp.getInt("sootheGrace", 2)
        set(v) = sp.edit().putInt("sootheGrace", v.coerceIn(0, 30)).apply()

    var volume: Int
        get() = sp.getInt("volume", 50)
        set(v) = sp.edit().putInt("volume", v.coerceIn(0, 100)).apply()
}
