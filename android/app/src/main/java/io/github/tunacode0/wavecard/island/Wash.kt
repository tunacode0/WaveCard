package io.github.tunacode0.wavecard.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.max

/**
 * Apple Camera Control açılışındaki beyazlık, kare kare ölçülerek: şeklin çevresinde parlak bir hale YOK, şekil
 * keskin kenarlı kalır. Beyazlık, arkadaki ekranın TAMAMINA yayılan eşit, yumuşak bir perdedir (Apple'ın
 * videosunda duvar kâğıdı parlaklığı 135 → 158: yaklaşık %20 beyaz), şekil büyümeye başlar başlamaz gelir.
 *
 * Kart ve kilit ekranı hapı bu perdenin ÜSTÜNDE kalır: pencere servis başlarken adanın pencerelerinden ÖNCE
 * eklenir. Dokunmaları geçirir; perde yokken pencere gizlidir (yüzeyi birleştirilmez, pil harcamaz).
 */
@SuppressLint("ViewConstructor")
class WashView(context: Context) : View(context) {
    private var level = 0f

    init { visibility = INVISIBLE }

    /** 0 = yok … 1 = tam beyaz (Apple'a göre tepe ~0.2) */
    fun setLevel(l: Float) {
        val v = l.coerceIn(0f, 1f)
        if (v == level || (v > 0f && level > 0f && abs(v - level) < 0.003f)) return
        level = v
        val vis = if (v > 0f) VISIBLE else INVISIBLE
        if (visibility != vis) visibility = vis
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (level > 0f) c.drawColor(Color.argb((level * 255).toInt(), 255, 255, 255))
    }

    companion object {
        /** Ekranın tamamı (döndürmeye karşı uzun kenarın karesi), durum ve gezinme çubukları dahil */
        fun params(context: Context): WindowManager.LayoutParams {
            val wm = context.getSystemService(WindowManager::class.java)
            val side = if (Build.VERSION.SDK_INT >= 30) {
                val b = wm.maximumWindowMetrics.bounds; max(b.width(), b.height())
            } else {
                val m = android.util.DisplayMetrics()
                @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
                max(m.widthPixels, m.heightPixels)
            }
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
