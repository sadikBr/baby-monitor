package com.babycam

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Improves dark camera frames (the Y / brightness plane, in place):
 *  1. Motion-aware temporal denoising: still parts of the picture are averaged over several
 *     frames (removes grain), pixels that change a lot (movement) follow immediately (no ghosting).
 *  2. Auto-levels: the darkest / brightest tones are stretched to the full range (gain capped).
 *  3. CLAHE (contrast-limited adaptive histogram equalisation): brightness is balanced per area,
 *     so the dark cot is lifted without blowing out a bright doorway. The clip limit stops it
 *     from amplifying noise in flat areas.
 *  4. A gentle brightness curve towards a comfortable average, smoothed over frames (no flicker).
 */
class NightVision {
    private companion object {
        // the 8 neighbours of a pixel
        val DY = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)
        val DX = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
    }

    private val tilesX = 8
    private val tilesY = 6
    private val luts = ByteArray(tilesX * tilesY * 256)
    private val hist = IntArray(256)

    private var acc: IntArray? = null
    private var accW = 0
    private var accH = 0

    // per-size interpolation tables
    private var tabW = 0
    private var tabH = 0
    private var x0Tab = IntArray(0); private var x1Tab = IntArray(0); private var wxTab = IntArray(0)
    private var y0Tab = IntArray(0); private var y1Tab = IntArray(0); private var wyTab = IntArray(0)

    /** Contrast-limit for CLAHE. Higher = punchier but noisier. */
    var clip = 2.5f
    /** Target average brightness (0..255). */
    var target = 112f

    private var lo = -1f
    private var hi = -1f
    private var gamma = 1f
    private val lut = ByteArray(256)

    fun reset() { acc = null; lo = -1f; hi = -1f; gamma = 1f }

    private var tmp = ByteArray(0)

    fun process(y: ByteArray, w: Int, h: Int) {
        denoise(y, w, h)
        smoothFlat(y, w, h)
        levels(y, w, h)
        clahe(y, w, h)
        brighten(y, w, h)
    }

    /**
     * Edge-preserving 3x3 clean-up: a pixel brighter/darker than all 8 neighbours is pulled into
     * their range (removes speckles), and pixels close to their neighbourhood average are smoothed.
     */
    private fun smoothFlat(y: ByteArray, w: Int, h: Int) {
        if (tmp.size != y.size) tmp = ByteArray(y.size)
        System.arraycopy(y, 0, tmp, 0, y.size)
        for (yy in 1 until h - 1) {
            val r = yy * w
            for (xx in 1 until w - 1) {
                val i = r + xx
                var mn = 255; var mx = 0; var sum = 0
                for (k in 0 until 8) {
                    val n = tmp[i + DY[k] * w + DX[k]].toInt() and 0xff
                    sum += n
                    if (n < mn) mn = n
                    if (n > mx) mx = n
                }
                var v = tmp[i].toInt() and 0xff
                if (v > mx) v = mx else if (v < mn) v = mn
                val m = (sum + v) / 9
                y[i] = (if (kotlin.math.abs(v - m) <= 4) m else v).toByte()
            }
        }
    }

    private fun histogram(y: ByteArray, n: Int): Int {
        java.util.Arrays.fill(hist, 0)
        var count = 0
        var i = 0
        while (i < n) { hist[y[i].toInt() and 0xff]++; count++; i += 3 }
        return count
    }

    private fun percentile(count: Int, p: Float): Int {
        val want = (count * p).toInt()
        var cum = 0
        for (v in 0..255) { cum += hist[v]; if (cum > want) return v }
        return 255
    }

    private fun applyLut(y: ByteArray, n: Int) {
        for (i in 0 until n) y[i] = lut[y[i].toInt() and 0xff]
    }

    private fun levels(y: ByteArray, w: Int, h: Int) {
        val n = w * h
        val count = histogram(y, n)
        val pLo = percentile(count, 0.01f).toFloat()
        var pHi = percentile(count, 0.995f).toFloat()
        if (pHi - pLo < 24f) pHi = pLo + 24f            // cap the gain at ~10x
        if (lo < 0f) { lo = pLo; hi = pHi } else { lo += (pLo - lo) * 0.15f; hi += (pHi - hi) * 0.15f }
        val range = maxOf(hi - lo, 24f)
        for (v in 0..255) lut[v] = ((v - lo) * 255f / range).toInt().coerceIn(0, 255).toByte()
        applyLut(y, n)
    }

    private fun brighten(y: ByteArray, w: Int, h: Int) {
        val n = w * h
        var sum = 0L
        var i = 0
        var c = 0
        while (i < n) { sum += y[i].toInt() and 0xff; c++; i += 7 }
        val mean = (sum.toFloat() / maxOf(c, 1)).coerceIn(4f, 250f)
        val want = (kotlin.math.ln(target / 255f) / kotlin.math.ln(mean / 255f)).coerceIn(0.45f, 1.1f)
        gamma += (want - gamma) * 0.15f
        for (v in 0..255) lut[v] = (255.0 * Math.pow(v / 255.0, gamma.toDouble())).toInt().coerceIn(0, 255).toByte()
        applyLut(y, n)
    }

    private fun denoise(y: ByteArray, w: Int, h: Int) {
        val n = w * h
        var a = acc
        if (a == null || accW != w || accH != h) {
            a = IntArray(n) { (y[it].toInt() and 0xff) shl 4 }
            acc = a; accW = w; accH = h
            return
        }
        val t = 12 shl 4 // differences below ~12 levels are treated as noise
        for (i in 0 until n) {
            val c = (y[i].toInt() and 0xff) shl 4
            val old = a[i]
            val d = c - old
            val v = if (d > -t && d < t) old + ((d * 3) shr 4) else old + ((d * 3) shr 2)
            a[i] = v
            y[i] = (v shr 4).toByte()
        }
    }

    private fun buildTables(w: Int, h: Int, tw: Int, th: Int) {
        if (w == tabW && h == tabH) return
        tabW = w; tabH = h
        x0Tab = IntArray(w); x1Tab = IntArray(w); wxTab = IntArray(w)
        for (x in 0 until w) {
            val f = (x + 0.5f) / tw - 0.5f
            val i0 = floor(f).toInt()
            wxTab[x] = ((f - i0) * 256).toInt().coerceIn(0, 256)
            x0Tab[x] = i0.coerceIn(0, tilesX - 1)
            x1Tab[x] = (i0 + 1).coerceIn(0, tilesX - 1)
        }
        y0Tab = IntArray(h); y1Tab = IntArray(h); wyTab = IntArray(h)
        for (yy in 0 until h) {
            val f = (yy + 0.5f) / th - 0.5f
            val i0 = floor(f).toInt()
            wyTab[yy] = ((f - i0) * 256).toInt().coerceIn(0, 256)
            y0Tab[yy] = i0.coerceIn(0, tilesY - 1)
            y1Tab[yy] = (i0 + 1).coerceIn(0, tilesY - 1)
        }
    }

    private fun clahe(y: ByteArray, w: Int, h: Int) {
        val tw = (w + tilesX - 1) / tilesX
        val th = (h + tilesY - 1) / tilesY
        for (ty in 0 until tilesY) for (tx in 0 until tilesX) {
            java.util.Arrays.fill(hist, 0)
            val x0 = tx * tw; val x1 = min(w, x0 + tw)
            val y0 = ty * th; val y1 = min(h, y0 + th)
            var count = 0
            var yy = y0
            while (yy < y1) {
                val row = yy * w
                var xx = x0
                while (xx < x1) { hist[y[row + xx].toInt() and 0xff]++; count++; xx += 2 }
                yy += 2
            }
            val base = (ty * tilesX + tx) * 256
            if (count == 0) { for (i in 0..255) luts[base + i] = i.toByte(); continue }
            val limit = max(1, (clip * count / 256f).toInt())
            var excess = 0
            for (i in 0..255) if (hist[i] > limit) { excess += hist[i] - limit; hist[i] = limit }
            val add = excess / 256
            val rem = excess % 256
            for (i in 0..255) hist[i] += add + if (i < rem) 1 else 0
            var cum = 0
            for (i in 0..255) {
                cum += hist[i]
                luts[base + i] = (cum * 255 / count).coerceIn(0, 255).toByte()
            }
        }
        buildTables(w, h, tw, th)
        for (yy in 0 until h) {
            val r0 = y0Tab[yy] * tilesX
            val r1 = y1Tab[yy] * tilesX
            val wy = wyTab[yy]
            val row = yy * w
            for (xx in 0 until w) {
                val v = y[row + xx].toInt() and 0xff
                val c0 = x0Tab[xx]; val c1 = x1Tab[xx]; val wx = wxTab[xx]
                val a = luts[(r0 + c0) * 256 + v].toInt() and 0xff
                val b = luts[(r0 + c1) * 256 + v].toInt() and 0xff
                val c = luts[(r1 + c0) * 256 + v].toInt() and 0xff
                val d = luts[(r1 + c1) * 256 + v].toInt() and 0xff
                val top = a * (256 - wx) + b * wx
                val bot = c * (256 - wx) + d * wx
                y[row + xx] = ((top * (256 - wy) + bot * wy) shr 16).toByte()
            }
        }
    }
}
