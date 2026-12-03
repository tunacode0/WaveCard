package io.github.tunacode0.wavecard.probe

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import io.github.tunacode0.wavecard.core.BandLevels
import io.github.tunacode0.wavecard.core.Spectrum
import io.github.tunacode0.wavecard.core.ThemeSpec
import io.github.tunacode0.wavecard.core.WaveEngine
import io.github.tunacode0.wavecard.island.CardRenderer
import io.github.tunacode0.wavecard.island.CardRenderer.Hit
import io.github.tunacode0.wavecard.island.Hole
import io.github.tunacode0.wavecard.island.HoleConfig
import io.github.tunacode0.wavecard.island.NowPlaying
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * WaveCard Ada. Normalde HİÇ görünmez; kamera deliğinin üstünde görünmez küçük bir dokunma alanı vardır.
 *  • Kapalıyken deliğe basılı tut → titreşim + kart delikten yaylı animasyonla büyür (Mac kartının aynısı)
 *  • Açıkken deliğe dokun → kapanır · deliğe basılı tut → müzik uygulaması açılır · dışarı dokun → kapanır
 * Servis yalnızca çizim yapar; ekran içeriği okumaz.
 */
class ProbeIslandService : AccessibilityService() {
    private var wm: WindowManager? = null
    private var view: IslandView? = null
    private var params: WindowManager.LayoutParams? = null
    private var lockPill: io.github.tunacode0.wavecard.island.LockPillController? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in HoleConfig.keys) {
            view?.setHole(HoleConfig.current(this), preview = true)
            place(view?.isShown == true && view?.isOpen == true)
        }
    }

    override fun onServiceConnected() {
        ProbeState.islandConnected.value = true
        val w = getSystemService(WindowManager::class.java)
        wm = w
        val hole = HoleConfig.current(this)
        val v = IslandView(this, onOpenChange = { open -> place(open) })
        v.setHole(hole, preview = false)
        view = v
        val p = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        params = p
        try {
            w.addView(v, p)
            place(false)
            ProbeState.islandInfo.value = "Hazır: kamera deliğine basılı tut"
        } catch (e: Throwable) {
            ProbeState.islandInfo.value = "Ada eklenemedi: ${e.message}"
        }
        HoleConfig.prefs(this).registerOnSharedPreferenceChangeListener(prefsListener)
        // Önceki oturumlardan "yavaş cihaz" kaydı + tema listesini arka planda önceden oku
        val wp = HoleConfig.prefs(this)
        FramePacer.deviceSlow = wp.getBoolean("device_slow", false)
        FramePacer.onDetected = { wp.edit().putBoolean("device_slow", true).apply() }
        Thread { runCatching { ThemeSpec.all(applicationContext) } }.start()
        // Güncellemeden sonra MIUI bildirim dinleyicisini bazen yeniden bağlamıyor: 3 sn sonra kontrol et
        android.os.Handler(mainLooper).postDelayed({ ProbeMediaListener.rebindIfNeeded(applicationContext) }, 3000)
        // Kartı görünmez bir yüzeye önceden çiz: gölgelendirici derleme + ilk çalıştırma, ilk gerçek açılışta olmasın
        android.os.Handler(mainLooper).postDelayed({ io.github.tunacode0.wavecard.island.Warmup.run(applicationContext) }, 3000)
        io.github.tunacode0.wavecard.core.Updater.schedule(this)
        // Kilit ekranı müzik hapı: kapağa basılı tut → ada
        lockPill = io.github.tunacode0.wavecard.island.LockPillController(this) { from, radius, bottom, done ->
            openPillCard(from, radius, bottom, done)
        }.also { it.start() }
        ProbeState.log(ProbeState.islandInfo.value + " · delik merkez (${hole.cx.toInt()}, ${hole.cy.toInt()}) r=${hole.r.toInt()}")
    }

    /**
     * Kilit ekranı hapından açılan kart: KENDİ penceresinde, en baştan hapın olduğu yerde eklenir.
     * (Kamera adasının penceresini taşımak, taşınma bitene kadar ilk kareleri ekranın üstünde gösteriyordu.)
     */
    private fun openPillCard(from: RectF, radius: Float, bottom: Int, done: () -> Unit) {
        val w = wm ?: return done()
        var card: IslandView? = null
        val v = IslandView(this, onOpenChange = { open ->
            if (!open) { card?.let { it.release(); runCatching { w.removeView(it) } }; card = null; done() }
        }, registerHooks = false)
        card = v
        v.setHole(HoleConfig.current(this), preview = false)
        v.prepareFrom(from, radius, bottom)
        val r = v.windowRect
        val p = WindowManager.LayoutParams(
            r.width(), r.height(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = r.left; y = r.top }
        try {
            w.addView(v, p)
            v.windowOrigin(r.left, r.top)
            ProbeState.log("Hap kartı: hap ${from.toShortString()} → pencere ${r.toShortString()}")
            v.openFrom(from, radius, bottom, onClosed = {})
        } catch (e: Throwable) {
            ProbeState.log("Hap kartı açılamadı: ${e.message}")
            card = null; done()
        }
    }

    /** Kapalı: pencere = deliğin dokunma alanı. Açık: pencere = kart + yay taşması payı. */
    private fun place(open: Boolean) {
        val v = view ?: return
        val p = params ?: return
        val r = if (open) v.windowRect else v.touchRect
        p.x = r.left; p.y = r.top; p.width = r.width(); p.height = r.height()
        v.windowOrigin(r.left, r.top)
        try { wm?.updateViewLayout(v, p) } catch (_: Throwable) {}
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        ProbeState.islandConnected.value = false
        ProbeState.islandInfo.value = "Ada servisi kapalı"
        HoleConfig.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        lockPill?.stop(); lockPill = null
        view?.let { v -> v.release(); try { wm?.removeView(v) } catch (_: Throwable) {} }
        view = null
        return super.onUnbind(intent)
    }
}

/** Ucuz gölge: (genişleme dp, saydamlık) katmanları — her karede bulanıklaştırma yok */
private val SHADOW_STEPS = listOf(14f to 10, 9f to 16, 5f to 24, 2f to 30)

/**
 * Uyarlanabilir kare hızı: telefon 60 fps'e yetişemiyorsa (kare aralığı ortalaması 20 ms'yi aşarsa) her ikinci
 * karede çiz ve düşük kaliteye geç. Kararlı 30 fps, titreyen 35–40'tan akıcı görünür. Yarım hıza geçince ölçüm
 * iyileşeceği için geri dönülmez (ileri geri zıplamasın); cihaz "yavaş" diye hatırlanır, sonraki açılış baştan yarım hızda.
 */
class FramePacer {
    companion object {
        @Volatile var deviceSlow = false
        /** Kalıcı kayıt: uygulama yeniden başlasa da ilk kareden 30 fps (ilk açılışta takılıp sonra toparlamasın) */
        var onDetected: (() -> Unit)? = null
    }
    private var last = 0L
    private var avgMs = 16.7
    private var frames = 0
    private var odd = false
    val lowQuality get() = deviceSlow

    fun shouldDraw(nanos: Long, animating: Boolean): Boolean {
        if (last != 0L) {
            val ms = (nanos - last) / 1e6
            if (ms < 100) { avgMs += (ms - avgMs) * 0.08; frames++ }
        }
        last = nanos
        if (!deviceSlow && frames > 24 && avgMs > 20.0) { deviceSlow = true; onDetected?.invoke() }
        // Yavaş cihazda açılış/kapanış yayı da 30 fps: titreyen 40 fps'ten akıcı (yay zamana göre hesaplanır)
        if (!deviceSlow) return true
        odd = !odd
        return odd
    }
}

/** Basılı tutma süreleri: açmak için kısa, uygulamayı açmak için biraz daha uzun (yanlışlıkla olmasın) */
private const val OPEN_HOLD_MS = 220L
private const val APP_HOLD_MS = 320L

/** Sönümlü yay (SwiftUI .spring(response:dampingFraction:) ile aynı eğri) */
private fun spring(t: Double, response: Double, damping: Double): Double {
    if (t <= 0) return 0.0
    val w0 = 2 * PI / response
    return if (damping < 1) {
        val wd = w0 * sqrt(1 - damping * damping)
        1 - exp(-damping * w0 * t) * (cos(wd * t) + damping * w0 / wd * sin(wd * t))
    } else 1 - exp(-w0 * t) * (1 + w0 * t)
}

@SuppressLint("ViewConstructor")
class IslandView(
    context: Context,
    private val onOpenChange: (Boolean) -> Unit,
    /** Yalnızca kamera adası: ekran görüntüsü modunun aç/kapat kancalarını üstlenir */
    registerHooks: Boolean = true,
) : View(context) {
    private val d = resources.displayMetrics.density
    private val screenW = resources.displayMetrics.widthPixels
    private val prefs = context.getSharedPreferences("wavecard", Context.MODE_PRIVATE)

    private val engine = WaveEngine()
    private val renderer = CardRenderer(engine)
    private val np = NowPlaying(context).apply { onPalette = { p -> post { engine.setTargetColors(p) } } }
    private val spectrum = Spectrum()
    private val vibrator = context.getSystemService(Vibrator::class.java)

    var hole = Hole(0f, 0f, 1f); private set
    var touchRect = Rect(); private set
    var cardRect = Rect(); private set
    var windowRect = Rect(); private set
    private val margin = (14 * d).toInt()

    private var winX = 0; private var winY = 0
    fun windowOrigin(x: Int, y: Int) { winX = x; winY = y; invalidate() }

    private enum class Phase { Hidden, Opening, Open, Closing }
    private var phase = Phase.Hidden
    val isOpen get() = phase == Phase.Opening || phase == Phase.Open
    private var phaseStart = 0.0
    private var closeFrom = 1.0
    private var swallowGesture = false
    private var pressed = Hit.None
    private var scrub: Float? = null
    private var holeGesture = false
    private var previewUntil = 0.0
    private val handler = Handler(Looper.getMainLooper())
    private val longPressOpen = Runnable { swallowGesture = true; open() }
    private val longPressApp = Runnable {
        holeGesture = false
        haptic(VibrationEffect.EFFECT_HEAVY_CLICK)
        np.openApp(); close(silent = true)
    }
    private val autoClose = Runnable { close() }
    private val appear = FloatArray(3)

    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowRect = RectF()
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val clip = Path()
    private val shapeRect = RectF()

    private fun now() = SystemClock.uptimeMillis() / 1000.0

    init {
        if (registerHooks) {
            ProbeState.openIsland = { post { if (isOpen) close(silent = true); postDelayed({ open() }, 650) } }
            ProbeState.closeIsland = { post { close(silent = true) } }
        }
    }

    private val pacer = FramePacer()

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(nanos: Long) {
            if (phase == Phase.Hidden) return
            Choreographer.getInstance().postFrameCallback(this)
            // Yavaş telefonda her ikinci karede çiz (kararlı 30 fps); açılış/kapanış yayı hep tam hızda
            if (!io.github.tunacode0.wavecard.core.Perf.on(io.github.tunacode0.wavecard.core.Perf.NOPACE) &&
                !pacer.shouldDraw(nanos, animating = phase != Phase.Open)) return
            renderer.lowQuality = pacer.lowQuality
            val t = now()
            np.refresh(t)
            val levels = when {
                io.github.tunacode0.wavecard.core.Perf.off(io.github.tunacode0.wavecard.core.Perf.SPECTRUM) -> WaveEngine.demoLevels(t)
                spectrum.available -> spectrum.analyze()
                np.isPlaying -> { spectrum.analyze(); WaveEngine.demoLevels(t) }   // gerçek ses yoksa: senkron demo ritim
                else -> { spectrum.analyze(); BandLevels() }
            }
            engine.step(t, levels, 1.0, renderer.spec.flowSpeed)
            invalidate()
        }
    }

    /** Delik değişti (otomatik algılama ya da kullanıcının ayarı). preview: konumu birkaç saniye halkayla göster */
    fun setHole(h: Hole, preview: Boolean) {
        hole = h
        touchRect = h.touchRect(d)
        layoutFor(renderer.spec)
        if (preview && phase == Phase.Hidden) {
            previewUntil = now() + 2.5
            invalidate()
            postInvalidateDelayed(2600)
        }
    }

    /** Kilit ekranı hapından açılırken: şekil hapın kendisinden başlar, kart hapın altına yaslanıp yukarı büyür */
    /** Pencere yeni yerine taşınana kadar çizme (yoksa ilk kareler eski yerde — ekranın üstünde — görünür) */
    private var waitingForWindow = false
    private var waitSince = 0.0
    private val loc = IntArray(2)

    private var morphFrom: RectF? = null
    private var morphFromRadius = 0f
    private var anchorBottom: Int? = null
    private var onClosedOnce: (() -> Unit)? = null

    private fun layoutFor(spec: ThemeSpec) {
        renderer.spec = spec
        val w = min(screenW - (16 * d).toInt(), (400 * d).toInt())
        val h = (w * spec.layout.baseH / spec.layout.baseW).toInt()
        anchorBottom?.let { bottom ->
            val left = (screenW - w) / 2
            cardRect = Rect(left, bottom - h, left + w, bottom)
            windowRect = Rect(maxOf(0, left - margin), cardRect.top - margin, minOf(screenW, left + w + margin), bottom + margin)
            renderer.avoid = null   // kamera yok: üst satır normal yerinde
            return
        }
        val left = when {
            hole.cx < screenW / 3f -> (8 * d).toInt()
            hole.cx > screenW * 2 / 3f -> screenW - (8 * d).toInt() - w
            else -> (screenW - w) / 2
        }
        val top = (6 * d).toInt()
        cardRect = Rect(left, top, left + w, top + h)
        windowRect = Rect(maxOf(0, left - margin), 0, minOf(screenW, left + w + margin), maxOf(top + h + margin, touchRect.bottom))
        // Üst satır kameradan kaçsın: deliği (+ pay) kartın taban koordinatına çevir
        val f = w / spec.layout.baseW
        val pad = 6 * d
        renderer.avoid = RectF(
            (hole.cx - hole.r - pad - left) / f, (hole.cy - hole.r - pad - top) / f,
            (hole.cx + hole.r + pad - left) / f, (hole.cy + hole.r + pad - top) / f,
        )
    }

    /** Kilit ekranı hapından aç: [from] hapın ekrandaki yeri, kart hapın altına ([bottom]) yaslanır */
    fun openFrom(from: RectF, radius: Float, bottom: Int, onClosed: () -> Unit) {
        if (isOpen) return
        prepareFrom(from, radius, bottom)
        onClosedOnce = onClosed
        openInternal()
    }

    /** Hap modu için yerleşimi önceden hesapla: pencere en baştan doğru yerde eklenebilsin */
    fun prepareFrom(from: RectF, radius: Float, bottom: Int) {
        morphFrom = from; morphFromRadius = radius; anchorBottom = bottom
        val id = ProbeState.demoTheme ?: prefs.getString("theme", ThemeSpec.waveCard.id)
        layoutFor(ThemeSpec.all(context).firstOrNull { it.id == id } ?: ThemeSpec.waveCard)
    }

    fun open() {
        if (isOpen) return
        morphFrom = null; anchorBottom = null; onClosedOnce = null
        openInternal()
    }

    private fun openInternal() {
        val id = ProbeState.demoTheme ?: prefs.getString("theme", ThemeSpec.waveCard.id)
        layoutFor(ThemeSpec.all(context).firstOrNull { it.id == id } ?: ThemeSpec.waveCard)
        haptic(VibrationEffect.EFFECT_HEAVY_CLICK)
        val t = now()
        np.refresh(t)
        engine.snapColors(np.palette)
        engine.beginReveal(t)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) spectrum.startAsync()
        phase = Phase.Opening; phaseStart = t
        previewUntil = 0.0
        // Bu katmana dokunmak sistemin "kullanıcı etkin" sayacını sıfırlamıyor (özellikle kilit ekranında):
        // kart açıkken ekran açık kalsın; kart 12 sn dokunulmazsa kapanır, sonra normal süre işler
        keepScreenOn = true
        waitingForWindow = true; waitSince = t
        onOpenChange(true)
        Choreographer.getInstance().postFrameCallback(frame)
        scheduleAutoClose()
    }

    fun close(silent: Boolean = false) {
        if (!isOpen) return
        closeFrom = if (phase == Phase.Opening) spring(now() - phaseStart, 0.5, 0.8).coerceAtMost(1.0) else 1.0
        phase = Phase.Closing; phaseStart = now()
        pressed = Hit.None; scrub = null; holeGesture = false
        handler.removeCallbacks(autoClose); handler.removeCallbacks(longPressApp)
        if (!silent) haptic(VibrationEffect.EFFECT_TICK)
    }

    private fun finishClose() {
        keepScreenOn = false
        phase = Phase.Hidden
        spectrum.stop()
        onOpenChange(false)
        onClosedOnce?.invoke(); onClosedOnce = null
        invalidate()
    }

    /** Dynamic Island gibi kendi kendine kapanır (dokunuldukça süre uzar) */
    private fun scheduleAutoClose() {
        handler.removeCallbacks(autoClose)
        handler.postDelayed(autoClose, 12_000)
    }

    fun release() {
        Choreographer.getInstance().removeFrameCallback(frame)
        handler.removeCallbacksAndMessages(null)
        spectrum.stop()
    }

    private fun haptic(effect: Int) {
        try { vibrator?.vibrate(VibrationEffect.createPredefined(effect)) } catch (_: Throwable) {}
    }

    override fun onDraw(c: Canvas) {
        if (phase == Phase.Hidden) {
            // Kamera konumu ayarlanırken: deliğin yerini halkayla göster
            if (now() < previewUntil) {
                val x = hole.cx - winX; val y = hole.cy - winY
                ring.color = Color.argb(90, 255, 64, 160); ring.style = Paint.Style.FILL
                c.drawCircle(x, y, hole.r + 4 * d, ring)
                ring.color = Color.WHITE; ring.style = Paint.Style.STROKE; ring.strokeWidth = 2 * d
                c.drawCircle(x, y, hole.r + 4 * d, ring)
            }
            return
        }
        var t = now()
        if (waitingForWindow) {
            getLocationOnScreen(loc)
            val placed = kotlin.math.abs(loc[0] - winX) <= 2 && kotlin.math.abs(loc[1] - winY) <= 2 && width == windowRect.width()
            if (!placed && t - waitSince < 0.25) { phaseStart = t; return }
            waitingForWindow = false
            phaseStart = t; t = now()
        }
        val el = t - phaseStart
        val pw: Double; val ph: Double
        when (phase) {
            Phase.Opening -> {
                pw = spring(el, 0.42, 0.74)
                ph = spring(el - 0.035, 0.52, 0.78)
                if (el > 1.2) phase = Phase.Open
            }
            Phase.Closing -> {
                pw = closeFrom * (1 - spring(el - 0.04, 0.34, 1.0))
                ph = closeFrom * (1 - spring(el, 0.3, 1.0))
                if (el > 0.55) { finishClose(); return }
            }
            else -> { pw = 1.0; ph = 1.0 }
        }
        if (phase == Phase.Closing) {
            val fade = (1 - el / 0.15).coerceIn(0.0, 1.0).toFloat()
            for (i in appear.indices) appear[i] = min(appear[i], fade)
        } else {
            val delays = doubleArrayOf(0.12, 0.17, 0.24)
            for (i in 0..2) appear[i] = spring(el - delays[i], 0.5, 0.85).toFloat()
        }

        // Şekil: delikteki küçük daireden (ya da kilit ekranı hapından) karta (ekran → pencere koordinatı)
        val hr = hole.r
        val from = morphFrom ?: RectF(hole.cx - hr, hole.cy - hr, hole.cx + hr, hole.cy + hr)
        val fromR = if (morphFrom != null) morphFromRadius else hr
        fun lerp(a: Float, b: Float, k: Double) = (a + (b - a) * k).toFloat()
        val l = lerp(from.left, cardRect.left.toFloat(), pw) - winX
        val r = lerp(from.right, cardRect.right.toFloat(), pw) - winX
        val tp = lerp(from.top, cardRect.top.toFloat(), ph) - winY
        val b = lerp(from.bottom, cardRect.bottom.toFloat(), ph) - winY
        if (r - l < 2 || b - tp < 2) return
        val f = cardRect.width() / renderer.baseW
        val radius = lerp(fromR, (renderer.spec.cornerRadius * f).toFloat(), min(pw, ph))
        shapeRect.set(l, tp, r, b)

        val sh = min(pw, ph).toFloat().coerceIn(0f, 1f) * renderer.spec.shadow.toFloat()
        if (sh > 0.02f && !io.github.tunacode0.wavecard.core.Perf.off(io.github.tunacode0.wavecard.core.Perf.SHADOW)) {
            for ((grow, a) in SHADOW_STEPS) {
                shadowPaint.color = Color.argb((a * sh).toInt(), 0, 0, 0)
                shadowRect.set(shapeRect.left - grow * d, shapeRect.top - grow * d + 6 * d, shapeRect.right + grow * d, shapeRect.bottom + grow * d + 6 * d)
                c.drawRoundRect(shadowRect, radius + grow * d, radius + grow * d, shadowPaint)
            }
        }
        c.drawRoundRect(shapeRect, radius, radius, black)

        // Kamera adası: siyah delikten çıkar → arka plan sonradan belirir. Kilit hapı zaten temalı:
        // arka plan baştan sona görünür (kapanırken siyaha dönmesin, hapa kesintisiz dönüşsün)
        val body = if (morphFrom != null) 1.0 else ((min(pw, ph) - 0.25) / 0.5).coerceIn(0.0, 1.0)
        if (body > 0) {
            val settled = phase == Phase.Open
            c.save()
            if (!settled) { clip.reset(); clip.addRoundRect(shapeRect, radius, radius, Path.Direction.CW); c.clipPath(clip) }
            if (body < 0.995) c.saveLayerAlpha(shapeRect, (body * 255).toInt())
            c.translate((cardRect.left - winX).toFloat(), (cardRect.top - winY).toFloat())
            c.scale(f, f)
            renderer.draw(c, np, t, appear, pressed, scrub)
            if (body < 0.995) c.restore()
            c.restore()
        }
    }

    private fun toBase(e: MotionEvent): Pair<Float, Float> {
        val f = cardRect.width() / renderer.baseW
        return ((e.x + winX - cardRect.left) / f) to ((e.y + winY - cardRect.top) / f)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (phase == Phase.Hidden) {
            // Deliğe kısa basılı tutma (OPEN_HOLD_MS) → aç; dokunup çekmek bir şey yapmaz
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> handler.postDelayed(longPressOpen, OPEN_HOLD_MS)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { handler.removeCallbacks(longPressOpen); swallowGesture = false }
            }
            return true
        }
        // Kartı açan parmak kalkana kadar o hareketi yok say (bırakınca kapanmasın)
        if (swallowGesture) {
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) swallowGesture = false
            return true
        }
        if (phase == Phase.Closing) return true
        scheduleAutoClose()
        val sx = e.x + winX; val sy = e.y + winY
        val (bx, by) = toBase(e)
        val inCard = bx in 0f..renderer.baseW && by in 0f..renderer.baseH
        when (e.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> close()
            MotionEvent.ACTION_DOWN -> {
                if (hole.contains(sx, sy, 14 * d)) {
                    // Kameraya dokun → kapat · basılı tut → müzik uygulamasını aç
                    holeGesture = true
                    handler.postDelayed(longPressApp, APP_HOLD_MS)
                    return true
                }
                val h = if (inCard) renderer.hitTest(bx, by) else Hit.None
                if (h == Hit.Scrub && np.canSeek) { scrub = renderer.scrubFraction(bx); haptic(VibrationEffect.EFFECT_TICK) }
                else pressed = h
                if (!inCard) pressed = Hit.None
            }
            MotionEvent.ACTION_MOVE -> {
                if (holeGesture && !hole.contains(sx, sy, 30 * d)) { holeGesture = false; handler.removeCallbacks(longPressApp) }
                if (scrub != null) scrub = renderer.scrubFraction(bx)
                else if (pressed != Hit.None && renderer.hitTest(bx, by) != pressed) pressed = Hit.None
            }
            MotionEvent.ACTION_UP -> {
                if (holeGesture) {
                    handler.removeCallbacks(longPressApp); holeGesture = false
                    close(); return true
                }
                val s = scrub
                if (s != null) {
                    np.seekTo((s * np.durationMs).toLong()); scrub = null
                } else if (pressed != Hit.None) {
                    haptic(VibrationEffect.EFFECT_CLICK)
                    when (pressed) {
                        Hit.Play -> np.playPause()
                        Hit.Prev -> np.previous()
                        Hit.Next -> np.next()
                        Hit.Add -> { np.openApp(); close(silent = true) }
                        else -> {}
                    }
                    pressed = Hit.None
                } else if (!inCard) close()
                // Kartın boş yerine dokunmak bir şey yapmaz
            }
            MotionEvent.ACTION_CANCEL -> { pressed = Hit.None; scrub = null; holeGesture = false; handler.removeCallbacks(longPressApp) }
        }
        return true
    }
}
