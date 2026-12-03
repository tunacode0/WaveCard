package io.github.tunacode0.wavecard.core

import android.graphics.Path
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// Mac'teki WaveEngine.swift'in birebir karşılığı: aynı dalga parametreleri, aynı yol formülleri.

class Wave(
    val spatialFreq: Double, val baseSpeed: Double, val speedGain: Double, val lineWidth: Float,
    val attack: Double, val release: Double,
) {
    var phase = 0.0
    var level = 0.0
}

data class BandLevels(val bass: Float = 0f, val vocal: Float = 0f, val treble: Float = 0f, val rhythm: Float = 0f, val silent: Boolean = true)

class WaveEngine {
    val waves = listOf(
        Wave(1.15, 0.5, 6.5, 4.0f, 0.03, 0.30),   // Bass
        Wave(2.10, 0.7, 5.5, 2.8f, 0.05, 0.25),   // Vokal
        Wave(4.30, 1.0, 13.0, 1.6f, 0.02, 0.15),  // Tiz
        Wave(1.60, 0.6, 9.0, 2.2f, 0.01, 0.22),   // Ritim
    )
    var colors: List<Rgb> = Palette.fallback
        private set
    private var targetColors: List<Rgb> = Palette.fallback
    private var lastTime: Double? = null
    private var revealStart = Double.NEGATIVE_INFINITY
    /** Dalga yolunda kaç birimde bir nokta (2 = Mac ile aynı; yavaş telefonda daha seyrek) */
    var pathStepDiv = 2.0

    init { waves.forEachIndexed { i, w -> w.phase = i * 1.3 } }

    fun setTargetColors(c: List<Rgb>) { if (c.size >= 4) targetColors = c }
    fun snapColors(c: List<Rgb>) { if (c.size >= 4) { colors = c; targetColors = c } }

    fun beginReveal(now: Double) { revealStart = now }

    /** 0…1, ease-out cubic: dalgalar sıfırdan büyür, tutamak soldan kayar */
    fun reveal(now: Double): Double {
        val t = ((now - revealStart - 0.12) / 0.85).coerceIn(0.0, 1.0)
        return 1 - (1 - t).pow(3)
    }

    fun step(now: Double, levels: BandLevels, sensitivity: Double, speedMul: Double) {
        val dt = min(0.05, max(0.0, now - (lastTime ?: now)))
        lastTime = now
        if (dt <= 0) return
        val targets = listOf(levels.bass, levels.vocal, levels.treble, levels.rhythm).map { min(1.0, it * sensitivity) }
        for (i in waves.indices) {
            val w = waves[i]
            val tau = if (targets[i] > w.level) w.attack else w.release
            w.level += (targets[i] - w.level) * (1 - exp(-dt / tau))
            w.phase += (w.baseSpeed + w.speedGain * w.level) * speedMul * dt
            if (w.phase > 1000) w.phase -= 2 * PI * 100
        }
        val k = 1 - exp(-dt / 0.6)
        colors = colors.mapIndexed { i, c -> if (i < targetColors.size) c + (targetColors[i] - c) * k else c }
    }

    /** Çizim fazı: temanın akış yönüne göre */
    fun renderPhase(i: Int, dir: FlowDirection): Double {
        val p = waves[i].phase
        return when (dir) {
            FlowDirection.right -> p
            FlowDirection.left -> -p
            FlowDirection.still -> 1.1 * sin(p * 0.45) + i * 1.3
        }
    }

    /** Samsung tarzı çizgi dalga: baseline'ın üstünde, uçlarda çizgiye iner */
    fun linePath(out: Path, i: Int, phase: Double, x0: Double, x1: Double, baseline: Double, maxAmp: Double, refWidth: Double) {
        out.reset()
        val span = x1 - x0
        if (span <= 2) return
        val w = waves[i]
        val amp = maxAmp * (0.10 + 0.90 * w.level)
        val steps = max(8, (span / pathStepDiv).toInt())
        for (s in 0..steps) {
            val t = s.toDouble() / steps
            val x = x0 + t * span
            val u = x / refWidth
            val env = sin(PI * t).pow(1.2)
            val shape = 0.5 + 0.35 * sin(2 * PI * w.spatialFreq * u - phase) +
                0.15 * sin(2 * PI * w.spatialFreq * 2.13 * u - 1.37 * phase)
            val y = baseline - amp * env * max(0.0, shape)
            if (s == 0) out.moveTo(x.toFloat(), y.toFloat()) else out.lineTo(x.toFloat(), y.toFloat())
        }
    }

    /**
     * Aynı çizgi dalga, Path yerine Canvas.drawLines biçiminde (x0,y0,x1,y1, x1,y1,x2,y2 …).
     * Path her karede değiştiği için Android onu her karede işlemcide üçgenlere çevirir (yuvarlak birleşimli kalın
     * çizgilerde çok pahalı); kısa çizgi parçalarını ise ekran kartı doğrudan çizer. Döner: kullanılan float sayısı.
     */
    fun linePoints(i: Int, phase: Double, x0: Double, x1: Double, baseline: Double, maxAmp: Double, refWidth: Double): Int {
        val span = x1 - x0
        if (span <= 2) return 0
        val w = waves[i]
        val amp = maxAmp * (0.10 + 0.90 * w.level)
        val steps = max(8, (span / pathStepDiv).toInt())
        if (points.size < steps * 4) points = FloatArray(steps * 4 + 16)
        var px = 0f; var py = 0f; var n = 0
        for (s in 0..steps) {
            val t = s.toDouble() / steps
            val x = x0 + t * span
            val u = x / refWidth
            val env = sin(PI * t).pow(1.2)
            val shape = 0.5 + 0.35 * sin(2 * PI * w.spatialFreq * u - phase) +
                0.15 * sin(2 * PI * w.spatialFreq * 2.13 * u - 1.37 * phase)
            val fx = x.toFloat(); val fy = (baseline - amp * env * max(0.0, shape)).toFloat()
            if (s > 0) { points[n++] = px; points[n++] = py; points[n++] = fx; points[n++] = fy }
            px = fx; py = fy
        }
        return n
    }

    /** linePoints çıktısı (yeniden kullanılır: her karede yeni dizi yok) */
    var points = FloatArray(1024)
        private set

    /** One UI tarzı dolu tepe */
    fun hillPath(out: Path, i: Int, phase: Double, freq: Double, x0: Double, x1: Double, baseline: Double, maxAmp: Double, refWidth: Double) {
        out.reset()
        val span = x1 - x0
        if (span <= 2) return
        val w = waves[i]
        val amp = maxAmp * (0.30 + 0.70 * w.level)
        val steps = max(8, (span / pathStepDiv).toInt())
        val offset = i * 1.3
        out.moveTo(x0.toFloat(), baseline.toFloat())
        for (s in 0..steps) {
            val t = s.toDouble() / steps
            val x = x0 + t * span
            val u = x / refWidth
            val env = sin(PI * t).pow(0.5)
            val raw = 0.78 * sin(2 * PI * freq * u - phase + offset) + 0.22 * sin(2 * PI * freq * 1.9 * u - 1.3 * phase + offset)
            val hill = max(0.0, raw).pow(1.35)
            out.lineTo(x.toFloat(), (baseline - amp * env * hill).toFloat())
        }
        out.lineTo(x1.toFloat(), baseline.toFloat())
        out.close()
    }

    companion object {
        /** 120 BPM'lik sahte şarkı (gerçek ses alınamazken, çalarken) — Mac ile aynı */
        fun demoLevels(t: Double): BandLevels {
            val beat = t * 2.0
            val kick = exp(-(beat - floor(beat)) * 5.5)
            val off = beat + 0.5
            val hat = exp(-(off - floor(off)) * 9)
            val swell = 0.5 + 0.5 * sin(t * 0.35)
            fun c(x: Double) = x.coerceIn(0.0, 1.0).toFloat()
            return BandLevels(
                bass = c(0.22 + 0.62 * kick * (0.7 + 0.3 * swell)),
                vocal = c(0.3 + 0.22 * sin(t * 1.7) + 0.14 * sin(t * 4.3 + 1) + 0.15 * swell),
                treble = c(0.18 + 0.48 * hat + 0.08 * sin(t * 7)),
                rhythm = c(kick * 0.85),
                silent = false,
            )
        }
    }
}
