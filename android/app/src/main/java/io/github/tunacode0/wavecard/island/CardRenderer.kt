package io.github.tunacode0.wavecard.island

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import io.github.tunacode0.wavecard.core.BackgroundStyle
import io.github.tunacode0.wavecard.core.ButtonShape
import io.github.tunacode0.wavecard.core.FontStyle
import io.github.tunacode0.wavecard.core.L
import io.github.tunacode0.wavecard.core.Rgb
import io.github.tunacode0.wavecard.core.ThemeLayout
import io.github.tunacode0.wavecard.core.ThemeSpec
import io.github.tunacode0.wavecard.core.ThumbScale
import io.github.tunacode0.wavecard.core.Perf
import io.github.tunacode0.wavecard.core.WaveDrawStyle
import io.github.tunacode0.wavecard.core.WaveEngine
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * Kartı Mac'teki taban ölçülerde çizer (WaveCard 540×310 pt, One UI 603×250 pt); çağıran ölçekler.
 * Ölçüler, renkler ve sıralama CardView / OneUICardView / ThemeRendering ile birebir aynıdır.
 */
class CardRenderer(private val engine: WaveEngine) {
    enum class Hit { None, Prev, Play, Next, Shuffle, Add, Scrub, Output }

    var spec: ThemeSpec = ThemeSpec.waveCard
    /** Kamera deliğinin kart üzerindeki yeri (taban koordinatı, pay dahil): üst satır buna değmez */
    var avoid: RectF? = null
    val baseW get() = spec.layout.baseW
    val baseH get() = spec.layout.baseH

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val path2 = Path()
    private val rect = RectF()
    private val ghostPaint = Paint().apply {
        alpha = (0.3 * 255).toInt()
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.3f) })
    }
    private val mesh = Bitmap.createBitmap(MESH_W, MESH_H, Bitmap.Config.ARGB_8888)
    private val meshPx = IntArray(MESH_W * MESH_H)
    private var meshTime = -1.0
    private val grainShader: BitmapShader by lazy {
        val n = 96
        val r = Random(7)
        val px = IntArray(n * n) { val v = r.nextInt(256); Color.argb(255, v, v, v) }
        BitmapShader(Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    // Etkileşim (taban koordinatlarında)
    private val hits = LinkedHashMap<Hit, RectF>()
    private var scrubLeft = 0f
    private var scrubRight = 1f

    fun hitTest(x: Float, y: Float): Hit {
        for ((h, r) in hits) if (r.contains(x, y)) return h
        return Hit.None
    }

    fun scrubFraction(x: Float): Float = ((x - scrubLeft) / (scrubRight - scrubLeft)).coerceIn(0f, 1f)

    /**
     * Kahraman geçişi (kilit hapının kapağı karta uçar): kapağın taban koordinatlarındaki yeri ve köşe yarıçapı.
     * Yalnızca WaveCard düzeninde ayrı bir kapak var; One UI düzeninde kapak kartın arka planıdır → null.
     */
    fun heroArtRect(): RectF? = if (spec.layout == ThemeLayout.wave) RectF(24f, 56f, 24f + 68f, 56f + 68f) else null
    val heroArtRadius = 14f
    /** Kapağın bas ritmiyle nabzı (kahraman kapak yerine oturduğu an aynı ölçekte olsun) */
    fun artPulse(): Float = 1 + 0.03f * engine.waves[0].level.toFloat()
    /** Kahraman kapak uçarken kartın kendi kapağı çizilmez (iki kapak görünmesin) */
    var hideArt = false
    /** Kapak gizliyken arkasındaki renk parlaması (kahraman yaklaşırken belirir; yerine oturduğunda dikiş olmasın) */
    var heroGlow = 1f

    /**
     * @param appear öğe gruplarının giriş ilerlemesi (0…1, yaylı): [başlık, şarkı, kontroller]
     */
    fun draw(
        c: Canvas, np: NowPlaying, now: Double, appear: FloatArray,
        pressed: Hit, scrub: Float?,
    ) {
        hits.clear()
        val s = spec
        val radius = s.cornerRadius.toFloat()
        c.save()
        path.reset(); path.addRoundRect(0f, 0f, baseW, baseH, radius, radius, Path.Direction.CW)
        c.clipPath(path)
        drawBackground(c, np, now)
        when (s.layout) {
            ThemeLayout.wave -> drawWaveLayout(c, np, now, appear, pressed, scrub)
            ThemeLayout.oneUI -> drawOneUI(c, np, now, appear, pressed, scrub)
        }
        c.restore()
        // Üstten vuran kenar ışığı
        if (s.borderOpacity > 0.001) {
            val o = s.borderOpacity
            stroke.shader = LinearGradient(0f, 0f, 0f, baseH,
                intArrayOf(Rgb.WHITE.argb(min(1.0, o * 2.6)), Rgb.WHITE.argb(o * 0.6), Rgb.WHITE.argb(o * 0.3)), null, Shader.TileMode.CLAMP)
            stroke.strokeWidth = 1f
            rect.set(0.5f, 0.5f, baseW - 0.5f, baseH - 0.5f)
            c.drawRoundRect(rect, radius, radius, stroke)
            stroke.shader = null
        }
    }

    // MARK: Arka plan (ThemeBackground)

    private fun drawBackground(c: Canvas, np: NowPlaying, now: Double, W: Float = baseW, H: Float = baseH) {
        if (Perf.off(Perf.BACKGROUND)) { c.drawColor(Color.rgb(20, 20, 26)); return }
        val s = spec
        val pal = np.palette
        when (s.background) {
            BackgroundStyle.mesh -> drawMesh(c, pal, now, W, H)
            BackgroundStyle.artSharp, BackgroundStyle.artBlurred -> {
                c.drawColor(Color.BLACK)
                val art = if (s.background == BackgroundStyle.artBlurred) np.blurredArt else np.artwork
                if (art != null) drawCover(c, art, 0f, 0f, W, H)
                else {
                    fill.shader = LinearGradient(0f, 0f, W, H,
                        intArrayOf(pal[0].argb(0.35), Color.BLACK, pal[2].argb(0.3)), null, Shader.TileMode.CLAMP)
                    c.drawRect(0f, 0f, W, H, fill); fill.shader = null
                }
            }
            BackgroundStyle.glass -> {
                c.drawColor(Color.argb(235, 28, 28, 32))
                c.drawColor(pal[0].argb(0.16))
            }
            BackgroundStyle.solid -> c.drawColor(s.backgroundColor1.argb())
            BackgroundStyle.gradient -> {
                fill.shader = LinearGradient(0f, 0f, W, H, s.backgroundColor1.argb(), s.backgroundColor2.argb(), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, W, H, fill); fill.shader = null
            }
        }
        c.drawColor(Color.argb((s.backgroundDim * 255).toInt().coerceIn(0, 255), 0, 0, 0))
        if (s.background.usesArtwork) {
            fill.shader = LinearGradient(0f, H / 2, 0f, H, Color.TRANSPARENT, Color.argb(89, 0, 0, 0), Shader.TileMode.CLAMP)
            c.drawRect(0f, H / 2, W, H, fill); fill.shader = null
        }
        if (s.grain > 0.01) {
            fill.shader = grainShader
            fill.alpha = (0.1 * s.grain * 255).toInt()
            fill.blendMode = BlendMode.OVERLAY
            c.drawRect(0f, 0f, W, H, fill)
            fill.shader = null; fill.alpha = 255; fill.blendMode = null
        }
    }

    /** Mac'teki AlbumMesh: 3×3 noktalı, yavaşça gezinen renk ağı (düşük çözünürlükte hesaplanır, filtreli büyütülür) */
    private fun drawMesh(c: Canvas, palette: List<Rgb>, now: Double, W: Float, H: Float) {
        if (now - meshTime > 1.0 / 15) {
            meshTime = now
            val p = if (palette.size >= 4) palette else io.github.tunacode0.wavecard.core.Palette.fallback
            val dark = Rgb(0.03, 0.03, 0.05)
            fun col(rgb: Rgb, k: Double) = dark + (rgb - dark) * k
            val colors = listOf(
                col(p[0], 0.85), col(p[1], 0.65), col(p[2], 0.75),
                col(p[3], 0.55), col(p[0], 0.45), col(p[1], 0.6),
                col(p[2], 0.5), col(p[3], 0.7), col(p[0], 0.4),
            )
            val t = now
            fun w(base: Double, amp: Double, f: Double, ph: Double) = base + amp * sin(t * f + ph)
            val pts = listOf(
                0.0 to 0.0, w(0.5, 0.18, 0.31, 0.0) to 0.0, 1.0 to 0.0,
                0.0 to w(0.5, 0.2, 0.27, 1.0), w(0.5, 0.16, 0.23, 2.0) to w(0.5, 0.16, 0.19, 3.0), 1.0 to w(0.5, 0.2, 0.29, 4.0),
                0.0 to 1.0, w(0.5, 0.18, 0.21, 5.0) to 1.0, 1.0 to 1.0,
            )
            for (y in 0 until MESH_H) for (x in 0 until MESH_W) {
                val u = x / (MESH_W - 1.0); val v = y / (MESH_H - 1.0)
                var r = 0.0; var g = 0.0; var b = 0.0; var ws = 0.0
                for (i in 0 until 9) {
                    val dx = u - pts[i].first; val dy = v - pts[i].second
                    val wt = 1.0 / (dx * dx + dy * dy + 0.02).pow(1.6)
                    r += colors[i].r * wt; g += colors[i].g * wt; b += colors[i].b * wt; ws += wt
                }
                meshPx[y * MESH_W + x] = Rgb(r / ws, g / ws, b / ws).argb()
            }
            mesh.setPixels(meshPx, 0, MESH_W, 0, 0, MESH_W, MESH_H)
        }
        rect.set(0f, 0f, W, H)
        c.drawBitmap(mesh, null, rect, bmpPaint)
    }

    private fun drawCover(c: Canvas, b: Bitmap, l: Float, t: Float, w: Float, h: Float) {
        val s = max(w / b.width, h / b.height)
        val sw = w / s; val sh = h / s
        val src = Rect(((b.width - sw) / 2).toInt(), ((b.height - sh) / 2).toInt(), ((b.width + sw) / 2).toInt(), ((b.height + sh) / 2).toInt())
        rect.set(l, t, l + w, t + h)
        c.drawBitmap(b, src, rect, bmpPaint)
    }

    // MARK: WaveCard düzeni (CardView)

    private fun drawWaveLayout(c: Canvas, np: NowPlaying, now: Double, a: FloatArray, pressed: Hit, scrub: Float?) {
        val s = spec
        val pad = 24f
        // Başlık satırı: logo + kaynak · (çıkış) + çıkış simgesi
        group(c, a[0]) {
            val (start, end, btnX) = headerSlots(20f, 42f, pad, 503f, 13f)
            var x = start
            if (s.showAppLogo) {
                val g = np.appGlyph
                if (g != null) { bmpPaint.alpha = 204; rect.set(x, 24f, x + 14f, 38f); c.drawBitmap(g, null, rect, bmpPaint); bmpPaint.alpha = 255 }
                else drawWaveformGlyph(c, x + 7f, 31f, 14f, Color.argb(204, 255, 255, 255))
                x += 14f + 7f
            }
            textStyle(12.5f, Typeface.BOLD, Color.argb(178, 255, 255, 255))
            val outW = if (s.showOutput) min(160f, measureCached(np.outputLabel, 12f) + 12f) else 0f
            c.drawText(ellipsize(np.sourceName, max(20f, end - outW - x)), x, centerBaseline(31f), text)
            drawOutputGlyph(c, btnX, 31f, 17f, Color.argb(204, 255, 255, 255))
            hits[Hit.Output] = RectF(btnX - 13f, 20f, btnX + 13f, 42f)
            if (s.showOutput) {
                textStyle(12f, Typeface.NORMAL, Color.argb(140, 255, 255, 255)); text.textAlign = Paint.Align.RIGHT
                c.drawText(ellipsize(np.outputLabel, 160f), btnX - 20f, centerBaseline(31f), text); text.textAlign = Paint.Align.LEFT
            }
        }
        // Kapak + başlık + sanatçı
        group(c, a[1]) {
            drawArtwork(c, np, pad, 56f, 68f)
            val tx = pad + 68f + 14f
            val tw = baseW - 2 * pad - 68f - 14f
            textStyle(20f, Typeface.BOLD, Color.WHITE)
            drawMarquee(c, np.title, null, tx, 67f, tw, 26f, now - np.trackChangedAt, leading = true)
            if (s.showArtist) {
                textStyle(14f, Typeface.NORMAL, Color.argb(158, 255, 255, 255))
                c.drawText(ellipsize(np.artist, tw), tx, centerBaseline(104.5f), text)
            }
        }
        // Dalgalar + çizgi + tutamak (Mac'te kademesiz: hemen görünür)
        val left = pad.toDouble(); val right = (baseW - pad).toDouble()
        drawProgressWave(c, np, now, left, right, baseline = 209.0, scrub = scrub)
        hits[Hit.Scrub] = RectF(pad - 8f, 189f, baseW - pad + 8f, 229f)
        scrubLeft = pad; scrubRight = baseW - pad
        // Süreler
        drawTimes(c, np, scrub, pad, baseW - pad, 233f, 11.5f, Color.argb(140, 255, 255, 255), remaining = true)
        // Kontroller: tek birincil eylem (oynat), gerisi ikincil
        group(c, a[2]) {
            val items = buildList {
                if (s.showShuffle) add(Hit.Shuffle to 32f)
                add(Hit.Prev to 38f); add(Hit.Play to 48f); add(Hit.Next to 38f)
                if (s.showAdd) add(Hit.Add to 32f)
            }
            val total = items.sumOf { it.second.toDouble() }.toFloat() + 30f * (items.size - 1)
            var x = baseW / 2 - total / 2
            val cy = 270f
            val dim = if (np.hasSession) 255 else 89
            for ((h, size) in items) {
                val cx = x + size / 2
                hits[h] = RectF(cx - size / 2 - 6, cy - 26, cx + size / 2 + 6, cy + 26)
                val scale = if (pressed == h) 0.88f else 1f
                c.save(); c.scale(scale, scale, cx, cy)
                when (h) {
                    Hit.Play -> {
                        fill.color = Color.argb(22, 0, 0, 0); c.drawCircle(cx, cy + 3f, 27f, fill)
                        fill.color = Color.argb(30, 0, 0, 0); c.drawCircle(cx, cy + 2.5f, 25.5f, fill)
                        fill.color = Color.WHITE
                        c.drawCircle(cx, cy, 24f, fill)
                        val col = Color.argb(217, 0, 0, 0)
                        if (np.isPlaying) drawPause(c, cx, cy, 18f, col) else drawPlay(c, cx + 1.5f, cy, 18f, col)
                    }
                    Hit.Prev, Hit.Next -> {
                        if (s.buttonShape == ButtonShape.circle) { fill.color = Color.argb(if (pressed == h) 56 else 26, 255, 255, 255); c.drawCircle(cx, cy, size / 2, fill) }
                        drawSkip(c, cx, cy, size * 0.42f, Color.argb(235 * dim / 255, 255, 255, 255), forward = h == Hit.Next, bar = false)
                    }
                    Hit.Shuffle -> drawShuffle(c, cx, cy, 14f, Color.argb(191, 255, 255, 255))
                    Hit.Add -> drawPlusCircle(c, cx, cy, 17f, Color.argb(217, 255, 255, 255))
                    else -> {}
                }
                c.restore()
                x += size + 30f
            }
        }
    }

    // MARK: One UI düzeni (OneUICardView) — ölçüler referans ekran görüntüsünden (k = H / 755)

    private fun drawOneUI(c: Canvas, np: NowPlaying, now: Double, a: FloatArray, pressed: Hit, scrub: Float?) {
        val s = spec
        val k = baseH / 755f
        val inset = 138f * k
        val contentW = baseW - 2 * inset
        group(c, a[0]) {
            val cy = 113f * k
            val half = 76f * k / 2
            val (start, end, btnX) = headerSlots(cy - 14f, cy + 14f, inset, baseW - 182f * k, half)
            textStyle(60f * k, Typeface.BOLD, Color.argb(242, 255, 255, 255))
            c.drawText(ellipsize(if (s.showOutput) np.outputLabel else np.sourceName, max(20f, min(contentW - 60f, end - start))), start, centerBaseline(cy), text)
            drawOutputGlyph(c, btnX, cy, 76f * k, Color.WHITE)
            hits[Hit.Output] = RectF(btnX - 22f, cy - 18f, btnX + 22f, cy + 18f)
        }
        group(c, a[1]) {
            val sub = if (s.showArtist && np.artist.isNotEmpty() && np.artist != np.sourceName) np.artist else null
            textStyle(72f * k, Typeface.BOLD, Color.WHITE)
            val icon = if (s.showAppLogo) np.appGlyph else null
            drawMarquee(c, np.title, sub, inset, 240f * k - 72f * k * 0.75f, contentW, 72f * k * 1.5f, now - np.trackChangedAt,
                leading = false, icon = icon, iconSize = 80f * k, gap = 40f * k, loopGap = 120f * k)
        }
        val left = inset.toDouble(); val right = (baseW - inset).toDouble()
        drawOneUIProgress(c, np, now, left, right, (375f * k).toDouble(), k, scrub)
        hits[Hit.Scrub] = RectF(inset - 8f, 375f * k - 22f, baseW - inset + 8f, 375f * k + 22f)
        scrubLeft = inset; scrubRight = baseW - inset
        drawTimes(c, np, scrub, inset, baseW - inset, 458f * k, 50f * k, Color.argb(158, 255, 255, 255), remaining = false)

        group(c, a[2]) {
            val y = 600f * k; val cx = baseW / 2
            val circle = 212f * k
            fun press(h: Hit, x: Float, r: Float) { hits[h] = RectF(x - r, y - r, x + r, y + r) }
            val dimAlpha = if (np.hasSession) 255 else 102
            if (s.showShuffle) {
                val x = cx - 566f * k
                press(Hit.Shuffle, x, 84f * k * 0.65f + 6)
                scaled(c, pressed == Hit.Shuffle, x, y) { drawShuffle(c, x, y, 84f * k * 0.9f, Color.argb(dimAlpha, 255, 255, 255)) }
            }
            for ((h, dx) in listOf(Hit.Prev to -306f, Hit.Play to 0f, Hit.Next to 306f)) {
                val x = cx + dx * k
                press(h, x, circle / 2)
                scaled(c, pressed == h, x, y, 0.9f) {
                    if (s.buttonShape == ButtonShape.circle) {
                        fill.color = Color.argb(if (pressed == h) 56 else 26, 255, 255, 255); c.drawCircle(x, y, circle / 2, fill)
                    }
                    val g = 66f * k * 0.9f
                    val col = Color.argb(dimAlpha, 255, 255, 255)
                    when (h) {
                        Hit.Play -> if (np.isPlaying) drawPause(c, x, y, g, col) else drawPlay(c, x + g * 0.08f, y, g, col)
                        else -> drawSkip(c, x, y, g, col, forward = h == Hit.Next, bar = true)
                    }
                }
            }
            if (s.showAdd) {
                val x = cx + 566f * k
                press(Hit.Add, x, 92f * k * 0.65f + 6)
                scaled(c, pressed == Hit.Add, x, y) { drawPlusCircle(c, x, y, 92f * k * 0.98f, Color.argb(dimAlpha, 255, 255, 255)) }
            }
        }
    }

    // MARK: Dalgalı ilerleme (ProgressWaveCanvas)

    private fun drawProgressWave(c: Canvas, np: NowPlaying, now: Double, left: Double, right: Double, baseline: Double, scrub: Float?) {
        val s = spec
        val width = right - left
        val dur = np.durationMs
        val hasTrack = dur > 0
        val frac = scrub?.toDouble() ?: if (hasTrack) np.positionMs().toDouble() / dur else 1.0
        val reveal = engine.reveal(now)
        val thumbX = left + width * frac.coerceIn(0.0, 1.0) * reveal
        if (hasTrack) {
            stroke.color = Rgb.WHITE.argb(0.22 * reveal); stroke.strokeWidth = 4f
            c.drawLine((thumbX + 14).toFloat(), baseline.toFloat(), right.toFloat(), baseline.toFloat(), stroke)
        }
        val amp = (76.0 - 4) * reveal * s.waveHeight
        drawWaves(c, left, if (hasTrack) thumbX else right, baseline, amp, amp * 0.8, width, if (hasTrack) right else null)
        val accent = s.thumbColor(engine.colors)
        stroke.shader = lineShader(accent.argb(0.55), Color.WHITE, left.toFloat(), max(left + 1, thumbX).toFloat())
        stroke.strokeWidth = 4.5f
        c.drawLine(left.toFloat(), baseline.toFloat(), thumbX.toFloat(), baseline.toFloat(), stroke)
        stroke.shader = null
        if (!hasTrack) return
        val r = 10 * s.thumbSize * ThumbScale.size * (if (scrub != null) 1.3 else 1.0)
        drawThumb(c, thumbX.toFloat(), baseline.toFloat(), r.toFloat(), (2.8 * s.thumbRing * ThumbScale.ring).toFloat(),
            accent, s.glow, 1 + 0.6 * engine.waves[0].level, 0.9, 1.6)
    }

    private fun drawOneUIProgress(c: Canvas, np: NowPlaying, now: Double, left: Double, right: Double, lineY: Double, k: Float, scrub: Float?) {
        val s = spec
        val width = right - left
        val dur = np.durationMs
        val hasTrack = dur > 0
        val frac = scrub?.toDouble() ?: if (hasTrack) np.positionMs().toDouble() / dur else 1.0
        val reveal = engine.reveal(now)
        val thumbX = left + width * frac.coerceIn(0.0, 1.0) * reveal
        val r = 41.0 * k * s.thumbSize * ThumbScale.size * (if (scrub != null) 1.15 else 1.0)
        if (hasTrack) {
            val start = thumbX + r + 28.0 * k
            if (start < right) {
                stroke.color = Rgb.WHITE.argb(0.42 * reveal); stroke.strokeWidth = 10f * k
                c.drawLine(start.toFloat(), lineY.toFloat(), right.toFloat(), lineY.toFloat(), stroke)
            }
        }
        val amp = 118.0 * k * reveal * s.waveHeight
        drawWaves(c, left, if (hasTrack) thumbX else right, lineY, amp * 0.9, amp, width, if (hasTrack) right else null)
        stroke.shader = lineShader(Rgb.WHITE.argb(0.5), Color.WHITE, left.toFloat(), max(left + 1, thumbX).toFloat())
        stroke.strokeWidth = 11f * k * 2.4f; stroke.alpha = 56
        c.drawLine(left.toFloat(), lineY.toFloat(), thumbX.toFloat(), lineY.toFloat(), stroke)
        stroke.strokeWidth = 11f * k; stroke.alpha = 255
        c.drawLine(left.toFloat(), lineY.toFloat(), thumbX.toFloat(), lineY.toFloat(), stroke)
        stroke.shader = null
        if (!hasTrack) return
        drawThumb(c, thumbX.toFloat(), lineY.toFloat(), r.toFloat(), (7.0 * k * s.thumbRing * ThumbScale.ring).toFloat(),
            s.thumbColor(engine.colors), s.glow, 1 + 0.35 * engine.waves[0].level, 0.54, 1.45)
    }

    /** WaveRenderer.drawWaves: dolu tepeler (ekran karışımı) + çizgiler (parıltılı) + çalınmamış kısımda soluk dalgalar */
    private fun drawWaves(c: Canvas, left: Double, end: Double, baseline: Double, lineAmp: Double, hillAmp: Double, refWidth: Double, ghostTo: Double?) {
        if (Perf.off(Perf.WAVES)) return
        val s = spec
        if (ghostTo != null && s.ghostWaves && ghostTo - end > 6) {
            drawCore(c, end, ghostTo, baseline, lineAmp * 0.85, hillAmp * 0.85, refWidth, allowGlow = false, ghost = true)
        }
        drawCore(c, left, end, baseline, lineAmp, hillAmp, refWidth, allowGlow = true)
    }

    private val hillFreqs = doubleArrayOf(1.25, 1.8, 2.6, 1.5)

    /** Soluk dalga rengi: doygunluk %30, saydamlık %30 (eskiden katman + renk filtresiyle yapılıyordu) */
    private fun ghostOf(c: Rgb): Rgb {
        val l = 0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b
        return Rgb(l + (c.r - l) * 0.3, l + (c.g - l) * 0.3, l + (c.b - l) * 0.3)
    }

    private fun drawCore(c: Canvas, left: Double, end: Double, baseline: Double, lineAmp: Double, hillAmp: Double, refWidth: Double, allowGlow: Boolean, ghost: Boolean = false) {
        val s = spec
        val pal = engine.colors
        val ga = if (ghost) 0.3 else 1.0
        if (s.waveStyle != WaveDrawStyle.line) {
            for (i in intArrayOf(3, 2, 0, 1)) {
                if (!s.visibleWaves[i]) continue
                engine.hillPath(path, i, engine.renderPhase(i, s.flowDirection), hillFreqs[i], left, end, baseline, hillAmp, refWidth)
                val col = s.waveColor(i, pal).let { if (ghost) ghostOf(it) else it }
                val both = s.waveStyle == WaveDrawStyle.both
                fill.shader = hillShader(i, (baseline - hillAmp).toFloat(), baseline.toFloat(),
                    col.argb((if (both) 0.7 else 1.0) * ga), col.towardWhite(0.22).argb((if (both) 0.6 else 0.95) * ga))
                fill.blendMode = BlendMode.SCREEN
                c.drawPath(path, fill)
                fill.shader = null
                stroke.blendMode = BlendMode.SCREEN
                stroke.color = col.towardWhite(0.4).argb(0.35 * ga); stroke.strokeWidth = 1f
                c.drawPath(path, stroke)
                fill.blendMode = null; stroke.blendMode = null
            }
        }
        if (s.waveStyle != WaveDrawStyle.filled) {
            for (i in 3 downTo 0) {
                if (!s.visibleWaves[i]) continue
                val w = engine.waves[i]
                val ph = engine.renderPhase(i, s.flowDirection)
                val n = if (Perf.on(Perf.SEGMENTS)) engine.linePoints(i, ph, left, end, baseline, lineAmp, refWidth) else 1
                if (!Perf.on(Perf.SEGMENTS)) engine.linePath(path2, i, ph, left, end, baseline, lineAmp, refWidth)
                if (n == 0) continue
                val pts = engine.points
                val col = s.waveColor(i, pal).let { if (ghost) ghostOf(it) else it }
                val width = (w.lineWidth * s.lineWidth).toFloat()
                if (allowGlow && s.glow > 0.01) {
                    val strength = min(1.0, (0.3 + 0.5 * w.level) * s.glow)
                    // Düşük kalitede (yavaş telefon) tek geniş parıltı çizgisi, normalde üç kat
                    if (Perf.off(Perf.GLOW)) {} else
                    for ((kk, al) in if (lowQuality) GLOW_LOW else GLOW_HIGH) {
                        stroke.color = col.argb(al * strength); stroke.strokeWidth = width * kk
                        if (Perf.on(Perf.SEGMENTS)) c.drawLines(pts, 0, n, stroke) else c.drawPath(path2, stroke)
                    }
                }
                stroke.color = col.argb(ga); stroke.strokeWidth = width
                if (Perf.on(Perf.SEGMENTS)) c.drawLines(pts, 0, n, stroke) else c.drawPath(path2, stroke)
            }
        }
    }

    private fun drawThumb(c: Canvas, x: Float, y: Float, r: Float, ring: Float, color: Rgb, glow: Double, pulse: Double, blurK: Double, spreadK: Double) {
        if (glow > 0.01 && !Perf.off(Perf.GLOW)) {
            val g = (r * (spreadK + blurK * 1.6) * pulse).toFloat()
            val a = min(1.0, 0.9 * glow)
            fill.shader = glowShader(color.argb(a), x, y, g)
            c.drawCircle(x, y, g, fill); fill.shader = null
        }
        if (ring > 0.1f) {
            fill.color = Color.WHITE; c.drawCircle(x, y, r, fill)
            fill.color = color.argb(); c.drawCircle(x, y, max(1f, r - ring), fill)
        } else { fill.color = color.argb(); c.drawCircle(x, y, r, fill) }
    }

    // MARK: Parçalar

    private fun drawArtwork(c: Canvas, np: NowPlaying, x: Float, y: Float, size: Float) {
        val glowK = if (hideArt) heroGlow.coerceIn(0f, 1f) else 1f
        if (hideArt && glowK <= 0.01f) return
        val bass = engine.waves[0].level.toFloat()
        val pulse = 1 + 0.03f * bass
        c.save(); c.scale(pulse, pulse, x + size / 2, y + size / 2)
        val art = np.artwork
        if (art != null) {
            // Ortam ışığı: kapağın bulanık kopyası arkada kendi renginde parlar
            np.blurredArt?.let { b ->
                val gs = 1.06f + 0.04f * bass
                c.save(); c.scale(gs, gs, x + size / 2, y + size / 2 + 5f)
                bmpPaint.alpha = (191 * glowK).toInt()
                rect.set(x - 6, y - 1, x + size + 6, y + size + 11); c.drawBitmap(b, null, rect, bmpPaint)
                bmpPaint.alpha = 255; c.restore()
            }
        }
        fill.color = Color.argb((40 * glowK).toInt(), 0, 0, 0)
        c.drawRoundRect(x - 2f, y + 1f, x + size + 2f, y + size + 5f, 16f, 16f, fill)
        if (hideArt) { c.restore(); return }   // kapağın kendisini kahraman çiziyor
        path.reset(); path.addRoundRect(x, y, x + size, y + size, 14f, 14f, Path.Direction.CW)
        fill.color = Color.BLACK
        c.drawPath(path, fill)
        c.save(); c.clipPath(path)
        if (art != null) drawCover(c, art, x, y, size, size)
        else {
            val p = np.palette
            fill.shader = LinearGradient(x, y, x + size, y + size, p[0].argb(0.6), p[2].argb(0.35), Shader.TileMode.CLAMP)
            c.drawRect(x, y, x + size, y + size, fill); fill.shader = null
            drawWaveformGlyph(c, x + size / 2, y + size / 2, 26f, Color.argb(217, 255, 255, 255))
        }
        c.restore()
        stroke.color = Color.argb(18, 255, 255, 255); stroke.strokeWidth = 1f
        rect.set(x + 0.5f, y + 0.5f, x + size - 0.5f, y + size - 0.5f); c.drawRoundRect(rect, 14f, 14f, stroke)
        c.restore()
    }

    private fun drawTimes(c: Canvas, np: NowPlaying, scrub: Float?, left: Float, right: Float, cy: Float, size: Float, color: Int, remaining: Boolean) {
        textStyle(size, Typeface.NORMAL, color, mono = true)
        val dur = np.durationMs
        val base = centerBaseline(cy)
        if (dur > 0) {
            val pos = scrub?.let { (it * dur).toLong() } ?: np.positionMs()
            c.drawText(fmt(pos), left, base, text)
            text.textAlign = Paint.Align.RIGHT
            c.drawText(if (remaining) "-" + fmt(dur - pos) else fmt(dur), right, base, text)
            text.textAlign = Paint.Align.LEFT
        } else {
            fill.color = Color.argb(178, 255, 255, 255)
            if (remaining) { c.drawCircle(left + 2.5f, cy, 2.5f, fill); c.drawText(L("Live", "Canlı"), left + 10f, base, text) }
            else c.drawText(L("Live", "Canlı"), left, base, text)
        }
    }

    /** Kayan başlık: sığmazsa 1,5 sn bekler, sonra 34 pt/sn kayar (Mac'teki MarqueeTitle) */
    private fun drawMarqueeOff() = Perf.off(Perf.TEXT)

    private fun drawMarquee(
        c: Canvas, title: String, subtitle: String?, x: Float, top: Float, width: Float, height: Float, elapsed: Double,
        leading: Boolean, icon: Bitmap? = null, iconSize: Float = 0f, gap: Float = 0f, loopGap: Float = 48f,
    ) {
        if (drawMarqueeOff()) return
        val mainColor = text.color
        subPaint.set(text); subPaint.typeface = typeface(Typeface.NORMAL); subPaint.color = Color.argb(153, 255, 255, 255)
        val subText = subtitle?.let { "  ·  $it" }
        val titleW = marqueeWidth(text, title)
        val tw = titleW + (subText?.let { marqueeWidth(subPaint, it) } ?: 0f)
        val unit = (if (icon != null) iconSize + gap else 0f) + tw
        val base = centerBaseline(top + height / 2)
        fun drawUnit(ox: Float) {
            var cx = ox
            if (icon != null) {
                rect.set(cx, top + height / 2 - iconSize / 2, cx + iconSize, top + height / 2 + iconSize / 2)
                c.drawBitmap(icon, null, rect, bmpPaint); cx += iconSize + gap
            }
            text.color = mainColor; c.drawText(title, cx, base, text)
            if (subText != null) c.drawText(subText, cx + titleW, base, subPaint)
        }
        c.save(); c.clipRect(x, top - 4, x + width, top + height + 4)
        if (unit <= width) drawUnit(if (leading) x else x + (width - unit) / 2)
        else {
            val cycle = unit + loopGap
            val t = max(0.0, elapsed - 1.5)
            val off = ((t * 34) % cycle).toFloat()
            drawUnit(x - off); drawUnit(x - off + cycle)
        }
        c.restore()
    }

    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var lineGrad: LinearGradient? = null
    private var lineKey = 0L
    private val shaderMatrix = android.graphics.Matrix()
    /** 0→1 birim geçiş bir kez yaratılır; uzunluk/konum yerel matrisle verilir */
    private fun lineShader(c0: Int, c1: Int, x0: Float, x1: Float): LinearGradient {
        val key = c0.toLong() shl 32 or (c1.toLong() and 0xffffffffL)
        if (lineGrad == null || key != lineKey) { lineKey = key; lineGrad = LinearGradient(0f, 0f, 1f, 0f, c0, c1, Shader.TileMode.CLAMP) }
        shaderMatrix.reset(); shaderMatrix.setScale(x1 - x0, 1f); shaderMatrix.postTranslate(x0, 0f)
        lineGrad!!.setLocalMatrix(shaderMatrix)
        return lineGrad!!
    }

    private var glowGrad: RadialGradient? = null
    private var glowKey = 0
    private fun glowShader(color: Int, x: Float, y: Float, radius: Float): RadialGradient {
        if (glowGrad == null || color != glowKey) {
            glowKey = color
            val a = Color.alpha(color) / 255.0
            fun withA(k: Double) = Color.argb((a * k * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
            glowGrad = RadialGradient(0f, 0f, 1f, intArrayOf(withA(1.0), withA(0.75), withA(0.28), withA(0.0)),
                floatArrayOf(0f, 0.32f, 0.62f, 1f), Shader.TileMode.CLAMP)
        }
        shaderMatrix.reset(); shaderMatrix.setScale(radius, radius); shaderMatrix.postTranslate(x, y)
        glowGrad!!.setLocalMatrix(shaderMatrix)
        return glowGrad!!
    }
    private val widthMemo = HashMap<String, Float>()
    private fun marqueeWidth(p: Paint, s: String): Float = widthMemo.getOrPut("${p.textSize}|${p.typeface.hashCode()}|$s") {
        if (widthMemo.size > 32) widthMemo.clear()
        p.measureText(s)
    }

    // MARK: Simgeler (SF Symbols karşılıkları)

    private fun drawPlay(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fill.color = color
        path.reset()
        path.moveTo(cx - s * 0.36f, cy - s * 0.5f); path.lineTo(cx + s * 0.5f, cy); path.lineTo(cx - s * 0.36f, cy + s * 0.5f); path.close()
        fill.pathEffect = android.graphics.CornerPathEffect(s * 0.12f)
        c.drawPath(path, fill); fill.pathEffect = null
    }

    private fun drawPause(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fill.color = color
        val w = s * 0.26f; val h = s * 0.92f; val gap = s * 0.18f
        rect.set(cx - gap - w, cy - h / 2, cx - gap, cy + h / 2); c.drawRoundRect(rect, w * 0.3f, w * 0.3f, fill)
        rect.set(cx + gap, cy - h / 2, cx + gap + w, cy + h / 2); c.drawRoundRect(rect, w * 0.3f, w * 0.3f, fill)
    }

    /** backward/forward.fill (iki üçgen) ya da .end.fill (çubuk + üçgen) */
    private fun drawSkip(c: Canvas, cx: Float, cy: Float, s: Float, color: Int, forward: Boolean, bar: Boolean) {
        fill.color = color
        fill.pathEffect = android.graphics.CornerPathEffect(s * 0.1f)
        c.save()
        if (!forward) c.scale(-1f, 1f, cx, cy)
        path.reset()
        if (bar) {
            path.moveTo(cx - s * 0.5f, cy - s * 0.48f); path.lineTo(cx + s * 0.3f, cy); path.lineTo(cx - s * 0.5f, cy + s * 0.48f); path.close()
            c.drawPath(path, fill)
            rect.set(cx + s * 0.34f, cy - s * 0.48f, cx + s * 0.5f, cy + s * 0.48f); c.drawRoundRect(rect, s * 0.05f, s * 0.05f, fill)
        } else {
            for (o in listOf(-0.55f, 0f)) {
                path.reset()
                path.moveTo(cx + o * s, cy - s * 0.42f); path.lineTo(cx + (o + 0.55f) * s, cy); path.lineTo(cx + o * s, cy + s * 0.42f); path.close()
                c.drawPath(path, fill)
            }
        }
        fill.pathEffect = null
        c.restore()
    }

    private fun drawShuffle(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke.color = color; stroke.strokeWidth = s * 0.11f
        val l = cx - s * 0.5f; val r = cx + s * 0.4f; val t = cy - s * 0.3f; val b = cy + s * 0.3f
        path.reset(); path.moveTo(l, b); path.cubicTo(cx - s * 0.1f, b, cx + s * 0.05f, t, r, t); c.drawPath(path, stroke)
        path.reset(); path.moveTo(l, t); path.cubicTo(cx - s * 0.1f, t, cx + s * 0.05f, b, r, b); c.drawPath(path, stroke)
        for (y in listOf(t, b)) {
            path.reset(); path.moveTo(r - s * 0.16f, y - s * 0.14f); path.lineTo(r, y); path.lineTo(r - s * 0.16f, y + s * 0.14f); c.drawPath(path, stroke)
        }
    }

    private fun drawPlusCircle(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke.color = color; stroke.strokeWidth = s * 0.075f
        c.drawCircle(cx, cy, s * 0.46f, stroke)
        c.drawLine(cx - s * 0.2f, cy, cx + s * 0.2f, cy, stroke); c.drawLine(cx, cy - s * 0.2f, cx, cy + s * 0.2f, stroke)
    }

    private fun drawWaveformGlyph(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke.color = color; stroke.strokeWidth = s * 0.1f
        val hs = floatArrayOf(0.35f, 0.7f, 1f, 0.6f, 0.3f)
        for (i in hs.indices) {
            val x = cx + (i - 2) * s * 0.2f
            c.drawLine(x, cy - hs[i] * s * 0.42f, x, cy + hs[i] * s * 0.42f, stroke)
        }
    }

    /** Çıkış cihazı simgesi: üçgen + onu saran yay (OutputGlyph ile aynı) */
    private fun drawOutputGlyph(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        val ox = cx - s / 2; val oy = cy - s / 2
        fill.color = color
        path.reset(); path.moveTo(ox + 0.05f * s, oy + 0.21f * s); path.lineTo(ox + 0.05f * s, oy + 0.79f * s); path.lineTo(ox + 0.5f * s, oy + 0.5f * s); path.close()
        c.drawPath(path, fill)
        stroke.color = color; stroke.strokeWidth = s * 0.12f
        path.reset()
        var first = true
        var a = -108.0
        while (a <= 120.0) {
            val rad = a * PI / 180
            val px = ox + (0.53 + 0.40 * cos(rad)).toFloat() * s; val py = oy + (0.50 + 0.40 * sin(rad)).toFloat() * s
            if (first) { path.moveTo(px, py); first = false } else path.lineTo(px, py)
            a += 4
        }
        c.drawPath(path, stroke)
    }

    // MARK: Kilit ekranı hapı için (temaya uyan arka plan, dalgalar, yazı tipi)

    /** Temanın arka planını verilen boyutta çizer (kırpma çağıranın işi) */
    fun drawThemeBackground(c: Canvas, np: NowPlaying, now: Double, w: Float, h: Float) = drawBackground(c, np, now, w, h)

    /** Temanın dalgaları (stil, renkler, parıltı, akış yönü) — soluk "çalınmamış" kısım olmadan */
    fun drawThemeWaves(c: Canvas, left: Float, right: Float, baseline: Float, amp: Float) =
        drawWaves(c, left.toDouble(), right.toDouble(), baseline.toDouble(), amp.toDouble(), amp.toDouble(), (right - left).toDouble(), null)

    fun themeTypeface(bold: Boolean): Typeface = typeface(if (bold) Typeface.BOLD else Typeface.NORMAL)

    // MARK: Yardımcılar

    /**
     * Üst satırı kameradan kaçır. Kamera solda → yazı kameranın sağından başlar; sağda → sağdaki düğme
     * kameranın soluna geçer; ortada → yazı kameraya kadar kısalır.
     * @return (yazı başlangıcı, yazının bitebileceği en sağ x, sağ düğme merkezi)
     */
    private fun headerSlots(rowTop: Float, rowBottom: Float, textStart: Float, buttonX: Float, buttonHalf: Float): Triple<Float, Float, Float> {
        val a = avoid
        var start = textStart
        var btn = buttonX
        var end = buttonX - buttonHalf - 10f
        if (a != null && a.bottom > rowTop && a.top < rowBottom) {
            when {
                a.centerX() < baseW / 3 -> start = max(textStart, a.right + 10f)
                a.centerX() > baseW * 2 / 3 -> { btn = min(buttonX, a.left - 8f - buttonHalf); end = btn - buttonHalf - 10f }
                else -> end = min(end, a.left - 10f)
            }
        }
        return Triple(start, end, btn)
    }

    /** Kademeli giriş: saydamlık + 10 pt aşağıdan gelme (Mac'teki .stagger) */
    private inline fun group(c: Canvas, t: Float, block: () -> Unit) {
        if (t <= 0.01f) return
        // Giriş bittiyse ekstra katman yok (her karede ekran dışı tampon pahalı)
        if (t >= 0.995f && t <= 1.005f) { block(); return }
        val alpha = (t.coerceIn(0f, 1f) * 255).toInt()
        c.saveLayerAlpha(0f, 0f, baseW, baseH, alpha)
        c.translate(0f, 10f * (1 - t))
        block()
        c.restore()
    }

    private inline fun scaled(c: Canvas, pressed: Boolean, x: Float, y: Float, k: Float = 0.88f, block: () -> Unit) {
        c.save(); if (pressed) c.scale(k, k, x, y); block(); c.restore()
    }

    private val faceCache = HashMap<String, Typeface>()
    private fun typeface(style: Int): Typeface = faceCache.getOrPut("${spec.fontStyle}|$style") { makeTypeface(style) }

    private fun makeTypeface(style: Int): Typeface {
        val bold = style == Typeface.BOLD
        return when (spec.fontStyle) {
            FontStyle.serif -> Typeface.create(Typeface.SERIF, style)
            FontStyle.mono -> Typeface.create(Typeface.MONOSPACE, style)
            FontStyle.rounded -> Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            FontStyle.standard -> Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private var textMono = false
    private fun textStyle(size: Float, style: Int, color: Int, mono: Boolean = false) {
        if (text.textSize != size) text.textSize = size
        val tf = typeface(style); if (text.typeface !== tf) text.typeface = tf
        text.color = color; text.textAlign = Paint.Align.LEFT
        // fontFeatureSettings'i her çağrıda yazmak yazı önbelleğini sıfırlar: yalnızca değişince
        if (mono != textMono) { textMono = mono; text.fontFeatureSettings = if (mono) "tnum" else null }
    }

    private fun centerBaseline(cy: Float): Float { val fm = text.fontMetrics; return cy - (fm.ascent + fm.descent) / 2 }

    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val measureMemo = HashMap<String, Float>()
    private fun measureCached(s: String, size: Float): Float = measureMemo.getOrPut("$size|$s") {
        if (measureMemo.size > 64) measureMemo.clear()
        measurePaint.textSize = size; measurePaint.measureText(s)
    }

    /** Kısaltılmış metin de önbellekte (uzun adlar için her karede döngüyle ölçmesin) */
    private val ellipsisMemo = HashMap<String, String>()
    private fun ellipsize(s: String, max: Float): String = ellipsisMemo.getOrPut("${text.textSize}|${text.typeface.hashCode()}|${max.toInt()}|$s") {
        if (ellipsisMemo.size > 64) ellipsisMemo.clear()
        ellipsizeNow(s, max)
    }

    private fun ellipsizeNow(s: String, max: Float): String {
        if (text.measureText(s) <= max) return s
        var end = s.length
        while (end > 0 && text.measureText(s, 0, end) + text.measureText("…") > max) end--
        return s.substring(0, end) + "…"
    }

    private fun fmt(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%02d:%02d".format(s / 60, s % 60) }

    companion object {
        const val MESH_W = 22; const val MESH_H = 12
        private val GLOW_HIGH = listOf(5.2f to 0.07, 3.4f to 0.12, 2.1f to 0.2)
        private val GLOW_LOW = listOf(3.4f to 0.16)
    }

    /** Yavaş telefonda: tek parıltı çizgisi, daha seyrek dalga noktaları (çağıran ayarlar) */
    var lowQuality = false
        set(v) { field = v; engine.pathStepDiv = if (v) 3.5 else 2.0 }

    // G) Renk geçişleri her karede yeniden yaratılmasın: renk/konum değişmedikçe aynı gölgelendirici
    private val hillCache = arrayOfNulls<LinearGradient>(4)
    private val hillKey = arrayOfNulls<String>(4)
    private fun hillShader(i: Int, y0: Float, y1: Float, c0: Int, c1: Int): LinearGradient {
        val key = "$y0|$y1|$c0|$c1"
        if (hillKey[i] != key) { hillKey[i] = key; hillCache[i] = LinearGradient(0f, y0, 0f, y1, c0, c1, Shader.TileMode.CLAMP) }
        return hillCache[i]!!
    }
}
