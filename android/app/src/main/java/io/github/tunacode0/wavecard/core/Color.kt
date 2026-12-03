package io.github.tunacode0.wavecard.core

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// Mac sürümündeki Palette.swift + Harmony'nin birebir karşılığı (aynı formüller → aynı renkler).

data class Rgb(val r: Double, val g: Double, val b: Double) {
    operator fun plus(o: Rgb) = Rgb(r + o.r, g + o.g, b + o.b)
    operator fun minus(o: Rgb) = Rgb(r - o.r, g - o.g, b - o.b)
    operator fun times(k: Double) = Rgb(r * k, g * k, b * k)
    operator fun div(k: Double) = Rgb(r / k, g / k, b / k)
    fun dist2(o: Rgb): Double { val d = this - o; return d.r * d.r + d.g * d.g + d.b * d.b }
    fun argb(alpha: Double = 1.0): Int = Color.argb(
        (alpha.coerceIn(0.0, 1.0) * 255).toInt(),
        (r.coerceIn(0.0, 1.0) * 255).toInt(),
        (g.coerceIn(0.0, 1.0) * 255).toInt(),
        (b.coerceIn(0.0, 1.0) * 255).toInt(),
    )
    /** Beyaza doğru karıştır */
    fun towardWhite(k: Double) = this + (WHITE - this) * k

    companion object {
        val WHITE = Rgb(1.0, 1.0, 1.0)
        val ZERO = Rgb(0.0, 0.0, 0.0)
    }
}

enum class Harmony { analogous, complementary, triadic, monochrome;

    fun colors(base: Rgb): List<Rgb> {
        val h = Palette.hsv(base)
        return colors(h.r, max(0.5, h.g), max(0.85, h.b))
    }

    fun colors(h: Double, s: Double, v: Double): List<Rgb> {
        fun c(dh: Double, ss: Double = 1.0, vv: Double = 1.0): Rgb {
            var hue = (h + dh) % 1.0
            if (hue < 0) hue += 1
            return Palette.rgb(Rgb(hue, min(1.0, s * ss), min(1.0, v * vv)))
        }
        return when (this) {
            analogous -> listOf(c(0.0), c(0.07), c(-0.07), c(0.14, 0.9))
            complementary -> listOf(c(0.0), c(0.5), c(0.05, 0.8), c(0.55, 0.85))
            triadic -> listOf(c(0.0), c(1.0 / 3), c(2.0 / 3), c(0.08, 0.85))
            monochrome -> listOf(c(0.0), c(0.0, 0.55, 1.0), c(0.0, 0.3, 1.0), c(0.0, 0.8, 0.7))
        }
    }
}

object Palette {
    /** Kapak yokken: One UI'daki pembe / mor / mavi / kırmızı */
    val fallback = listOf(
        Rgb(1.00, 0.30, 0.62), Rgb(0.62, 0.36, 1.00), Rgb(0.28, 0.58, 1.00), Rgb(1.00, 0.36, 0.36),
    )

    /** Kapaktan 4 canlı renk (küçük k-means, Mac ile aynı) */
    fun extract(image: Bitmap, count: Int = 4): List<Rgb> {
        val side = 40
        val small = Bitmap.createScaledBitmap(image.copy(Bitmap.Config.ARGB_8888, false), side, side, true)
        val px = IntArray(side * side)
        small.getPixels(px, 0, side, 0, 0, side, side)
        val all = px.map { Rgb(Color.red(it) / 255.0, Color.green(it) / 255.0, Color.blue(it) / 255.0) }
        var pixels = all.filter { val h = hsv(it); h.g > 0.22 && h.b > 0.22 }
        if (pixels.size < 30) pixels = all

        val k = 6
        val byHue = pixels.sortedBy { hsv(it).r }
        val centers = MutableList(k) { byHue[min(byHue.size - 1, it * byHue.size / k)] }
        var counts = IntArray(k)
        repeat(10) {
            val sums = MutableList(k) { Rgb.ZERO }
            counts = IntArray(k)
            for (p in pixels) {
                var best = 0; var bestD = Double.MAX_VALUE
                for (c in 0 until k) { val d = p.dist2(centers[c]); if (d < bestD) { bestD = d; best = c } }
                sums[best] = sums[best] + p
                counts[best]++
            }
            for (c in 0 until k) if (counts[c] > 0) centers[c] = sums[c] / counts[c].toDouble()
        }
        val ranked = (0 until k).filter { counts[it] > 0 }.sortedByDescending { score(centers[it], counts[it]) }
        val chosen = mutableListOf<Rgb>()
        for (idx in ranked) {
            val c = vivid(centers[idx])
            if (chosen.all { hueDistance(it, c) > 0.06 || it.dist2(c) > 0.08 }) chosen.add(c)
            if (chosen.size == count) break
        }
        val shifts = listOf(0.08, -0.08, 0.5, 0.16, -0.16)
        var si = 0
        while (chosen.size < count) {
            val base = chosen.firstOrNull() ?: fallback[0]
            val h = hsv(base)
            var hue = (h.r + shifts[si % shifts.size]) % 1.0
            if (hue < 0) hue += 1
            chosen.add(rgb(Rgb(hue, h.g, h.b)))
            si++
        }
        return chosen
    }

    /** Kapaksız şarkı: şarkı adından her seferinde aynı çıkan palet (FNV-1a, Mac ile aynı) */
    fun forTrack(key: String): List<Rgb> {
        var h = -0x340d631b7bdddcdbL   // 0xcbf29ce484222325
        for (byte in key.toByteArray(Charsets.UTF_8)) {
            h = h xor (byte.toLong() and 0xff)
            h *= 0x100000001b3L
        }
        val u = h.toULong()
        val hue = (u % 3600uL).toDouble() / 3600
        val schemes = listOf(Harmony.analogous, Harmony.triadic, Harmony.complementary)
        return schemes[((u shr 20) % 3uL).toInt()].colors(hue, 0.72, 0.95)
    }

    private fun score(c: Rgb, n: Int): Double { val h = hsv(c); return n * (0.25 + h.g) * (0.35 + h.b) }
    private fun vivid(c: Rgb): Rgb { val h = hsv(c); return rgb(Rgb(h.r, min(1.0, max(h.g, 0.55)), max(h.b, 0.88))) }
    private fun hueDistance(a: Rgb, b: Rgb): Double { val d = abs(hsv(a).r - hsv(b).r); return min(d, 1 - d) }

    /** (h, s, v) — Rgb alanlarında taşınır */
    fun hsv(c: Rgb): Rgb {
        val mx = max(c.r, max(c.g, c.b)); val mn = min(c.r, min(c.g, c.b)); val d = mx - mn
        var h = 0.0
        if (d > 0) {
            h = when (mx) {
                c.r -> ((c.g - c.b) / d) % 6
                c.g -> (c.b - c.r) / d + 2
                else -> (c.r - c.g) / d + 4
            } / 6
            if (h < 0) h += 1
        }
        return Rgb(h, if (mx == 0.0) 0.0 else d / mx, mx)
    }

    fun rgb(hsv: Rgb): Rgb {
        val h = hsv.r * 6; val s = hsv.g; val v = hsv.b
        val i = floor(h).toInt().mod(6); val f = h - floor(h)
        val p = v * (1 - s); val q = v * (1 - s * f); val t = v * (1 - s * (1 - f))
        return when (i) {
            0 -> Rgb(v, t, p); 1 -> Rgb(q, v, p); 2 -> Rgb(p, v, t)
            3 -> Rgb(p, q, v); 4 -> Rgb(t, p, v); else -> Rgb(v, p, q)
        }
    }
}
