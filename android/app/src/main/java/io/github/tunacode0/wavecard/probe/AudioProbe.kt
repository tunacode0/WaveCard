package io.github.tunacode0.wavecard.probe

import android.media.audiofx.Visualizer
import io.github.tunacode0.wavecard.core.L
import android.os.Handler
import android.os.Looper
import kotlin.math.hypot
import kotlin.math.min

/**
 * Visualizer(0) testi: telefonda çalan TÜM sesin karışımından FFT alınabiliyor mu?
 * Bazı üreticiler (MIUI dahil olabilir) bunu kapatır ya da hep sıfır döndürür.
 * 8 saniye boyunca kaç karede sıfırdan farklı veri geldiğini sayar. Ses kaydedilmez.
 */
object AudioProbe {
    private var viz: Visualizer? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile var level = 0f
        private set

    fun start(seconds: Int = 8) {
        stop()
        ProbeState.audio.value = AudioResult(running = true, status = L("Listening…", "Dinleniyor…"))
        val v = try {
            Visualizer(0)
        } catch (e: Throwable) {
            finish(L("Couldn’t open Visualizer(0): ", "Visualizer(0) açılamadı: ") + "${e.javaClass.simpleName} ${e.message ?: ""}")
            return
        }
        try {
            v.enabled = false
            val range = Visualizer.getCaptureSizeRange()
            v.captureSize = min(1024, range[1])
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vz: Visualizer?, wave: ByteArray?, rate: Int) {}
                override fun onFftDataCapture(vz: Visualizer?, fft: ByteArray?, rate: Int) {
                    fft ?: return
                    // fft: [dc, nyquist, re1, im1, re2, im2, …]; düşük frekansların enerjisi
                    var sum = 0.0
                    val bins = min(64, fft.size / 2 - 1)
                    for (k in 1..bins) sum += hypot(fft[2 * k].toDouble(), fft[2 * k + 1].toDouble())
                    val l = (sum / (bins * 128.0)).toFloat().coerceIn(0f, 1f)
                    level = l
                    val a = ProbeState.audio.value
                    ProbeState.audio.value = a.copy(
                        level = l,
                        peak = maxOf(a.peak, l),
                        frames = a.frames + 1,
                        nonZeroFrames = a.nonZeroFrames + if (sum > 0.5) 1 else 0,
                    )
                }
            }, Visualizer.getMaxCaptureRate(), false, true)
            v.enabled = true
            viz = v
            ProbeState.log("Visualizer(0) çalışıyor: captureSize=${v.captureSize}")
        } catch (e: Throwable) {
            v.release()
            finish(L("Couldn’t set up Visualizer: ", "Visualizer ayarlanamadı: ") + "${e.javaClass.simpleName} ${e.message ?: ""}")
            return
        }
        handler.postDelayed({
            val a = ProbeState.audio.value
            val verdict = when {
                a.frames == 0 -> L("No data at all", "Hiç veri gelmedi")
                a.nonZeroFrames == 0 -> L("Data arrives but is always ZERO (disabled by the manufacturer) → no real waves",
                    "Veri geliyor ama hep SIFIR (üretici kapatmış) → gerçek dalga YOK")
                else -> L("REAL AUDIO ✓", "GERÇEK SES VAR ✓") + " (${a.nonZeroFrames}/${a.frames}, " + L("peak", "tepe") + " ${"%.2f".format(a.peak)})"
            }
            stop()
            finish(verdict)
        }, seconds * 1000L)
    }

    private fun finish(status: String) {
        ProbeState.audio.value = ProbeState.audio.value.copy(running = false, status = status)
        ProbeState.log("Ses testi: $status")
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        viz?.let { it.enabled = false; it.release() }
        viz = null
        level = 0f
    }
}
