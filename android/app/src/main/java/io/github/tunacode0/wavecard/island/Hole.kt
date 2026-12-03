package io.github.tunacode0.wavecard.island

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Kamera deliği: merkez + yarıçap (ekran pikseli) */
data class Hole(val cx: Float, val cy: Float, val r: Float) {
    /** Basılı tutma alanı: deliği saran kare (parmak için en az 48 dp) */
    fun touchRect(density: Float): Rect {
        val half = max(r + 12 * density, 24 * density)
        return Rect((cx - half).roundToInt(), max(0f, cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
    }
    fun contains(x: Float, y: Float, pad: Float) = (x - cx) * (x - cx) + (y - cy) * (y - cy) <= (r + pad) * (r + pad)
}

/**
 * Deliğin yeri: varsayılan otomatik (Android'in bildirdiği kamera kesimi), istenirse elle.
 * Elle ayar: yatay konum (ekran genişliğinin %'si), dikey konum ve boyut (dp).
 */
object HoleConfig {
    const val AUTO = "hole_auto"
    const val X = "hole_x"        // 0…1
    const val Y = "hole_y_dp"
    const val R = "hole_r_dp"
    val keys = setOf(AUTO, X, Y, R)

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("wavecard", Context.MODE_PRIVATE)

    /** Android'in bildirdiği kamera kesimi. Android 12+: gerçek şekil (cutoutPath), öncesi: sınır kutusu. */
    fun detect(c: Context): Hole? {
        if (Build.VERSION.SDK_INT < 30) return null
        val cut = c.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets.displayCutout ?: return null
        if (Build.VERSION.SDK_INT >= 31) {
            cut.cutoutPath?.let { p ->
                val b = RectF(); p.computeBounds(b, true)
                if (b.width() > 1 && b.height() > 1) return Hole(b.centerX(), b.centerY(), min(b.width(), b.height()) / 2)
            }
        }
        val r = cut.boundingRects.firstOrNull() ?: return null
        // Sınır kutusu kameradan büyüktür: ortasında, kısa kenarın ~%30'u kadar bir daire varsay
        return Hole(r.exactCenterX(), r.exactCenterY(), min(r.width(), r.height()) * 0.3f)
    }

    fun current(c: Context): Hole {
        val dm = c.resources.displayMetrics
        val auto = detect(c) ?: Hole(dm.widthPixels / 2f, 18 * dm.density, 12 * dm.density)
        val p = prefs(c)
        if (p.getBoolean(AUTO, true)) return auto
        return Hole(
            p.getFloat(X, auto.cx / dm.widthPixels) * dm.widthPixels,
            p.getFloat(Y, auto.cy / dm.density) * dm.density,
            p.getFloat(R, auto.r / dm.density) * dm.density,
        )
    }

    /** Elle ayara geçerken başlangıç değerleri otomatik konumdan gelsin */
    fun startManual(c: Context) {
        val dm = c.resources.displayMetrics
        val h = current(c)
        prefs(c).edit().putBoolean(AUTO, false)
            .putFloat(X, h.cx / dm.widthPixels).putFloat(Y, h.cy / dm.density).putFloat(R, h.r / dm.density).apply()
    }
}
