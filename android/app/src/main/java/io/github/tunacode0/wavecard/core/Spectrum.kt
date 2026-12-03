package io.github.tunacode0.wavecard.core

import android.media.audiofx.Visualizer
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/**
 * Telefonda çalan tüm sesten bant seviyeleri (Visualizer oturum 0). Mac'teki SpectrumAnalyzer ile aynı
 * bantlar ve otomatik kazanç. Yalnızca kart açıkken çalışır; ses yoksa ya da üretici sıfır veriyorsa
 * `available` false olur ve dalgalar demo ritme geçer.
 */
class Spectrum {
    @Volatile private var viz: Visualizer? = null
    private val starter = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var starting = false
    private var fft = ByteArray(0)
    private var sampleRate = 48_000.0
    private val peakDB = floatArrayOf(-20f, -20f, -20f)
    private var slowBass = 0f; private var slowMid = 0f; private var slowHigh = 0f
    private var lastNanos = 0L
    private var zeroSince = 0L

    /** Son ~1,5 sn'de gerçek (sıfır olmayan) veri geldi mi */
    var available = false
        private set

    /**
     * Visualizer(0) oluşturmak ses sunucusuna birkaç sistem çağrısı demek (zayıf telefonda onlarca ms):
     * kart açılırken ana iş parçacığını bekletmesin diye arka planda başlatılır; hazır olunca analyze() kullanır.
     */
    fun startAsync() {
        if (viz != null || starting) return
        starting = true
        starter.execute { try { startNow() } finally { starting = false } }
    }

    private fun startNow(): Boolean {
        if (viz != null) return true
        return try {
            val v = Visualizer(0)
            v.enabled = false
            v.captureSize = min(1024, Visualizer.getCaptureSizeRange()[1])
            v.enabled = true
            fft = ByteArray(v.captureSize)
            sampleRate = v.samplingRate / 1000.0
            viz = v
            zeroSince = System.nanoTime()
            true
        } catch (_: Throwable) {
            viz = null; available = false; false
        }
    }

    fun stop() {
        if (starting) { starter.execute { stop() }; return }
        viz?.let { runCatching { it.enabled = false; it.release() } }
        viz = null
        available = false
    }

    /** Her karede çağrılır */
    /** Son sonuç: Visualizer'a (ses sunucusuna sistem çağrısı) saniyede en fazla 30 kez sorulur */
    private var lastLevels = BandLevels()
    private var lastQuery = 0L

    fun analyze(): BandLevels {
        val v = viz ?: return BandLevels()
        val now = System.nanoTime()
        if (now - lastQuery < 30_000_000L) return lastLevels
        lastQuery = now
        return analyzeNow(v, now).also { lastLevels = it }
    }

    private fun analyzeNow(v: Visualizer, now: Long): BandLevels {
        val dt = if (lastNanos == 0L) 1f / 60 else min(0.1f, (now - lastNanos) / 1e9f)
        lastNanos = now
        if (runCatching { v.getFft(fft) }.getOrDefault(-1) != Visualizer.SUCCESS) return BandLevels()

        val n = fft.size              // captureSize; fft[0]=dc, fft[1]=nyquist, sonra (re, im) çiftleri
        val bins = n / 2
        val binHz = sampleRate / n
        fun power(lo: Double, hi: Double): Float {
            val a = max(1, (lo / binHz).toInt()); val b = min(bins - 1, (hi / binHz).toInt())
            if (b < a) return 0f
            var sum = 0f
            for (k in a..b) {
                val re = fft[2 * k].toFloat(); val im = fft[2 * k + 1].toFloat()
                sum += re * re + im * im
            }
            return sum / (b - a + 1) / (128f * 128f)
        }
        val pb = power(25.0, 160.0); val pv = power(300.0, 3400.0); val pt = power(5000.0, 15000.0)
        if (pb + pv + pt <= 1e-9f) {
            // Sessizlik ya da üretici sıfır döndürüyor
            if (now - zeroSince > 1_500_000_000L) available = false
            for (i in 0..2) peakDB[i] -= 6 * dt
            val fade = exp(-dt / 0.08f)
            slowBass *= fade; slowMid *= fade; slowHigh *= fade
            return BandLevels()
        }
        zeroSince = now
        available = true
        val bass = normalized(pb, 0, dt); val vocal = normalized(pv, 1, dt); val treble = normalized(pt, 2, dt)
        val flux = max(0f, bass - slowBass) * 1.6f + max(0f, vocal - slowMid) * 0.5f + max(0f, treble - slowHigh) * 0.5f
        val follow = 1 - exp(-dt / 0.065f)
        slowBass += (bass - slowBass) * follow; slowMid += (vocal - slowMid) * follow; slowHigh += (treble - slowHigh) * follow
        return BandLevels(bass, vocal, treble, min(1f, flux * 2.2f), silent = false)
    }

    private fun normalized(power: Float, band: Int, dt: Float): Float {
        val db = 10 * log10(power + 1e-12f)
        if (db > peakDB[band]) peakDB[band] = db else peakDB[band] -= 4.8f * dt
        val range = 28f
        val v = ((db - (peakDB[band] - range)) / range).coerceIn(0f, 1f)
        return v * v
    }
}
