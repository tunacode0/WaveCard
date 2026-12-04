package io.github.tunacode0.wavecard.island

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import io.github.tunacode0.wavecard.core.BandLevels
import io.github.tunacode0.wavecard.core.Spectrum
import io.github.tunacode0.wavecard.core.WaveEngine
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Kilit ekranı müzik hapı (One UI 9 "Now Bar" benzeri): altta, kapak dairesi + kayan başlık + ⏮ ⏯ ⏭,
 * alt kenarında minik dalgalar. Kapağa basılı tut → WaveCard adası açılır.
 * Yalnızca telefon kilitliyken, ekran açıkken ve çalan bir şey varken görünür.
 */
/**
 * openIsland(hapın ekrandaki yeri, kartın alt kenarı, kart hapı tamamen örttü/açtı, kapanınca çağrılacak).
 * Kart hapın İÇİNDEN çıkıp önüne geçer; hap arkada yerinde kalır.
 */
typealias OpenFromPill = (RectF, Int, (Boolean) -> Unit, () -> Unit) -> Unit

class LockPillController(private val context: Context, private val openIsland: OpenFromPill) {
    companion object { const val PREF = "lock_pill" }

    private val wm = context.getSystemService(WindowManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val prefs = context.getSharedPreferences("wavecard", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var view: LockPillView? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { update() }
    }

    /** Kilitliyken saniyede bir: müzik başladı/bitti ya da kilit açıldı mı */
    private val poll = object : Runnable {
        override fun run() {
            update()
            if (power.isInteractive && keyguard.isKeyguardLocked) handler.postDelayed(this, 1000)
        }
    }

    fun start() {
        io.github.tunacode0.wavecard.probe.ProbeState.lockPillUpdate = { handler.post { update() } }
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        })
        update()
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        handler.removeCallbacksAndMessages(null)
        hide()
    }

    private fun update() {
        val locked = keyguard.isKeyguardLocked
        val on = power.isInteractive
        val enabled = prefs.getBoolean(PREF, true)
        io.github.tunacode0.wavecard.probe.ProbeMediaListener.refreshTopDirect(context)
        val hasMedia = io.github.tunacode0.wavecard.probe.ProbeState.topController?.metadata != null ||
            io.github.tunacode0.wavecard.probe.ProbeState.demo != null
        val force = io.github.tunacode0.wavecard.probe.ProbeState.forcePill
        if ((locked && on && enabled && hasMedia) || (force && hasMedia)) show() else hide()
        handler.removeCallbacks(poll)
        if (locked && on) handler.postDelayed(poll, 1000)
    }

    private fun show() {
        if (view != null) return
        val dm = context.resources.displayMetrics
        val d = dm.density
        val w = (dm.widthPixels * 0.62f).toInt()
        val pillH = (62 * d).toInt()
        val v = LockPillView(context, pillH, 0, openIsland)
        val p = WindowManager.LayoutParams(
            w, pillH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (14 * d).toInt()
        }
        try { wm.addView(v, p); view = v; v.appear() } catch (_: Throwable) {}
    }

    private fun hide() {
        val v = view ?: return
        view = null
        v.release()
        runCatching { wm.removeView(v) }
    }
}

@SuppressLint("ViewConstructor")
class LockPillView(
    context: Context,
    private val pillH: Int,
    private val waveRoom: Int,
    private val openIsland: OpenFromPill,
) : View(context) {
    private val d = resources.displayMetrics.density
    private val np = NowPlaying(context)
    private val engine = WaveEngine()
    /** Hap seçili temaya uyar: arka plan, dalga stili/renkleri, yazı tipi, kenar ışığı */
    private val renderer = CardRenderer(engine)
    private val spectrum = Spectrum()
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * resources.displayMetrics.density }
    private val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 255, 255, 255); textSize = 12.5f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val rect = RectF()
    private val matrix = Matrix()
    private val capsule = Path()
    private var capsuleW = -1
    private var shaderArt: android.graphics.Bitmap? = null
    private var artShader: BitmapShader? = null
    private val pacer = io.github.tunacode0.wavecard.probe.FramePacer()

    private var appearAt = 0.0
    private var pressed = -1          // 0 önceki · 1 oynat · 2 sonraki
    private var artHold = false
    /**
     * Kapağa basılı tut: WaveCard kartı hapın İÇİNDEN, kendi oranında küçük bir dikdörtgen olarak çıkar ve
     * büyüyerek hapın önüne geçer (hap arkada yerinde kalır). Kart hapı tamamen örtünce hap çizmeyi duraklatır.
     */
    private var cardOpen = false
    private val longPressArt = Runnable {
        artHold = false
        if (cardOpen) return@Runnable
        cardOpen = true
        val loc = IntArray(2); getLocationOnScreen(loc)
        val from = RectF(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + width).toFloat(), (loc[1] + pillH).toFloat())
        // Kartın alt kenarı hapınkinden 2 dp aşağıda: kart tam açıkken hapın kenarı kartın altından sızmasın
        openIsland(from, loc[1] + pillH + (2 * d).toInt(), { covered -> post { if (covered) pauseFrames() else resumeFrames() } }) {
            cardOpen = false
            // Kart açıkken kilit açıldıysa hap zaten kaldırıldı: yeniden canlandırma
            resumeFrames()
        }
    }

    private fun pauseFrames() { Choreographer.getInstance().removeFrameCallback(frame) }
    private fun resumeFrames() {
        if (!isAttachedToWindow) return
        Choreographer.getInstance().removeFrameCallback(frame)
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun now() = SystemClock.uptimeMillis() / 1000.0

    /** Hapa dokunmak kilit ekranının kapanma sayacını sıfırlamıyor: son dokunuştan sonra 10 sn ekran açık kalsın */
    private val releaseScreen = Runnable { keepScreenOn = false }
    private fun touched() {
        keepScreenOn = true
        handler.removeCallbacks(releaseScreen)
        handler.postDelayed(releaseScreen, 10_000)
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(n: Long) {
            Choreographer.getInstance().postFrameCallback(this)
            if (!pacer.shouldDraw(n, animating = now() - appearAt < 0.6)) return
            renderer.lowQuality = pacer.lowQuality
            val t = now()
            np.refresh(t)
            val lv = when {
                spectrum.available -> spectrum.analyze()
                np.isPlaying -> { spectrum.analyze(); WaveEngine.demoLevels(t) }
                else -> { spectrum.analyze(); BandLevels() }
            }
            engine.step(t, lv, 1.0, renderer.spec.flowSpeed)
            invalidate()
        }
    }

    init {
        np.onPalette = { p -> post { engine.setTargetColors(p) } }
        // Ekran görüntüsü modu: adb ile "kapağa basılı tut"
        io.github.tunacode0.wavecard.probe.ProbeState.pillOpen = { post { if (isAttachedToWindow && visibility == VISIBLE) longPressArt.run() } }
    }

    fun appear(animated: Boolean = true) {
        val id = io.github.tunacode0.wavecard.probe.ProbeState.demoTheme
            ?: context.getSharedPreferences("wavecard", Context.MODE_PRIVATE).getString("theme", io.github.tunacode0.wavecard.core.ThemeSpec.waveCard.id)
        renderer.spec = io.github.tunacode0.wavecard.core.ThemeSpec.all(context).firstOrNull { it.id == id } ?: io.github.tunacode0.wavecard.core.ThemeSpec.waveCard
        text.typeface = renderer.themeTypeface(bold = true)
        // Karttan geri dönerken animasyonsuz: kart tam hap boyutuna küçüldüğü an hap aynen yerinde
        appearAt = if (animated) now() else now() - 5
        np.refresh(appearAt)
        engine.snapColors(np.palette)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) spectrum.startAsync()
        Choreographer.getInstance().removeFrameCallback(frame)
        Choreographer.getInstance().postFrameCallback(frame)
    }

    fun release() {
        Choreographer.getInstance().removeFrameCallback(frame)
        handler.removeCallbacksAndMessages(null)
        spectrum.stop()
    }

    private fun haptic(e: Int) { try { vibrator?.vibrate(VibrationEffect.createPredefined(e)) } catch (_: Throwable) {} }

    // Yerleşim (pencere koordinatı)
    private val pill get() = RectF(0f, 0f, width.toFloat(), pillH.toFloat())
    private val artSize get() = pillH - 14 * d
    private val artCx get() = 7 * d + artSize / 2
    private val contentL get() = 7 * d + artSize + 10 * d
    private val contentR get() = width - 18 * d
    private fun buttonX(i: Int) = contentL + (contentR - contentL) * (0.18f + 0.32f * i)
    private val buttonsY get() = pillH * 0.64f

    override fun onDraw(c: Canvas) {
        val t = now()
        // Giriş: yaylı büyüme + belirme
        val k = (1 - Math.exp(-(t - appearAt) * 9.0) * Math.cos((t - appearAt) * 7.0)).toFloat().coerceIn(0f, 1.08f)
        c.save()
        c.scale(0.86f + 0.14f * k, 0.86f + 0.14f * k, width / 2f, pillH / 2f)
        val alpha = (min(1f, k) * 255).toInt()

        // Hap gövdesi: temanın arka planı, kapsül şekline kırpılmış
        val p = pill
        if (capsuleW != width) { capsuleW = width; capsule.reset(); capsule.addRoundRect(p, p.height() / 2, p.height() / 2, Path.Direction.CW) }
        val layered = alpha < 255
        if (layered) c.saveLayerAlpha(p, alpha) else c.save()
        c.save(); c.clipPath(capsule)
        renderer.drawThemeBackground(c, np, t, p.width(), p.height())
        // Dalgalar hapın İÇİNDE: alt kenar boyunca, düğmelerin altında
        // Taban çizgisi = hapın alt kenarı: dalgalar kenara oturur (düz kısım boyunca, yuvarlak uçlar arası)
        val wl = p.height() * 0.5f; val wr = p.width() - p.height() * 0.5f
        renderer.drawThemeWaves(c, wl, wr, p.height(), 11f * d)
        c.restore()
        // Üstten vuran kenar ışığı (temanın kenar saydamlığı; hiç yoksa çok hafif)
        val o = maxOf(renderer.spec.borderOpacity, 0.06)
        border.shader = LinearGradient(0f, 0f, 0f, p.bottom,
            Color.argb((min(1.0, o * 2.6) * 255).toInt(), 255, 255, 255), Color.argb((o * 0.4 * 255).toInt(), 255, 255, 255), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(p.left + 0.5f, p.top + 0.5f, p.right - 0.5f, p.bottom - 0.5f), p.height() / 2, p.height() / 2, border)
        border.shader = null

        // Kapak dairesi
        val s = artSize
        val cy = pillH / 2f
        val art = np.artwork
        if (art != null) {
            if (art !== shaderArt) { shaderArt = art; artShader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            val shader = artShader!!
            val scale = s / min(art.width, art.height)
            matrix.reset(); matrix.setScale(scale, scale)
            matrix.postTranslate(artCx - art.width * scale / 2, cy - art.height * scale / 2)
            shader.setLocalMatrix(matrix)
            artPaint.shader = shader; artPaint.alpha = alpha
            val hold = if (artHold) 0.92f else 1f
            c.drawCircle(artCx, cy, s / 2 * hold, artPaint)
        } else {
            artPaint.shader = LinearGradient(artCx - s / 2, cy - s / 2, artCx + s / 2, cy + s / 2,
                np.palette[0].argb(), np.palette[2].argb(), Shader.TileMode.CLAMP)
            c.drawCircle(artCx, cy, s / 2, artPaint)
        }

        // Kayan başlık: "Şarkı · Sanatçı"
        val line = if (np.artist.isNotEmpty()) "${np.title}  ·  ${np.artist}" else np.title
        text.alpha = alpha * 225 / 255
        val tw = text.measureText(line)
        val avail = contentR - contentL
        val ty = pillH * 0.32f - (text.descent() + text.ascent()) / 2
        c.save(); c.clipRect(contentL, 0f, contentR, pillH.toFloat())
        if (tw <= avail) c.drawText(line, contentL + (avail - tw) / 2, ty, text)
        else {
            val cycle = tw + 40 * d
            val off = (((t - np.trackChangedAt - 1.5).coerceAtLeast(0.0) * 30 * d) % cycle).toFloat()
            c.drawText(line, contentL - off, ty, text); c.drawText(line, contentL - off + cycle, ty, text)
        }
        c.restore()

        // ⏮ ⏯ ⏭
        icon.alpha = alpha
        val g = 15 * d
        for (i in 0..2) {
            val x = buttonX(i); val y = buttonsY
            c.save(); if (pressed == i) c.scale(0.85f, 0.85f, x, y)
            when (i) {
                0 -> skip(c, x, y, g, forward = false)
                1 -> if (np.isPlaying) pause(c, x, y, g) else play(c, x, y, g)
                else -> skip(c, x, y, g, forward = true)
            }
            c.restore()
        }
        c.restore()   // saveLayerAlpha
        c.restore()   // giriş ölçeği
    }

    private fun play(c: Canvas, x: Float, y: Float, s: Float) {
        path.reset(); path.moveTo(x - s * 0.36f, y - s * 0.5f); path.lineTo(x + s * 0.5f, y); path.lineTo(x - s * 0.36f, y + s * 0.5f); path.close()
        c.drawPath(path, icon)
    }

    private fun pause(c: Canvas, x: Float, y: Float, s: Float) {
        val w = s * 0.26f; val h = s * 0.95f; val gap = s * 0.17f
        c.drawRoundRect(RectF(x - gap - w, y - h / 2, x - gap, y + h / 2), w * 0.3f, w * 0.3f, icon)
        c.drawRoundRect(RectF(x + gap, y - h / 2, x + gap + w, y + h / 2), w * 0.3f, w * 0.3f, icon)
    }

    private fun skip(c: Canvas, x: Float, y: Float, s: Float, forward: Boolean) {
        c.save(); if (!forward) c.scale(-1f, 1f, x, y)
        path.reset(); path.moveTo(x - s * 0.45f, y - s * 0.48f); path.lineTo(x + s * 0.3f, y); path.lineTo(x - s * 0.45f, y + s * 0.48f); path.close()
        c.drawPath(path, icon)
        c.drawRoundRect(RectF(x + s * 0.34f, y - s * 0.48f, x + s * 0.5f, y + s * 0.48f), s * 0.05f, s * 0.05f, icon)
        c.restore()
    }

    private fun buttonAt(x: Float, y: Float): Int {
        if (y < pillH * 0.4f || y > pillH) return -1
        for (i in 0..2) if (kotlin.math.abs(x - buttonX(i)) < 26 * d) return i
        return -1
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val onArt = (e.x - artCx) * (e.x - artCx) + (e.y - pillH / 2f) * (e.y - pillH / 2f) <= (artSize / 2 + 6 * d).let { it * it }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) touched()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (onArt) { artHold = true; handler.postDelayed(longPressArt, 300) }
                else pressed = buttonAt(e.x, e.y)
            }
            MotionEvent.ACTION_MOVE -> if (pressed >= 0 && buttonAt(e.x, e.y) != pressed) pressed = -1
            MotionEvent.ACTION_UP -> {
                if (artHold) { artHold = false; handler.removeCallbacks(longPressArt) }
                if (pressed >= 0) {
                    haptic(VibrationEffect.EFFECT_CLICK)
                    when (pressed) { 0 -> np.previous(); 1 -> np.playPause(); 2 -> np.next() }
                }
                pressed = -1
            }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; artHold = false; handler.removeCallbacks(longPressArt) }
        }
        return true
    }
}
