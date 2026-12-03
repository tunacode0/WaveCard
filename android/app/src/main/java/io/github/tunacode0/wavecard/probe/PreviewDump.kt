package io.github.tunacode0.wavecard.probe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import io.github.tunacode0.wavecard.core.ThemeSpec
import io.github.tunacode0.wavecard.core.WaveEngine
import io.github.tunacode0.wavecard.island.CardRenderer
import io.github.tunacode0.wavecard.island.HoleConfig
import io.github.tunacode0.wavecard.island.NowPlaying
import java.io.File
import kotlin.math.min

/**
 * Geliştirme aracı: kartı her tema için telefondaki gerçek boyutunda PNG'ye çizer (cache/preview/).
 * `adb shell am start -n …/.probe.ProbeActivity --ez render_preview true` ile tetiklenir.
 */
object PreviewDump {
    fun run(c: Context) {
        val dm = c.resources.displayMetrics
        val hole = HoleConfig.current(c)
        val np = NowPlaying(c)
        val dir = File(c.cacheDir, "preview").apply { mkdirs() }
        val ids = setOf("wave", "oneui", "neon", "sunset", "vaporwave", "noir")
        for (spec in ThemeSpec.all(c).filter { it.id in ids }) {
            val engine = WaveEngine()
            val r = CardRenderer(engine)
            r.spec = spec
            val w = min(dm.widthPixels - (16 * dm.density).toInt(), (400 * dm.density).toInt())
            val h = (w * spec.layout.baseH / spec.layout.baseW).toInt()
            val left = (8 * dm.density).toInt(); val top = (6 * dm.density).toInt()
            val f = w / spec.layout.baseW
            val pad = 6 * dm.density
            r.avoid = RectF((hole.cx - hole.r - pad - left) / f, (hole.cy - hole.r - pad - top) / f,
                (hole.cx + hole.r + pad - left) / f, (hole.cy + hole.r + pad - top) / f)
            var t = SystemClock.uptimeMillis() / 1000.0
            np.refresh(t)
            engine.snapColors(np.palette)
            engine.beginReveal(t - 5)
            repeat(90) { t += 1 / 60.0; engine.step(t, WaveEngine.demoLevels(t), 1.0, spec.flowSpeed) }
            // Ekranın üst kısmı + kart + kameranın yeri (kırmızı halka)
            val bmp = Bitmap.createBitmap(dm.widthPixels, top + h + (24 * dm.density).toInt(), Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            cv.drawColor(Color.rgb(40, 40, 48))
            cv.save(); cv.translate(left.toFloat(), top.toFloat()); cv.scale(f, f)
            val clip = Path().apply { addRoundRect(0f, 0f, spec.layout.baseW, spec.layout.baseH, spec.cornerRadius.toFloat(), spec.cornerRadius.toFloat(), Path.Direction.CW) }
            cv.clipPath(clip)
            r.draw(cv, np, t, floatArrayOf(1f, 1f, 1f), CardRenderer.Hit.None, null)
            cv.restore()
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
            cv.drawCircle(hole.cx, hole.cy, hole.r, ring)
            File(dir, "${spec.id}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        ProbeState.log("Önizlemeler: ${dir.absolutePath}")
    }
}
