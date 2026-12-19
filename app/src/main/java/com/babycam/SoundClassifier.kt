package com.babycam

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Google's YAMNet sound classifier (AudioSet, 521 classes, Apache-2.0), running on the phone.
 * Input: 0.975 s of 16 kHz mono audio as floats in [-1, 1].
 */
class SoundClassifier(ctx: Context) {
    companion object { const val WINDOW = 15600 }

    private val interp: Interpreter
    private val labels: List<String>
    private val out = Array(1) { FloatArray(521) }

    init {
        val bytes = ctx.assets.open("yamnet.tflite").use { it.readBytes() }
        val bb = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        bb.put(bytes); bb.rewind()
        interp = Interpreter(bb, Interpreter.Options().setNumThreads(2))
        labels = ctx.assets.open("yamnet_labels.txt").bufferedReader().readLines()
    }

    fun index(name: String) = labels.indexOf(name)
    fun label(i: Int) = labels.getOrElse(i) { "?" }

    @Synchronized
    fun classify(samples: FloatArray): FloatArray {
        interp.run(samples, out)
        return out[0].copyOf()
    }

    fun close() = interp.close()
}
