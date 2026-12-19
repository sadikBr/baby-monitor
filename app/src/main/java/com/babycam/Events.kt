package com.babycam

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Recent events (shown in the viewer) and push alerts through ntfy. */
object Events {
    data class Event(val t: Long, val type: String, val text: String)

    private val list = ArrayDeque<Event>()

    fun add(type: String, text: String, push: Boolean, priority: String = "default", tags: String = "") {
        synchronized(list) {
            list.addLast(Event(System.currentTimeMillis(), type, text))
            while (list.size > 30) list.removeFirst()
        }
        if (push) Notifier.push("BabyCam", text, priority, tags)
    }

    fun toJson(): JSONArray = synchronized(list) {
        JSONArray().apply {
            for (e in list.reversed()) put(JSONObject().put("t", e.t).put("type", e.type).put("text", e.text))
        }
    }
}

object Notifier {
    /** Sends a push notification via ntfy (https://ntfy.sh). Only the text below leaves the house. */
    fun push(title: String, message: String, priority: String, tags: String, force: Boolean = false) {
        if (!force && !Prefs.alertsEnabled) return
        val topic = Prefs.ntfyTopic
        if (topic.isEmpty()) return
        val url = "${Prefs.ntfyServer}/$topic"
        thread(name = "ntfy") {
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 10000
                c.doOutput = true
                c.setRequestProperty("Title", title)
                c.setRequestProperty("Priority", priority)
                if (tags.isNotEmpty()) c.setRequestProperty("Tags", tags)
                c.outputStream.use { it.write(message.toByteArray(Charsets.UTF_8)) }
                Log.i("BabyCam", "ntfy -> ${c.responseCode}")
                c.disconnect()
            } catch (e: Exception) {
                Log.w("BabyCam", "ntfy failed", e)
            }
        }
    }
}
