package io.github.tunacode0.wavecard.island

import android.content.Context
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.media.ImageReader
import android.os.Build
import android.os.SystemClock
import io.github.tunacode0.wavecard.core.ThemeSpec
import io.github.tunacode0.wavecard.core.WaveEngine

/**
 * Isınma: servis başladıktan kısa süre sonra kart görünmez küçük bir yüzeye birkaç kez çizilir.
 * İlk gerçek çizimde ekran kartı gölgelendiricileri derler ve kod ilk kez çalışır (zayıf telefonda ~0,6 sn duraklama);
 * bu iş önceden, kimse bakmazken yapılmış olur. Maliyet: bir kez, küçük bir yüzey.
 */
object Warmup {
    @Volatile private var done = false

    fun run(context: Context) {
        if (done || Build.VERSION.SDK_INT < 29) return
        done = true
        val w = 270; val h = 160
        val reader = runCatching { ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2) }.getOrNull() ?: return
        val hw = HardwareRenderer()
        try {
            hw.setSurface(reader.surface)
            val node = RenderNode("wavecard-warmup").apply { setPosition(0, 0, w, h) }
            hw.setContentRoot(node)
            val engine = WaveEngine()
            val renderer = CardRenderer(engine)
            val np = NowPlaying(context)
            val now = SystemClock.uptimeMillis() / 1000.0
            np.refresh(now)
            engine.snapColors(np.palette)
            engine.beginReveal(now - 5)
            val selected = context.getSharedPreferences("wavecard", Context.MODE_PRIVATE).getString("theme", ThemeSpec.waveCard.id)
            val specs = (listOf(ThemeSpec.waveCard, ThemeSpec.oneUI) +
                ThemeSpec.all(context).filter { it.id == selected }).distinctBy { it.id }
            for (spec in specs) {
                renderer.spec = spec
                // Tam açık + yarı açık (giriş katmanları) + düşük kalite: hepsinin gölgelendiricileri derlensin
                for ((appear, low) in listOf(1f to false, 0.5f to false, 1f to true)) {
                    renderer.lowQuality = low
                    engine.step(now + 0.016, WaveEngine.demoLevels(now), 1.0, 1.0)
                    val c = node.beginRecording(w, h)
                    c.scale(w / spec.layout.baseW, h / spec.layout.baseH)
                    renderer.draw(c, np, now, floatArrayOf(appear, appear, appear), CardRenderer.Hit.None, null)
                    c.scale(spec.layout.baseW / w, spec.layout.baseH / h)
                    renderer.drawThemeBackground(c, np, now, 120f, 40f)
                    renderer.drawThemeWaves(c, 20f, 100f, 40f, 10f)
                    node.endRecording()
                    hw.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                    reader.acquireLatestImage()?.close()
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { hw.destroy() }
            runCatching { reader.close() }
        }
    }
}
