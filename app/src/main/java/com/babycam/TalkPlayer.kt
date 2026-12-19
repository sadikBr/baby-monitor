package com.babycam

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import kotlin.math.max

/** Plays the parent's voice (16 kHz mono PCM16 LE) through the speaker. */
class TalkPlayer(private val onTalk: () -> Unit) {
    private var track: AudioTrack? = null
    @Volatile private var lastData = 0L
    private var carry: Byte? = null

    val active get() = SystemClock.elapsedRealtime() - lastData < 1500

    @Synchronized
    fun write(data: ByteArray, len: Int) {
        if (len <= 0) return
        val t = track ?: create().also { track = it; it.play() }
        lastData = SystemClock.elapsedRealtime()
        onTalk()
        // keep whole 16-bit samples
        var bytes = data.copyOf(len)
        carry?.let { c -> bytes = byteArrayOf(c) + bytes; carry = null }
        if (bytes.size % 2 == 1) { carry = bytes.last(); bytes = bytes.copyOf(bytes.size - 1) }
        if (bytes.isNotEmpty()) t.write(bytes, 0, bytes.size)
    }

    @Synchronized
    fun idleCheck() {
        val t = track ?: return
        if (SystemClock.elapsedRealtime() - lastData > 4000) {
            try { t.stop() } catch (_: Exception) {}
            t.release()
            track = null
            carry = null
        }
    }

    @Synchronized
    fun release() {
        track?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        track = null
    }

    private fun create(): AudioTrack {
        val rate = AudioHub.RATE
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(max(min, rate)) // ~0.5 s
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }
}
