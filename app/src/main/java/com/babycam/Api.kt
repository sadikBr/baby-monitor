package com.babycam

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** All HTTP endpoints of the camera phone. Everything except the viewer page needs ?k=PIN. */
class Api(private val svc: MonitorService) {
    private val failures = ConcurrentHashMap<String, MutableList<Long>>()

    fun handle(req: HttpRequest, res: HttpResponse) {
        if (req.method == "OPTIONS") { res.send(204, "text/plain", ByteArray(0)); return }
        when (req.path) {
            "/", "/index.html", "/viewer.html" -> {
                val html = svc.assets.open("viewer.html").use { it.readBytes() }
                res.send(200, "text/html; charset=utf-8", html); return
            }
            "/favicon.ico" -> { res.send(404, "text/plain", ByteArray(0)); return }
        }
        when (checkAuth(req)) {
            401 -> { res.error(401, "Wrong PIN"); return }
            429 -> { res.error(429, "Too many wrong PINs, wait 10 minutes"); return }
        }
        when (req.path) {
            "/api/check" -> res.json(JSONObject().put("ok", true))
            "/api/status" -> res.json(status())
            "/video.mjpeg" -> video(req, res)
            "/snapshot.jpg" -> {
                val j = svc.camera.snapshot()
                if (j == null) res.error(404, "No camera frame") else res.send(200, "image/jpeg", j)
            }
            "/audio" -> audio(res)
            "/api/talk" -> {
                req.readBody(5L * 1024 * 1024) { b, n -> svc.talk.write(b, n) }
                res.json(JSONObject().put("ok", true))
            }
            "/api/sounds" -> res.json(sounds())
            "/api/sound/play" -> {
                val ok = svc.sounds.play(req.query["id"] ?: "", req.query["minutes"]?.toIntOrNull() ?: 30,
                    loop = req.query["loop"] != "0")
                if (ok) res.json(JSONObject().put("ok", true)) else res.error(400, "Can't play that sound")
            }
            "/api/sound/stop" -> { svc.sounds.stop(); res.json(JSONObject().put("ok", true)) }
            "/api/volume" -> {
                svc.sounds.setVolume(req.query["v"]?.toIntOrNull() ?: Prefs.volume)
                res.json(JSONObject().put("ok", true))
            }
            "/api/sounds/upload" -> upload(req, res)
            "/api/sounds/delete" -> {
                val name = safeName(req.query["name"] ?: "")
                val f = File(svc.sounds.dir, name ?: "")
                if (name != null && f.isFile) {
                    if (svc.sounds.currentId == "file:$name") svc.sounds.stop()
                    f.delete()
                }
                res.json(JSONObject().put("ok", true))
            }
            "/api/settings" -> { settings(req.query); res.json(JSONObject().put("ok", true)) }
            "/api/nightlight" -> {
                if (req.query["on"] == "0") NightLight.turnOff()
                else NightLight.turnOn(svc, req.query["color"], req.query["level"]?.toIntOrNull(),
                    req.query["breathe"]?.let { it == "1" }, req.query["minutes"]?.toIntOrNull())
                res.json(JSONObject().put("ok", true))
            }
            "/api/test-alert" -> {
                Notifier.push("BabyCam", "Test alert: notifications are working 👍", "default", "white_check_mark", force = true)
                Events.add("info", "Test alert sent", push = false)
                res.json(JSONObject().put("ok", true))
            }
            else -> res.error(404, "Not found")
        }
    }

    /** Returns 0 when OK, 401 for a wrong PIN, 429 after 10 wrong tries in 10 minutes. */
    private fun checkAuth(req: HttpRequest): Int {
        val now = System.currentTimeMillis()
        val list = failures.getOrPut(req.remoteIp) { mutableListOf() }
        synchronized(list) {
            list.removeAll { now - it > 10 * 60_000L }
            if (list.size >= 10) return 429
        }
        val given = (req.query["k"] ?: "").toByteArray()
        val ok = MessageDigest.isEqual(given, Prefs.pin.toByteArray())
        if (!ok) { synchronized(list) { list.add(now) }; return 401 }
        return 0
    }

    private fun status(): JSONObject {
        val a = svc.audio
        val c = svc.camera
        val b = svc.battery
        val s = svc.sounds
        return JSONObject()
            .put("ok", true)
            .put("serverTime", System.currentTimeMillis())
            .put("uptime", (System.currentTimeMillis() - svc.startedAt) / 1000)
            .put("db", (a.levelDb * 10).roundToInt() / 10.0)
            .put("bg", (a.bgDb * 10).roundToInt() / 10.0)
            .put("margin", Prefs.margin)
            .put("loud", a.loud)
            .put("talk", svc.talk.active)
            .put("night", Prefs.night)
            .put("autoNight", Prefs.autoNight)
            .put("torch", c.torch)
            .put("hasTorch", c.hasTorch)
            .put("quality", Prefs.quality)
            .put("camera", if (Prefs.frontCamera) "front" else "back")
            .put("rotation", c.rotation)
            .put("viewers", c.viewers.get())
            .put("listeners", a.listenerCount)
            .put("battery", JSONObject().put("pct", b.pct).put("plugged", b.plugged).put("temp", b.tempC))
            .put("sound", JSONObject()
                .put("id", s.currentId ?: JSONObject.NULL)
                .put("name", s.currentName ?: JSONObject.NULL)
                .put("remaining", s.remainingSec)
                .put("volume", Prefs.volume))
            .put("alerts", JSONObject()
                .put("enabled", Prefs.alertsEnabled)
                .put("wake", Prefs.wakeAlerts)
                .put("noise", Prefs.noiseAlerts)
                .put("server", Prefs.ntfyServer)
                .put("topic", Prefs.ntfyTopic))
            .put("baby", svc.brain.toJson(System.currentTimeMillis()))
            .put("soothe", JSONObject()
                .put("enabled", Prefs.autoSoothe).put("sound", Prefs.sootheSound)
                .put("minutes", Prefs.sootheMinutes).put("grace", Prefs.sootheGraceMin)
                .put("activeFor", svc.brain.soothingActiveSec))
            .put("nightLight", NightLight.toJson(svc))
            .put("cam", JSONObject()
                .put("roi", JSONArray(Prefs.roi.map { it.toDouble() }))
                .put("state", c.stateText)
                .put("received", c.received)
                .put("frames", c.encoded)
                .put("lastFrameAgo", if (c.lastFrameAt == 0L) -1 else System.currentTimeMillis() - c.lastFrameAt)
                .put("size", c.size))
            .put("errors", JSONObject()
                .put("camera", c.error ?: JSONObject.NULL)
                .put("mic", a.error ?: JSONObject.NULL))
            .put("events", Events.toJson())
    }

    private fun sounds(): JSONObject {
        val builtin = JSONArray()
        for (b in Sounds.BUILTIN) builtin.put(JSONObject().put("id", b.id).put("name", b.name).put("emoji", b.emoji))
        val files = JSONArray()
        for (f in svc.sounds.files()) files.put(JSONObject().put("name", f.name).put("size", f.length())
            .put("title", SoundPlayer.displayName(f.name)).put("voice", SoundPlayer.isVoice(f.name)))
        return JSONObject().put("builtin", builtin).put("files", files)
    }

    private fun settings(q: Map<String, String>) {
        q["night"]?.let { svc.camera.setNight(it == "1") }
        q["autoNight"]?.let { Prefs.autoNight = it == "1" }
        q["torch"]?.let { svc.camera.setTorch(it == "1") }
        q["quality"]?.let { if (it != Prefs.quality) { Prefs.quality = it; svc.camera.rebind() } }
        q["camera"]?.let { val front = it == "front"; if (front != Prefs.frontCamera) { Prefs.frontCamera = front; svc.camera.rebind() } }
        q["alerts"]?.let { Prefs.alertsEnabled = it == "1" }
        q["margin"]?.toIntOrNull()?.let { Prefs.margin = it }
        q["autoSoothe"]?.let { Prefs.autoSoothe = it == "1" }
        q["sootheSound"]?.let { if (it.isNotBlank()) Prefs.sootheSound = it }
        q["sootheMinutes"]?.toIntOrNull()?.let { Prefs.sootheMinutes = it }
        q["sootheGrace"]?.toIntOrNull()?.let { Prefs.sootheGraceMin = it }
        q["wakeAlerts"]?.let { Prefs.wakeAlerts = it == "1" }
        q["noiseAlerts"]?.let { Prefs.noiseAlerts = it == "1" }
        q["sleepAfter"]?.toIntOrNull()?.let { Prefs.sleepAfterMin = it }
        q["roi"]?.let { v ->
            val f = v.split(',').mapNotNull { it.toFloatOrNull() }
            if (f.size == 4 && f[2] - f[0] >= 0.05f && f[3] - f[1] >= 0.05f) { Prefs.roi = f.toFloatArray(); svc.camera.roiUpdated() }
        }
        q["ntfyTopic"]?.let { if (it.isNotBlank()) Prefs.ntfyTopic = it }
        q["ntfyServer"]?.let { if (it.startsWith("http")) Prefs.ntfyServer = it }
    }

    private fun video(req: HttpRequest, res: HttpResponse) {
        val fps = (req.query["fps"]?.toIntOrNull() ?: 15).coerceIn(1, 30)
        val minGap = 1000L / fps
        val cam = svc.camera
        cam.viewers.incrementAndGet()
        try {
            res.head(200, "multipart/x-mixed-replace; boundary=frame", null)
            res.out.flush()
            var last = -1L
            while (svc.isRunning) {
                val t0 = System.currentTimeMillis()
                val f = cam.awaitFrame(last, 2000) ?: continue
                last = f.first
                val hdr = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.second.size}\r\n\r\n"
                res.out.write(hdr.toByteArray(Charsets.ISO_8859_1))
                res.out.write(f.second)
                res.out.write("\r\n".toByteArray())
                res.out.flush()
                val spent = System.currentTimeMillis() - t0
                if (spent < minGap) Thread.sleep(minGap - spent)
            }
        } catch (_: IOException) {
        } catch (_: InterruptedException) {
        } finally {
            cam.viewers.decrementAndGet()
        }
    }

    private fun audio(res: HttpResponse) {
        val q = svc.audio.addListener()
        val silence = ByteArray(AudioHub.FRAME * 2)
        try {
            res.head(200, "application/octet-stream", null,
                mapOf("X-Audio-Format" to "pcm_s16le;rate=16000;channels=1"))
            res.out.flush()
            while (svc.isRunning) {
                val chunk = q.poll(1, TimeUnit.SECONDS) ?: silence
                res.out.write(chunk)
                if (q.isEmpty()) res.out.flush()
            }
        } catch (_: IOException) {
        } catch (_: InterruptedException) {
        } finally {
            svc.audio.removeListener(q)
        }
    }

    private fun safeName(raw: String): String? {
        val name = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._ ()\\-]"), "_").trim().take(80)
        val ext = name.substringAfterLast('.', "").lowercase()
        if (name.startsWith(".") || ext !in setOf("mp3", "m4a", "aac", "wav", "ogg", "oga", "flac", "opus")) return null
        return name
    }

    private fun upload(req: HttpRequest, res: HttpResponse) {
        val name = safeName(req.query["name"] ?: "")
            ?: return res.error(400, "Please choose an audio file (mp3, m4a, wav, ogg, flac)")
        val tmp = File(svc.sounds.dir, ".upload-${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use { fos -> req.readBody(80L * 1024 * 1024) { b, n -> fos.write(b, 0, n) } }
            val dest = File(svc.sounds.dir, name)
            dest.delete()
            if (!tmp.renameTo(dest)) throw IOException("rename failed")
            res.json(JSONObject().put("ok", true).put("name", name))
        } catch (e: IOException) {
            tmp.delete()
            res.error(413, "Upload failed: ${e.message}")
        }
    }
}
