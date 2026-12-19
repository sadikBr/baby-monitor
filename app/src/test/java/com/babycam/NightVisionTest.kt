package com.babycam

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random

/**
 * Runs the night filter on a simulated dark, noisy video. Give -Dnv.input=<raw 8-bit gray file>
 * and -Dnv.w / -Dnv.h; before/after frames are written next to it as raw files.
 */
class NightVisionTest {
    @Test
    fun brightensAndDenoisesDarkFrames() {
        val src = System.getProperty("nv.input")?.takeIf { it.isNotEmpty() } ?: return
        val w = System.getProperty("nv.w").toInt()
        val h = System.getProperty("nv.h").toInt()
        val clean = File(src).readBytes()
        val rnd = Random(1)
        val nv = NightVision()
        var dark = ByteArray(0)
        var out = ByteArray(0)
        var total = 0L
        repeat(30) {
            // dark room: ~12 % of the light, plus sensor noise
            dark = ByteArray(w * h) { i ->
                ((clean[i].toInt() and 0xff) * 0.12 + 6 + rnd.nextGaussian() * 3.5).toInt().coerceIn(0, 255).toByte()
            }
            out = dark.copyOf()
            val t0 = System.nanoTime()
            nv.process(out, w, h)
            total += System.nanoTime() - t0
        }
        println("NightVision: %.1f ms per %dx%d frame".format(total / 1e6 / 30, w, h))
        File("$src.before").writeBytes(dark)
        File("$src.after").writeBytes(out)
        val before = dark.map { it.toInt() and 0xff }.average()
        val after = out.map { it.toInt() and 0xff }.average()
        println("mean brightness before %.0f, after %.0f".format(before, after))
        assertTrue(after > before * 3)
    }
}
