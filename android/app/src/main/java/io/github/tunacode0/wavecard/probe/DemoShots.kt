package io.github.tunacode0.wavecard.probe

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader

/**
 * README ekran görüntüleri için geliştirme modu: ada uydurma bir şarkıyla ve üretilmiş soyut bir kapakla açılır
 * (gerçek kapak/şarkı adı kullanılmaz). Yalnızca adb ile tetiklenir:
 * `am start -n …/.probe.ProbeActivity --es demo_theme oneui --ei demo_track 0` · kapatmak: `--ez demo_off true`
 */
data class DemoTrack(val title: String, val artist: String, val art: Bitmap, val durationMs: Long, val startedAt: Long, val startPos: Long)

object DemoShots {
    private val tracks = listOf(
        Triple("Midnight Drive", "Neon Fields", intArrayOf(0xFFFF4F9A.toInt(), 0xFF7B4DFF.toInt(), 0xFF1E1B4B.toInt(), 0xFFFFB86B.toInt())),
        Triple("Glass Ocean", "Lumen", intArrayOf(0xFF22D3C5.toInt(), 0xFF2563EB.toInt(), 0xFF0B1E3B.toInt(), 0xFFA7F3D0.toInt())),
        Triple("Velvet Static", "Aurora Club", intArrayOf(0xFFFF7A3D.toInt(), 0xFFE11D48.toInt(), 0xFF2A0A12.toInt(), 0xFFFDE68A.toInt())),
    )

    fun track(i: Int): DemoTrack {
        val (t, a, c) = tracks[i.mod(tracks.size)]
        return DemoTrack(t, a, art(c, i), 225_000, android.os.SystemClock.elapsedRealtime(), 84_000)
    }

    /** Soyut kapak: diagonal gradyan + yumuşak renk lekeleri + ince ışık şeridi */
    private fun art(c: IntArray, seed: Int): Bitmap {
        val n = 512
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, n.toFloat(), n.toFloat(), c[2], c[1], Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, n.toFloat(), n.toFloat(), p)
        val r = java.util.Random(seed * 31L + 7)
        for (k in 0 until 4) {
            val x = r.nextFloat() * n; val y = r.nextFloat() * n; val rad = n * (0.35f + r.nextFloat() * 0.4f)
            val col = c[k % c.size]
            p.shader = RadialGradient(x, y, rad, Color.argb(210, Color.red(col), Color.green(col), Color.blue(col)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            cv.drawCircle(x, y, rad, p)
        }
        p.shader = LinearGradient(0f, n * 0.62f, n.toFloat(), n * 0.38f,
            intArrayOf(Color.TRANSPARENT, Color.argb(90, 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, n.toFloat(), n.toFloat(), p)
        return b
    }
}
