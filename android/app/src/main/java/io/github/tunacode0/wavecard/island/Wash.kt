package io.github.tunacode0.wavecard.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

/**
 * Kart arkasındaki ekran katmanı — iki iş yapar:
 *  • Haptan açılan kartta arka plan kararır ve (Android 12+, destekleyen telefonda) bulanıklaşır — Apple'ın
 *    Haptic Touch / bağlam menüsü gibi: ön plana dikkat çekilir. Kart kapanırken geri açılır.
 *  • Açılıştaki beyaz ışık: kartın çıktığı noktadan (kamera deliği ya da kilit ekranı hapının ortası) ekrana yayılan
 * yumuşak bir ışık DALGASI. Tepe çizgisi keskin değil, iki yana doğru dağılır; dalga büyüdükçe söner ve kaybolur,
 * arkasından çok hafif bir yankı gelir. Kart ve hap bu ışığın ÜSTÜNDE net kalır: pencere servis başlarken adanın
 * pencerelerinden ÖNCE eklenir. Dokunmaları geçirir; ışık yokken pencere gizlidir (yüzeyi birleştirilmez).
 */
@SuppressLint("ViewConstructor")
class WashView(context: Context) : View(context) {
    private val wave = Wave()
    private var cx = 0f
    private var cy = 0f
    private var el = -1f
    private var fade = 0f
    private val screen = screenSize(context)
    private val d = resources.displayMetrics.density
    private var waveOn = false
    private var scrim = 0f
    private var wmRef: WindowManager? = null
    private var lp: WindowManager.LayoutParams? = null
    private var blurPx = 0

    init { visibility = INVISIBLE }

    /** Pencere eklendikten sonra: arka plan bulanıklığı için pencere parametrelerini güncelleyebilsin */
    fun attach(wm: WindowManager, params: WindowManager.LayoutParams) { wmRef = wm; lp = params }

    private fun updateVisibility() {
        val vis = if (waveOn || scrim > 0f) VISIBLE else INVISIBLE
        if (visibility != vis) visibility = vis
    }

    /** [el] açılışın başından beri geçen süre (sn), [fade] 0…1 (kapanış açılışı yarıda keserse hızla söner) */
    fun setWave(x: Float, y: Float, el: Float, fade: Float) {
        val on = Wave.visible(el, fade)
        if (!on) {
            if (waveOn) { waveOn = false; this.el = -1f; updateVisibility(); invalidate() }
            return
        }
        cx = x; cy = y; this.el = el; this.fade = fade
        waveOn = true; updateVisibility()
        invalidate()
    }

    /** Arka planın kararması/bulanıklaşması 0 (yok) … 1 (kart açık) */
    fun setScrim(k: Float) {
        val v = k.coerceIn(0f, 1f)
        if (v == scrim || (v > 0f && scrim > 0f && abs(v - scrim) < 0.004f)) return
        scrim = v
        updateVisibility(); invalidate()
        updateBlur(v)
    }

    /** Pencerenin arkasını bulanıklaştır (Android 12+; telefon/pil tasarrufu izin veriyorsa, yavaş telefonda yok) */
    private fun updateBlur(v: Float) {
        if (Build.VERSION.SDK_INT < 31) return
        val w = wmRef ?: return
        val p = lp ?: return
        val allowed = v > 0f && !io.github.tunacode0.wavecard.probe.FramePacer.deviceSlow &&
            runCatching { w.isCrossWindowBlurEnabled }.getOrDefault(false)
        val target = if (allowed) (BLUR_DP * d * v).toInt() else 0
        if (target == blurPx || (target > 0 && blurPx > 0 && abs(target - blurPx) < 2)) return
        blurPx = target
        if (target > 0) { p.flags = p.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND; p.blurBehindRadius = target }
        else { p.flags = p.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv(); p.blurBehindRadius = 0 }
        runCatching { w.updateViewLayout(this, p) }
    }

    override fun onDraw(c: Canvas) {
        if (scrim > 0f) {
            // Bulanıklık varken hafif, yoksa biraz daha koyu (odak yine öne geçsin)
            val a = if (blurPx > 0) SCRIM_WITH_BLUR else SCRIM_ONLY
            c.drawColor(Color.argb((a * scrim * 255).toInt(), 0, 0, 0))
        }
        if (el >= 0f) wave.draw(c, cx, cy, el, fade, screen.first.toFloat(), screen.second.toFloat())
    }

    /** Işık dalgasının çizimi — pencerede ve geliştirme dökümünde aynı */
    class Wave {
        companion object {
            /** Dalganın ömrü (sn): bu sürede ekranın en uzak köşesine varır ve tamamen söner */
            const val LIFE = 0.80f
            /** Tepe çizgisinin en parlak hâli (beyazın saydamlığı) — dar ve yumuşak bir bant olduğu için göz yormaz */
            const val PEAK = 0.30f
            /** Kart büyümeye başladığı an (açılış zaman çizelgesiyle aynı) */
            const val START = 0.02f
            const val ECHO_DELAY = 0.13f
            const val ECHO_GAIN = 0.40f

            fun visible(el: Float, fade: Float) = fade > 0.004f && el > START && el < START + ECHO_DELAY + LIFE

            private fun easeOut(x: Float) = 1 - (1 - x).pow(3)
            private fun smooth(x: Float): Float { val k = x.coerceIn(0f, 1f); return k * k * (3 - 2 * k) }
        }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val m = Matrix()
        /**
         * Yarıçapı 1 olan halka profili, her karede yalnızca ölçeklenir (nesne üretilmez). Bant kalınlığı yarıçapla
         * orantılı: dalga yayıldıkça genişler, ışığı dağılır. İçeride çok hafif bir artık ışık kalır.
         */
        private val ring = RadialGradient(0f, 0f, 1f,
            intArrayOf(w(0.07f), w(0.05f), w(0f), w(0.22f), w(0.62f), w(1f), w(0.55f), w(0.16f), w(0f)),
            floatArrayOf(0f, 0.40f, 0.58f, 0.70f, 0.78f, 0.84f, 0.90f, 0.95f, 1f),
            Shader.TileMode.CLAMP)

        private fun w(a: Float) = Color.argb((a * 255).toInt(), 255, 255, 255)

        fun draw(c: Canvas, cx: Float, cy: Float, el: Float, fade: Float, screenW: Float, screenH: Float) {
            // En uzak köşeye kadar
            val far = max(max(hypot(cx, cy), hypot(screenW - cx, cy)), max(hypot(cx, screenH - cy), hypot(screenW - cx, screenH - cy)))
            val rMax = far * 1.08f
            ring(c, cx, cy, el - START, rMax, fade, 1f)
            ring(c, cx, cy, el - START - ECHO_DELAY, rMax * 0.92f, fade, ECHO_GAIN)
        }

        private fun ring(c: Canvas, cx: Float, cy: Float, t: Float, rMax: Float, fade: Float, gain: Float) {
            if (t <= 0f || t >= LIFE) return
            val p = t / LIFE
            val r = rMax * easeOut(p)
            if (r < 1f) return
            // Hızla belirir (~50 ms), yayıldıkça yumuşakça söner
            val a = PEAK * gain * fade * smooth(t / 0.05f) * (1 - p).pow(1.7f)
            if (a < 0.003f) return
            m.setScale(r, r); m.postTranslate(cx, cy)
            ring.setLocalMatrix(m)
            paint.shader = ring
            paint.alpha = (a * 255).toInt().coerceIn(0, 255)
            c.drawCircle(cx, cy, r, paint)
        }
    }

    companion object {
        /** Arka plan bulanıklığı (dp) ve kararma (siyah saydamlık) */
        private const val BLUR_DP = 22f
        private const val SCRIM_WITH_BLUR = 0.20f
        private const val SCRIM_ONLY = 0.34f

        private fun screenSize(context: Context): Pair<Int, Int> {
            val wm = context.getSystemService(WindowManager::class.java)
            return if (Build.VERSION.SDK_INT >= 30) {
                val b = wm.maximumWindowMetrics.bounds; b.width() to b.height()
            } else {
                val m = android.util.DisplayMetrics()
                @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
                m.widthPixels to m.heightPixels
            }
        }

        /** Ekranın tamamı (döndürmeye karşı uzun kenarın karesi), durum ve gezinme çubukları dahil */
        fun params(context: Context): WindowManager.LayoutParams {
            val (w, h) = screenSize(context)
            val side = max(w, h)
            return WindowManager.LayoutParams(
                side, side,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0; y = 0
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
}
