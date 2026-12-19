package com.babycam

import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Calming sounds synthesised on the phone, so nothing needs downloading. */
fun interface Generator { fun next(): Float }

object Sounds {
    data class Builtin(val id: String, val name: String, val emoji: String)

    val BUILTIN = listOf(
        Builtin("white", "White noise", "🌫️"),
        Builtin("pink", "Pink noise", "🌸"),
        Builtin("brown", "Brown noise", "🟤"),
        Builtin("ocean", "Ocean waves", "🌊"),
        Builtin("rain", "Soft rain", "🌧️"),
        Builtin("heartbeat", "Heartbeat", "💓"),
        Builtin("lullaby", "Brahms lullaby", "🎵"),
        Builtin("twinkle", "Twinkle twinkle", "⭐"),
    )

    fun create(id: String, rate: Int): Generator? = when (id) {
        "white" -> White()
        "pink" -> Pink()
        "brown" -> Brown()
        "ocean" -> Ocean(rate)
        "rain" -> Rain(rate)
        "heartbeat" -> Heartbeat(rate)
        "lullaby" -> Melody(rate, BRAHMS, 66.0)
        "twinkle" -> Melody(rate, TWINKLE, 80.0)
        else -> null
    }

    private const val C4 = 60; private const val D4 = 62; private const val E4 = 64; private const val F4 = 65
    private const val G4 = 67; private const val A4 = 69; private const val B4 = 71; private const val C5 = 72

    // (midi note, beats). Brahms' Wiegenlied (public domain), simplified.
    private val BRAHMS = listOf(
        E4 to .5, E4 to .5, G4 to 2.0, E4 to .5, E4 to .5, G4 to 2.0,
        E4 to .5, G4 to .5, C5 to 1.0, B4 to 1.5, A4 to .5, A4 to 1.0, G4 to 1.0,
        D4 to .5, E4 to .5, F4 to 1.0, D4 to 1.0, D4 to .5, E4 to .5, F4 to 2.0,
        D4 to .5, F4 to .5, B4 to 1.0, A4 to 1.0, G4 to 1.0, B4 to 1.0, C5 to 2.0,
        C4 to .5, C4 to .5, C5 to 2.0, A4 to .5, F4 to .5, G4 to 2.0,
        E4 to .5, C4 to .5, F4 to 1.0, G4 to 1.0, A4 to 1.0, G4 to 2.0,
        C4 to .5, C4 to .5, C5 to 2.0, A4 to .5, F4 to .5, G4 to 2.0,
        E4 to .5, C4 to .5, F4 to 1.0, E4 to 1.0, D4 to 1.0, C4 to 3.0,
    )

    // Twinkle Twinkle Little Star (traditional, public domain)
    private val TWINKLE = listOf(
        C4 to 1.0, C4 to 1.0, G4 to 1.0, G4 to 1.0, A4 to 1.0, A4 to 1.0, G4 to 2.0,
        F4 to 1.0, F4 to 1.0, E4 to 1.0, E4 to 1.0, D4 to 1.0, D4 to 1.0, C4 to 2.0,
        G4 to 1.0, G4 to 1.0, F4 to 1.0, F4 to 1.0, E4 to 1.0, E4 to 1.0, D4 to 2.0,
        G4 to 1.0, G4 to 1.0, F4 to 1.0, F4 to 1.0, E4 to 1.0, E4 to 1.0, D4 to 2.0,
        C4 to 1.0, C4 to 1.0, G4 to 1.0, G4 to 1.0, A4 to 1.0, A4 to 1.0, G4 to 2.0,
        F4 to 1.0, F4 to 1.0, E4 to 1.0, E4 to 1.0, D4 to 1.0, D4 to 1.0, C4 to 3.0,
    )
}

private class White : Generator {
    private val r = Random()
    override fun next() = (r.nextFloat() * 2f - 1f) * 0.25f
}

private class Pink : Generator {
    private val r = Random()
    private var b0 = 0f; private var b1 = 0f; private var b2 = 0f; private var b3 = 0f
    private var b4 = 0f; private var b5 = 0f; private var b6 = 0f
    override fun next(): Float {
        val w = r.nextFloat() * 2f - 1f
        b0 = 0.99886f * b0 + w * 0.0555179f
        b1 = 0.99332f * b1 + w * 0.0750759f
        b2 = 0.96900f * b2 + w * 0.1538520f
        b3 = 0.86650f * b3 + w * 0.3104856f
        b4 = 0.55000f * b4 + w * 0.5329522f
        b5 = -0.7616f * b5 - w * 0.0168980f
        val out = b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362f
        b6 = w * 0.115926f
        return out * 0.07f
    }
}

private class Brown : Generator {
    private val r = Random()
    private var last = 0f
    override fun next(): Float {
        val w = r.nextFloat() * 2f - 1f
        last = (last + 0.02f * w) / 1.02f
        return last * 2.5f
    }
}

private class Ocean(private val rate: Int) : Generator {
    private val r = Random()
    private val brown = Brown()
    private val pink = Pink()
    private var pos = 0
    private var len = newLen()
    private fun newLen() = ((7.0 + r.nextDouble() * 5.0) * rate).toInt()
    override fun next(): Float {
        val x = sin(PI * pos / len).toFloat()
        val swell = x * x
        pos++
        if (pos >= len) { pos = 0; len = newLen() }
        return (brown.next() * 0.9f + pink.next() * 0.6f * swell) * (0.3f + 0.7f * swell)
    }
}

private class Rain(private val rate: Int) : Generator {
    private val r = Random()
    private val pink = Pink()
    private var drop = 0f
    private var lp = 0f
    override fun next(): Float {
        if (r.nextInt(rate) < 40) drop = 0.15f + r.nextFloat() * 0.25f
        drop *= 0.996f
        val crackle = (r.nextFloat() * 2f - 1f) * drop
        lp += (crackle - lp) * 0.35f
        return pink.next() * 0.8f + lp * 0.6f
    }
}

private class Heartbeat(private val rate: Int) : Generator {
    private val period = rate * 60 / 66
    private val gap = (0.30 * rate).toInt()
    private var n = 0
    private fun thump(i: Int, amp: Double): Double {
        if (i < 0) return 0.0
        val t = i.toDouble() / rate
        if (t > 0.3) return 0.0
        return amp * exp(-t * 20) * (sin(2 * PI * 70 * t) * 0.6 + sin(2 * PI * 140 * t) * 0.45 + sin(2 * PI * 280 * t) * 0.2)
    }
    override fun next(): Float {
        val s = thump(n, 0.9) + thump(n - gap, 0.65)
        n++
        if (n >= period) n = 0
        return s.toFloat()
    }
}

/** Soft music-box melody, rendered once into memory and looped. */
private class Melody(rate: Int, notes: List<Pair<Int, Double>>, bpm: Double) : Generator {
    private val data: FloatArray
    private var pos = 0

    init {
        val beat = 60.0 / bpm
        val totalBeats = notes.sumOf { it.second }
        val len = ((totalBeats * beat + 3.0) * rate).toInt()
        data = FloatArray(len)
        var tBeats = 0.0
        for ((midi, beats) in notes) {
            val f = 440.0 * 2.0.pow((midi + 12 - 69) / 12.0) // one octave up: music box
            val start = (tBeats * beat * rate).toInt()
            val dur = min((2.5 * rate).toInt(), len - start)
            for (i in 0 until dur) {
                val t = i.toDouble() / rate
                val env = min(1.0, t / 0.006) * exp(-t * 2.0)
                val v = sin(2 * PI * f * t) +
                    0.30 * sin(4 * PI * f * t) * exp(-t * 3) +
                    0.10 * sin(6 * PI * f * t) * exp(-t * 6)
                data[start + i] += (v * env * 0.2).toFloat()
            }
            tBeats += beats
        }
    }

    override fun next(): Float {
        val v = data[pos]
        pos++
        if (pos >= data.size) pos = 0
        return v
    }
}
