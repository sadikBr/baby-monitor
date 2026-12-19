package com.babycam

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Captures the microphone, fans raw PCM out to listeners and detects crying/noise.
 * Format sent to listeners: 16 kHz, mono, signed 16-bit little-endian.
 */
class AudioHub(private val onLoud: (Double) -> Unit) {
    companion object {
        const val RATE = 16000
        const val FRAME = 1600 // 100 ms
        private const val RING = 30 // 3 s of frames
    }

    private val listeners = CopyOnWriteArrayList<ArrayBlockingQueue<ByteArray>>()
    @Volatile var levelDb = -90.0; private set
    @Volatile var bgDb = -90.0; private set
    @Volatile var loud = false; private set
    @Volatile var error: String? = null; private set
    @Volatile var suppressUntil = 0L
    @Volatile private var fastAdaptUntil = 0L
    @Volatile private var running = false
    private var worker: Thread? = null
    private val ring = BooleanArray(RING)
    private var ringPos = 0
    private var lastAlert = 0L

    val listenerCount get() = listeners.size

    /** Optional on-device sound recogniser, fed with the last ~1 s of audio twice a second. */
    @Volatile var classifier: SoundClassifier? = null
    @Volatile var onScores: ((Long, FloatArray) -> Unit)? = null
    private val window = FloatArray(SoundClassifier.WINDOW)
    private var windowPos = 0
    private var windowFilled = false
    private var frameNo = 0L
    private val clsExec = Executors.newSingleThreadExecutor()
    private val clsBusy = AtomicBoolean(false)

    private fun feedClassifier(buf: ShortArray) {
        for (v in buf) {
            window[windowPos] = v / 32768f
            windowPos++
            if (windowPos == window.size) { windowPos = 0; windowFilled = true }
        }
        frameNo++
        val c = classifier ?: return
        if (frameNo % 5 != 0L || !windowFilled || !clsBusy.compareAndSet(false, true)) return
        val copy = FloatArray(window.size)
        val tail = window.size - windowPos
        System.arraycopy(window, windowPos, copy, 0, tail)
        System.arraycopy(window, 0, copy, tail, windowPos)
        clsExec.execute {
            try {
                val now = System.currentTimeMillis()
                val scores = c.classify(copy)
                if (now >= suppressUntil) onScores?.invoke(now, scores)
            } catch (e: Exception) {
                Log.w("BabyCam", "classify", e)
            } finally {
                clsBusy.set(false)
            }
        }
    }

    fun addListener(): ArrayBlockingQueue<ByteArray> = ArrayBlockingQueue<ByteArray>(50).also { listeners.add(it) }
    fun removeListener(q: ArrayBlockingQueue<ByteArray>) { listeners.remove(q) }

    /** Lets the background level follow quickly, e.g. right after a calming sound starts or stops. */
    fun fastAdapt(ms: Long) { fastAdaptUntil = System.currentTimeMillis() + ms }

    @SuppressLint("MissingPermission")
    fun start() {
        running = true
        worker = thread(name = "mic") {
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuf, FRAME * 2 * 4))
            } catch (e: Exception) {
                error = "Microphone error: ${e.message}"; return@thread
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                error = "Microphone unavailable"; rec.release(); return@thread
            }
            rec.startRecording()
            val buf = ShortArray(FRAME)
            try {
                while (running) {
                    var off = 0
                    while (off < FRAME && running) {
                        val n = rec.read(buf, off, FRAME - off)
                        if (n <= 0) { Thread.sleep(20); continue }
                        off += n
                    }
                    if (!running) break
                    analyze(buf)
                    feedClassifier(buf)
                    if (listeners.isNotEmpty()) {
                        val bytes = ByteArray(FRAME * 2)
                        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(buf)
                        for (q in listeners) q.offer(bytes)
                    }
                }
            } catch (e: Exception) {
                Log.w("BabyCam", "mic loop", e)
                error = "Microphone stopped: ${e.message}"
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
            }
        }
    }

    fun stop() {
        running = false
        worker?.join(1000)
        clsExec.shutdown()
    }

    // Background level = 20th percentile of the last 60 s. Crying has pauses, so it rarely
    // fills 80 % of a minute, while steady sounds (fan, white noise) become "background" fast.
    private val history = DoubleArray(600)
    private var histCount = 0
    private var histPos = 0
    private var startedAt = 0L

    private fun analyze(buf: ShortArray) {
        var sum = 0.0
        for (s in buf) { val v = s.toDouble(); sum += v * v }
        val rms = sqrt(sum / buf.size)
        val db = if (rms < 1.0) -90.0 else max(-90.0, 20 * log10(rms / 32768.0))
        levelDb = db
        val now = System.currentTimeMillis()
        if (startedAt == 0L) startedAt = now
        if (now < fastAdaptUntil && histCount > 0) { histCount = 0; histPos = 0 } // re-learn after a sound starts/stops

        // ignore the all-zero frames some phones produce while the mic starts
        if (rms >= 1.0 || now - startedAt > 3000) {
            history[histPos] = db
            histPos = (histPos + 1) % history.size
            if (histCount < history.size) histCount++
        }
        if (histCount > 0) {
            val sorted = history.copyOf(histCount).apply { sort() }
            bgDb = sorted[(histCount * 0.2).toInt().coerceAtMost(histCount - 1)]
        }

        val margin = Prefs.margin.toDouble()
        val warmingUp = now - startedAt < 5000 || histCount < 30
        val isLoud = !warmingUp && db > bgDb + margin && db > -62.0
        val suppressed = now < fastAdaptUntil || now < suppressUntil
        ring[ringPos] = isLoud && !suppressed
        ringPos = (ringPos + 1) % RING
        val count = ring.count { it }
        loud = count >= 8
        if (count >= 15 && now - lastAlert > Prefs.cooldownSec * 1000L) {
            lastAlert = now
            onLoud(db)
        }
    }
}
