package com.babycam

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

/** Plays built-in calming sounds or uploaded music on the camera phone's speaker. */
class SoundPlayer(ctx: Context, private val onChange: () -> Unit) {
    companion object {
        private const val RATE = 22050
        /** Recordings of the parent's voice are saved as "voice_<label>.wav". */
        fun isVoice(fileName: String) = fileName.startsWith("voice_")
        fun displayName(fileName: String) = fileName.substringBeforeLast('.').removePrefix("voice_").replace('_', ' ')
    }

    private val am = ctx.getSystemService(AudioManager::class.java)
    val dir = File(ctx.filesDir, "sounds").apply { mkdirs() }

    @Volatile var currentId: String? = null; private set
    @Volatile var currentName: String? = null; private set
    private var startedAt = 0L
    private var fadeIn = true
    private var stopAt = 0L
    @Volatile private var ducked = false
    @Volatile private var envelope = 0f

    private var genThread: Thread? = null
    @Volatile private var genRunning = false
    private var media: MediaPlayer? = null

    init { applyVolume(Prefs.volume) }

    val remainingSec: Int
        get() = if (currentId == null || stopAt == 0L) 0 else
            max(0, ((stopAt - SystemClock.elapsedRealtime()) / 1000).toInt())

    fun files(): List<File> = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase() } ?: emptyList()

    @Synchronized
    fun play(id: String, minutes: Int, loop: Boolean = true): Boolean {
        stopInternal()
        val now = SystemClock.elapsedRealtime()
        if (id.startsWith("file:")) {
            val f = File(dir, id.removePrefix("file:"))
            if (!f.isFile || f.parentFile != dir) return false
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                mp.setDataSource(f.absolutePath)
                mp.isLooping = loop
                if (!loop) mp.setOnCompletionListener { stop() }
                mp.prepare()
                mp.setVolume(0f, 0f)
                mp.start()
                media = mp
                currentName = displayName(f.name)
            } catch (e: Exception) {
                Log.w("BabyCam", "play file", e)
                media?.release(); media = null
                return false
            }
        } else {
            val gen = Sounds.create(id, RATE) ?: return false
            startGenerated(gen)
            currentName = Sounds.BUILTIN.first { it.id == id }.name
        }
        currentId = id
        startedAt = now
        fadeIn = !isVoice(id.removePrefix("file:"))
        stopAt = if (minutes > 0) now + minutes * 60_000L else 0L
        onChange()
        return true
    }

    @Synchronized
    fun stop() {
        if (currentId == null) return
        stopInternal()
        onChange()
    }

    private fun stopInternal() {
        genRunning = false
        genThread?.join(500)
        genThread = null
        media?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        media = null
        currentId = null
        currentName = null
        envelope = 0f
    }

    fun setVolume(v: Int) {
        Prefs.volume = v
        applyVolume(v)
        onChange()
    }

    private fun applyVolume(v: Int) {
        val maxIdx = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val idx = (maxIdx * v.coerceIn(0, 100) / 100.0).roundToInt()
        try { am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0) } catch (e: Exception) { Log.w("BabyCam", "volume", e) }
    }

    fun duck(on: Boolean) { ducked = on }

    /** Called every 250 ms: fades, timer, ducking while the parent talks. */
    @Synchronized
    fun tick(talkActive: Boolean) {
        ducked = talkActive
        if (currentId == null) return
        val now = SystemClock.elapsedRealtime()
        var env = 1f
        val elapsed = now - startedAt
        if (fadeIn && elapsed < 3000) env *= elapsed / 3000f
        if (stopAt > 0) {
            val left = stopAt - now
            if (left <= 0) { stopInternal(); onChange(); return }
            if (left < 20000) env *= left / 20000f
        }
        if (ducked) env *= 0.2f
        envelope = env
        media?.setVolume(env, env)
    }

    private fun startGenerated(gen: Generator) {
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(max(min, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        genRunning = true
        genThread = thread(name = "sound") {
            val buf = ShortArray(1024)
            var cur = 0f
            try {
                while (genRunning) {
                    val target = envelope
                    for (i in buf.indices) {
                        cur += (target - cur) * 0.0005f
                        buf[i] = (gen.next() * cur * 32767f).coerceIn(-32767f, 32767f).toInt().toShort()
                    }
                    track.write(buf, 0, buf.size)
                }
            } catch (e: Exception) {
                Log.w("BabyCam", "sound loop", e)
            } finally {
                try { track.stop() } catch (_: Exception) {}
                track.release()
            }
        }
    }

    fun release() = synchronized(this) { stopInternal() }
}
