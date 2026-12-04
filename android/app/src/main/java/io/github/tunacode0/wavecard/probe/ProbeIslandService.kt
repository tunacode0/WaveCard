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
    /** Açılıştaki beyaz ışık dalgası: tüm pencerelerimizin ALTINDA */
    private var wash: io.github.tunacode0.wavecard.island.WashView? = null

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
        // Işık penceresi ÖNCE eklenir: sonra eklenen ada, hap ve hap kartı hep onun üstünde kalır
        runCatching {
            val wv = io.github.tunacode0.wavecard.island.WashView(this)
            val wp = io.github.tunacode0.wavecard.island.WashView.params(this)
            w.addView(wv, wp)
            wv.attach(w, wp)
            wash = wv
        }
        val v = IslandView(this, onOpenChange = { open -> place(open) })
        v.onWash = { x, y, el, fade -> wash?.setWave(x, y, el, fade) }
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
            ProbeState.islandInfo.value = "ready"
        } catch (e: Throwable) {
            ProbeState.islandInfo.value = "error:${e.message}"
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
        lockPill = io.github.tunacode0.wavecard.island.LockPillController(this,
            openIsland = { from, art, bottom, link, done -> openPillCard(from, art, bottom, link, done) },
            onLockScreen = { lockScreen -> setIslandLockedOut(lockScreen) },
        ).also { it.start() }
        ProbeState.log("Hazır (${ProbeState.islandInfo.value}) · delik merkez (${hole.cx.toInt()}, ${hole.cy.toInt()}) r=${hole.r.toInt()}")
    }

    /**
     * Kilit ekranı hapından açılan kart: KENDİ penceresinde, en baştan hapın olduğu yerde eklenir.
     * (Kamera adasının penceresini taşımak, taşınma bitene kadar ilk kareleri ekranın üstünde gösteriyordu.)
     */
    private fun openPillCard(
        from: RectF, art: RectF, bottom: Int, link: io.github.tunacode0.wavecard.island.PillLink, done: () -> Unit,
    ): ((Boolean) -> Unit)? {
        val w = wm ?: run { done(); return null }
        var card: IslandView? = null
        val v = IslandView(this, onOpenChange = { open ->
            if (!open) { card?.let { it.release(); runCatching { w.removeView(it) } }; card = null; done() }
        }, registerHooks = false)
        card = v
        v.onCovered = { link.covered(it) }
        v.pillLink = link
        v.onWash = { x, y, el, fade -> wash?.setWave(x, y, el, fade) }
        v.onScrim = { wash?.setScrim(it) }
        v.setHole(HoleConfig.current(this), preview = false)
        v.prepareFrom(from, art, bottom)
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
            v.openFrom(from, art, bottom, onClosed = {})
            return { animated -> if (animated) v.close(silent = true) else v.dismissNow() }
        } catch (e: Throwable) {
            ProbeState.log("Hap kartı açılamadı: ${e.message}")
            card = null; done()
            return null
        }
    }

    /**
     * Kilit ekranında giriş hapın: kamera deliği adası dokunulmaz olur (dokunuşlar sisteme geçer, o köşeden bildirim
     * paneli de çekilebilir). Açıksa kapanır. Hap ayarı kapalıysa ada kilit ekranında da çalışır.
     */
    private var islandLockedOut = false
    private fun setIslandLockedOut(out: Boolean) {
        if (islandLockedOut == out) return
        islandLockedOut = out
        val v = view ?: return
        val p = params ?: return
        if (out && v.isOpen) v.close(silent = true)
        p.flags = if (out) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        try { wm?.updateViewLayout(v, p) } catch (_: Throwable) {}
        ProbeState.log(if (out) "Kilit ekranı: kamera adası kapalı (giriş hap)" else "Kamera adası etkin")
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

    /** Yalnızca "pencere değişti" olayının paket adı kullanılır (ekran içeriği okunmaz): kilit ekranının üstünde uygulama var mı */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lockPill?.onWindowChanged(event.packageName?.toString())
        }
    }
    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        ProbeState.islandConnected.value = false
        ProbeState.islandInfo.value = "off"
        HoleConfig.prefs(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        lockPill?.stop(); lockPill = null
        view?.let { v -> v.release(); try { wm?.removeView(v) } catch (_: Throwable) {} }
        view = null
        wash?.let { runCatching { wm?.removeView(it) } }
        wash = null
        return super.onUnbind(intent)
    }
}


/** Kahraman kapağın gölgesi: (genişleme dp, saydamlık) */
private val HERO_SHADOW = listOf(10f to 10, 6f to 18, 3f to 28)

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

private fun easeOutCubic(x: Double) = 1 - (1 - x.coerceIn(0.0, 1.0)).let { it * it * it }
private fun easeInCubic(x: Double) = x.coerceIn(0.0, 1.0).let { it * it * it }
private fun smoothstep(x: Double) = x.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }
/** Kritik sönümlü yay: sekmeden, yavaşlayarak oturur (Apple kamera açılışındaki gibi) */
private fun settle(t: Double, response: Double) = spring(t, response, 1.0)

/**
 * Sıvı şekil: üst kenara bağlıyken ([fillet] > 0) köşelerde dışa doğru içbükey kavisler — çerçeve ekrana taşmış gibi;
 * koptuktan sonra ([topR] > 0) dört köşesi yuvarlak kart. Köşeler kübik eğriyle (Apple'ın "sürekli" köşelerine yakın).
 */
private fun buildShape(p: Path, r: RectF, topR: Float, bottomR: Float, fillet: Float) {
    val k = 0.55f   // yuvarlak köşe yaklaşığı
    val rb = minOf(bottomR, r.width() / 2, r.height() / 2)
    val rt = minOf(topR, r.width() / 2, r.height() / 2)
    p.reset()
    if (fillet > 0.5f) {
        p.moveTo(r.left - fillet, r.top)
        p.cubicTo(r.left - fillet * (1 - k), r.top, r.left, r.top + fillet * (1 - k), r.left, r.top + fillet)
    } else {
        p.moveTo(r.left, r.top + rt)
    }
    p.lineTo(r.left, r.bottom - rb)
    p.cubicTo(r.left, r.bottom - rb * (1 - k), r.left + rb * (1 - k), r.bottom, r.left + rb, r.bottom)
    p.lineTo(r.right - rb, r.bottom)
    p.cubicTo(r.right - rb * (1 - k), r.bottom, r.right, r.bottom - rb * (1 - k), r.right, r.bottom - rb)
    if (fillet > 0.5f) {
        p.lineTo(r.right, r.top + fillet)
        p.cubicTo(r.right, r.top + fillet * (1 - k), r.right + fillet * (1 - k), r.top, r.right + fillet, r.top)
        p.lineTo(r.right + fillet, r.top - 2f); p.lineTo(r.left - fillet, r.top - 2f)
    } else {
        p.lineTo(r.right, r.top + rt)
        p.cubicTo(r.right, r.top + rt * (1 - k), r.right - rt * (1 - k), r.top, r.right - rt, r.top)
        p.lineTo(r.left + rt, r.top)
        p.cubicTo(r.left + rt * (1 - k), r.top, r.left, r.top + rt * (1 - k), r.left, r.top + rt)
    }
    p.close()
}

/**
 * Kilit hapından açılan kart — Apple'ın yayı (SwiftUI Spring(duration:bounce:), WWDC23 "Animate with springs" /
 * "Explore SwiftUI animation"): açılış, Dynamic Island'ın "bilinçli esnekliği" için çok hafif sekmeli (~%1,5 taşma);
 * kapanış sıçramasız ve daha kısa ("insanları bekletme" — HIG Motion).
 */
private const val PILL_OPEN_D = 0.50
private const val PILL_OPEN_BOUNCE = 0.20
private const val PILL_CLOSE_D = 0.40

/**
 * Apple yayının hedefe göre sapması: ω = 2π/duration, sönüm oranı ζ = 1 − bounce (kütle 1, sertlik ω², sönüm 2ζω).
 * [y0] başlangıç sapması, [v0] başlangıç hızı (birim/sn): yarıda kesilen animasyon hızını koruyarak yeni hedefe döner.
 */
private fun appleSpring(t: Double, y0: Double, v0: Double, duration: Double, bounce: Double): Double {
    if (t <= 0) return y0
    val w = 2 * PI / duration
    val z = (1 - bounce).coerceIn(0.0, 1.0)
    return if (z >= 0.9999) exp(-w * t) * (y0 + (v0 + w * y0) * t)
    else {
        val wd = w * sqrt(1 - z * z)
        exp(-z * w * t) * (y0 * cos(wd * t) + (v0 + z * w * y0) / wd * sin(wd * t))
    }
}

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
    /** Kartın çevresindeki pencere payı: gölge ve hareket bulanıklığı kenarda kesilmesin */
    private val margin = (24 * d).toInt()

    private var winX = 0; private var winY = 0
    fun windowOrigin(x: Int, y: Int) { winX = x; winY = y; invalidate() }

    private enum class Phase { Hidden, Opening, Open, Closing }
    private var phase = Phase.Hidden
    val isOpen get() = phase == Phase.Opening || phase == Phase.Open
    private var phaseStart = 0.0
    private var closeFrom = 1.0
    private var closeA0 = 1.0
    private var closeB0 = 1.0
    private val shapePath = Path()
    /**
     * Açılıştaki beyaz ışık dalgası: (çıkış noktası x, y — ekran; açılışın başından beri sn; sönme 0…1).
     * Dalga ayrı, tam ekran bir pencerede, kartın altında çizilir.
     */
    var onWash: ((Float, Float, Float, Float) -> Unit)? = null
    /** Kapanış açılışı yarıda keserse dalga kaldığı yerden yayılmayı sürdürüp hızla söner */
    private var waveEl = 0.0
    /** Geliştirme dökümü: dalga ayrı pencere yerine karenin kendisine çizilir */
    private var dumping = false
    private var lastCloseEl = 0.0
    private val dumpWave by lazy { io.github.tunacode0.wavecard.island.WashView.Wave() }

    /**
     * Kartın ölçeği: çıktığı yerin (kamera deliği ya da kilit ekranı hapı) içine sığan küçük dikdörtgenden
     * (oran korunur) tam boyuta
     */
    private fun cardScaleAt(cc: Double): Float {
        val inside = morphFrom?.let { it.height() * 0.62f } ?: (2 * hole.r * 0.85f)
        val s0 = minOf(inside / cardRect.width(), inside / cardRect.height())
        return (s0 + (1 - s0) * cc).toFloat()
    }
    /** Kartın çıktığı nokta: hapın ortası ya da kamera deliğinin merkezi */
    private fun originX() = morphFrom?.centerX() ?: hole.cx
    private fun originY() = morphFrom?.centerY() ?: hole.cy
    /** Işık dalgası: haptan açılırken basılan kapaktan, kamerada delikten yayılır */
    private fun waveX() = heroFrom?.centerX() ?: originX()
    private fun waveY() = heroFrom?.centerY() ?: originY()

    /** Kilit hapı modunda kart hapı tamamen örttü (true) / yeniden açtı (false): hap arkada çizmeyi duraklatır */
    var onCovered: ((Boolean) -> Unit)? = null
    private var covered = false
    private fun setCovered(b: Boolean) { if (covered != b) { covered = b; onCovered?.invoke(b) } }

    private data class Stage(val a: Double, val b: Double, val c: Double)

    /** Açılış zaman çizelgesi (kamera deliği ve kilit hapı aynı: sönümlü yay, sekme yok) */
    private fun openingStage(el: Double): Stage = Stage(1.0, 1.0, settle(el - 0.02, 0.44))

    /** Kapanış: içerik söner → şekil kenara geri döner (sönümlü) → boyun → çıkıntı kenara çekilir. Bitince null. */
    /** İçeriğin bulanıktan nete gelişi için ayrı çizim düğümü (Android 10+) */
    private val contentNode: android.graphics.RenderNode? =
        if (Build.VERSION.SDK_INT >= 29) android.graphics.RenderNode("wcContent") else null

    /** Kapanış başlarken kartın hızı (hap kartı: yarıda kesilen açılışın hızı korunur) */
    private var closeV0 = 0.0
    private fun pillOpenCc(el: Double) = 1 + appleSpring(el - 0.02, -1.0, 0.0, PILL_OPEN_D, PILL_OPEN_BOUNCE)
    private fun pillCloseCc(el: Double): Double? {
        val x = appleSpring(el, closeFrom, closeV0, PILL_CLOSE_D, 0.0)
        return if ((el > 0.08 && x < 0.012) || el > 0.8) null else x.coerceAtLeast(0.0)
    }

    /** Kartın o anki açıklığı: 0 kaynağın içinde … 1 yerinde (hap kartında esneme ile çok az aşabilir); kapanış bitti → null */
    private fun ccAt(el: Double): Double? {
        val pill = morphFrom != null
        return if (phase == Phase.Closing) { if (pill) pillCloseCc(el) else closingStage(el)?.c }
        else { if (pill) pillOpenCc(el) else openingStage(el).c }
    }

    private fun closingStage(el: Double): Stage? {
        val cc = closeFrom * (1 - settle(el - 0.05, 0.30))
        return if (el > 0.42) null else Stage(1.0, 1.0, cc)
    }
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
            ProbeState.animDump = { pill -> post { dumpAnimation(pill) } }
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
            updateMotionBlur(t)
            invalidate()
        }
    }

    private var blurOn = false

    /**
     * Hareket bulanıklığı: kart hızlı büyürken hızı oranında bulanık, yavaşlarken netleşir. Yatay/dikey ayrı (gidiş yönüne göre).
     * Android 12+'nın yerleşik bulanıklığı; yavaş telefonlarda kapalı (FramePacer).
     */
    private fun updateMotionBlur(t: Double) {
        if (Build.VERSION.SDK_INT < 31) return
        val animating = phase == Phase.Opening || phase == Phase.Closing
        if (!animating || FramePacer.deviceSlow) {
            if (blurOn) { setRenderEffect(null); blurOn = false }
            return
        }
        val scale = ProbeState.animScale
        val el = (t - phaseStart) / scale
        val dt = 0.008
        fun c(e: Double): Double = ccAt(e) ?: 0.0
        val dc = kotlin.math.abs(c(el) - c(el - dt)) / dt / scale   // 1/sn (gerçek zaman)
        val sx = kotlin.math.abs(cardRect.exactCenterX() - originX()) + cardRect.width() / 2f
        val sy = kotlin.math.abs(cardRect.exactCenterY() - originY()) + cardRect.height() / 2f
        val shutter = 1f / 180f
        val maxR = 12 * d
        val rx = (dc.toFloat() * sx * shutter).coerceIn(0f, maxR)
        val ry = (dc.toFloat() * sy * shutter).coerceIn(0f, maxR)
        if (rx + ry > 0.8f) {
            setRenderEffect(android.graphics.RenderEffect.createBlurEffect(maxOf(rx, 0.01f), maxOf(ry, 0.01f), android.graphics.Shader.TileMode.DECAL))
            blurOn = true
        } else if (blurOn) { setRenderEffect(null); blurOn = false }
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

    /** Pencere yeni yerine taşınana kadar çizme (yoksa ilk kareler eski yerde — ekranın üstünde — görünür) */
    private var waitingForWindow = false
    private var waitSince = 0.0
    private val loc = IntArray(2)

    /** Kilit ekranı hapından açılırken hapın ekrandaki yeri (kart onun ortasından çıkar, alt kenarına yaslanır) */
    private var morphFrom: RectF? = null
    /** Hapın kapağının ekrandaki yeri: kahraman kapak buradan kalkar, kapanışta buraya döner */
    private var heroFrom: RectF? = null
    /** Hap koreografisi: kapak kalktı/kondu, hap geri çekilme derinliği */
    var pillLink: io.github.tunacode0.wavecard.island.PillLink? = null
    /** Haptan açılan kartta arka planın kararması/bulanıklaşması (0…1) */
    var onScrim: ((Float) -> Unit)? = null
    private val heroPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val heroShadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val heroM = android.graphics.Matrix()
    private var heroBmp: android.graphics.Bitmap? = null
    private var heroShader: android.graphics.BitmapShader? = null
    private val heroRect = RectF()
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
        // Kart kameranın ALTINDA durur (kamerayla birleşik değil); pencere, kartın kameradan çıkışı için en üstten başlar
        val top = (hole.cy + hole.r + 10 * d).toInt()
        cardRect = Rect(left, top, left + w, top + h)
        windowRect = Rect(maxOf(0, left - margin), 0, minOf(screenW, left + w + margin), top + h + margin)
        renderer.avoid = null   // kamera kartın üstünde: üst satır normal yerinde
    }

    /** Kilit ekranı hapından aç: [from] hapın ekrandaki yeri, kart hapın altına ([bottom]) yaslanır */
    fun openFrom(from: RectF, art: RectF, bottom: Int, onClosed: () -> Unit) {
        if (isOpen) return
        prepareFrom(from, art, bottom)
        onClosedOnce = onClosed
        openInternal()
    }

    /** Hap modu için yerleşimi önceden hesapla: pencere en baştan doğru yerde eklenebilsin */
    fun prepareFrom(from: RectF, art: RectF, bottom: Int) {
        morphFrom = from; heroFrom = art; anchorBottom = bottom
        val id = ProbeState.demoTheme ?: prefs.getString("theme", ThemeSpec.waveCard.id)
        layoutFor(ThemeSpec.all(context).firstOrNull { it.id == id } ?: ThemeSpec.waveCard)
    }

    fun open() {
        if (isOpen) return
        morphFrom = null; heroFrom = null; anchorBottom = null; onClosedOnce = null
        openInternal()
    }

    private fun openInternal() {
        val id = ProbeState.demoTheme ?: prefs.getString("theme", ThemeSpec.waveCard.id)
        layoutFor(ThemeSpec.all(context).firstOrNull { it.id == id } ?: ThemeSpec.waveCard)
        haptic(VibrationEffect.EFFECT_HEAVY_CLICK)
        val t = now()
        np.refresh(t)
        np.relocalize()
        engine.snapColors(np.palette)
        engine.beginReveal(t)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) spectrum.startAsync()
        phase = Phase.Opening; phaseStart = t
        previewUntil = 0.0
        // Kapak haptan kalkar (kahraman olarak karta uçacak)
        if (morphFrom != null && heroFrom != null) pillLink?.artLifted(true)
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
        // Açılış yarıda kesildiyse kapanış o andaki şekilden başlasın; hap kartında o anki HIZ da korunur
        // (Apple yayları kesilince hızı koruyarak yeni hedefe döner — durup geri dönmez)
        val el0 = (now() - phaseStart) / ProbeState.animScale
        if (morphFrom != null) {
            if (phase == Phase.Opening) {
                val dt = 0.004
                closeFrom = pillOpenCc(el0); closeV0 = (pillOpenCc(el0) - pillOpenCc(el0 - dt)) / dt
            } else { closeFrom = 1.0; closeV0 = 0.0 }
            closeA0 = 1.0; closeB0 = 1.0
        } else {
            val s0 = if (phase == Phase.Opening) openingStage(el0) else Stage(1.0, 1.0, 1.0)
            closeA0 = s0.a; closeB0 = s0.b; closeFrom = s0.c; closeV0 = 0.0
        }
        waveEl = (now() - phaseStart) / ProbeState.animScale
        phase = Phase.Closing; phaseStart = now()
        setCovered(false)
        pressed = Hit.None; scrub = null; holeGesture = false
        handler.removeCallbacks(autoClose); handler.removeCallbacks(longPressApp)
        if (!silent) haptic(VibrationEffect.EFFECT_TICK)
    }

    /**
     * Geliştirme: açılış ve kapanışın belirli anlarını (ms) pencere boyutunda PNG'ye çizer
     * (Android/data/<paket>/files/anim/). Pencereye, zamanlayıcılara ve izinlere dokunmaz.
     */
    private fun dumpAnimation(pill: Boolean) {
        val dir = java.io.File(context.getExternalFilesDir(null), "anim").apply { mkdirs() }
        val keep = Triple(phase, phaseStart, waitingForWindow)
        val keepWin = winX to winY
        val id = ProbeState.demoTheme ?: prefs.getString("theme", ThemeSpec.waveCard.id)
        val spec = ThemeSpec.all(context).firstOrNull { it.id == id } ?: ThemeSpec.waveCard
        val dm = resources.displayMetrics
        if (pill) {
            val w = dm.widthPixels * 0.62f; val h = 62 * d
            val l = (dm.widthPixels - w) / 2; val b = dm.heightPixels - 14 * d
            morphFrom = RectF(l, b - h, l + w, b); anchorBottom = b.toInt()
            heroFrom = RectF(l + 7 * d, b - h + 7 * d, l + 7 * d + (h - 14 * d), b - 7 * d)
        } else { morphFrom = null; heroFrom = null; anchorBottom = null }
        layoutFor(spec)
        val t0 = now()
        np.refresh(t0); engine.snapColors(np.palette); engine.beginReveal(t0)
        winX = windowRect.left; winY = windowRect.top
        // Tam ekran kare: kilit ekranına benzer koyu arka plan + ışık dalgası (kendi penceresindeki gibi, kartın altında) + kart
        val sw = dm.widthPixels; val shh = dm.heightPixels
        val bg = Paint().apply {
            shader = android.graphics.LinearGradient(0f, 0f, sw * 0.4f, shh.toFloat(),
                intArrayOf(Color.rgb(28, 30, 46), Color.rgb(52, 38, 70), Color.rgb(16, 18, 26)), null, android.graphics.Shader.TileMode.CLAMP)
        }
        val pillRef = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 92, 60) }
        fun shot(name: String, waveEl: Float) {
            val bmp = android.graphics.Bitmap.createBitmap(sw, shh, android.graphics.Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp); cv.drawRect(0f, 0f, sw.toFloat(), shh.toFloat(), bg)
            // Haptan açılan kartta arka plan kararır (gerçekte bulanıklık da var — dökümde gösterilemez)
            if (morphFrom != null) ccAt(if (waveEl >= 0f) waveEl.toDouble() else lastCloseEl)?.let { k ->
                cv.drawColor(Color.argb((0.34f * k.coerceIn(0.0, 1.0).toFloat() * 255).toInt(), 0, 0, 0))
            }
            dumpWave.draw(cv, waveX(), waveY(), waveEl, 1f, sw.toFloat(), shh.toFloat())
            // Hap modunda: hap (yer tutucu) dalganın üstünde — kartın onun içinden çıkıp önüne geçtiği görülsün
            morphFrom?.let { m -> cv.drawRoundRect(m, m.height() / 2, m.height() / 2, pillRef) }
            cv.translate(windowRect.left.toFloat(), windowRect.top.toFloat())
            onDraw(cv)
            java.io.File(dir, name).outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        val prefix = if (pill) "pill" else "cam"
        waitingForWindow = false
        dumping = true
        for (ms in intArrayOf(0, 20, 40, 70, 100, 130, 160, 200, 250, 300, 380, 480, 650, 800)) {
            phase = Phase.Opening; phaseStart = now() - ms / 1000.0 * ProbeState.animScale
            shot("${prefix}_open_%03d.png".format(ms), ms / 1000f)
        }
        closeFrom = 1.0; closeA0 = 1.0; closeB0 = 1.0; closeV0 = 0.0; waveEl = 5.0
        for (ms in intArrayOf(0, 60, 120, 200, 300, 360, 400, 440)) {
            phase = Phase.Closing; phaseStart = now() - ms / 1000.0 * ProbeState.animScale
            lastCloseEl = ms / 1000.0
            if (ccAt(ms / 1000.0) != null) shot("${prefix}_close_%03d.png".format(ms), -1f)
        }
        if (pill) {
            // Hap kartı: açılış eğrisi + açılış 150 ms'de kesilip kapanınca (hız korunur) — sayısal iz ve kareler
            val sb = StringBuilder("el_ms\tacilis\n")
            for (ms in 0..900 step 20) { phase = Phase.Opening; sb.append("$ms\t${"%.4f".format(ccAt(ms / 1000.0))}\n") }
            phase = Phase.Opening
            val dt = 0.004
            closeFrom = pillOpenCc(0.15); closeV0 = (pillOpenCc(0.15) - pillOpenCc(0.15 - dt)) / dt
            sb.append("\nkesilme: 150 ms, cc=${"%.4f".format(closeFrom)}, hiz=${"%.3f".format(closeV0)}/sn\nel_ms\tkapanis\n")
            for (ms in 0..600 step 20) { phase = Phase.Closing; sb.append("${150 + ms}\t${ccAt(ms / 1000.0)?.let { "%.4f".format(it) } ?: "bitti"}\n") }
            java.io.File(dir, "pill_trace.txt").writeText(sb.toString())
            for (ms in intArrayOf(0, 40, 80, 140, 220)) {
                phase = Phase.Closing; phaseStart = now() - ms / 1000.0 * ProbeState.animScale
                lastCloseEl = ms / 1000.0
                if (ccAt(ms / 1000.0) != null) shot("pill_interrupt_%03d.png".format(ms), -1f)
            }
            closeV0 = 0.0
        }
        dumping = false
        phase = keep.first; phaseStart = keep.second; waitingForWindow = keep.third
        winX = keepWin.first; winY = keepWin.second
        morphFrom = null; heroFrom = null; anchorBottom = null
        ProbeState.log("Animasyon kareleri: ${dir.absolutePath}")
    }

    /** Animasyonsuz hemen kapat (ör. kilit ekranının üstüne kamera geldi) */
    fun dismissNow() { if (phase != Phase.Hidden) finishClose() }

    private fun finishClose() {
        if (blurOn && Build.VERSION.SDK_INT >= 31) { setRenderEffect(null); blurOn = false }
        keepScreenOn = false
        setCovered(false)
        onWash?.invoke(0f, 0f, -1f, 0f)
        onScrim?.invoke(0f)
        pillLink?.depth(0f); pillLink?.artLifted(false)
        renderer.hideArt = false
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
        val el = (t - phaseStart) / ProbeState.animScale
        val pill = morphFrom != null
        // Apple Camera Control → kamera açılışı (kare kare incelendi):
        //  a: kenardan siyah çıkıntı (0–70 ms) · b: kenara kavisli boyunla bağlı büyüme (50–150 ms)
        //  c: kopup karta açılma, sönümlü yay — sekme yok (~400 ms) · içerik %45'ten sonra siyahtan belirir
        val cc: Double = when (phase) {
            Phase.Opening -> (ccAt(el) ?: 1.0).also { if (el > (if (pill) 0.95 else 0.85)) { phase = Phase.Open; setCovered(true) } }
            Phase.Closing -> ccAt(el) ?: run { finishClose(); return }
            else -> 1.0
        }
        // Beyaz ışık: kart büyümeye başladığı an çıktığı noktadan ekrana yayılan, yayıldıkça sönen yumuşak bir dalga.
        // Yalnızca açılışta (kapanış açılışı yarıda keserse dalga hızla söner)
        val closingNow = phase == Phase.Closing
        val wEl = (if (closingNow) waveEl + el else el).toFloat()
        val wFade = if (closingNow) (1 - smoothstep(el / 0.12)).toFloat() else 1f
        if (!dumping) onWash?.invoke(waveX(), waveY(), wEl, wFade)   // dökümde dalgayı tam ekran karesi çizer
        // Haptan açılan kart: hap geri çekilir, arka plan kararıp bulanıklaşır (kartın açıklığıyla birlikte)
        if (pill && !dumping) {
            val k = cc.coerceIn(0.0, 1.0).toFloat()
            pillLink?.depth(k); onScrim?.invoke(k)
        }
        if (phase == Phase.Closing) {
            val fade = (1 - el / 0.12).coerceIn(0.0, 1.0).toFloat()
            for (i in appear.indices) appear[i] = min(appear[i], fade)
        } else {
            for (i in 0..2) appear[i] = smoothstep((cc - 0.55 - 0.05 * i) / 0.3).toFloat()
        }

        val f = cardRect.width() / renderer.baseW
        val bigR = (renderer.spec.cornerRadius * f).toFloat()
        fun lerp(a: Float, b: Float, k: Double) = (a + (b - a) * k).toFloat()
        // Kart kendi oranında küçücük bir dikdörtgen olarak çıktığı yerin İÇİNDEN doğar — kamera deliği ya da
        // kilit ekranı hapının ortası — ve oranı hiç bozulmadan büyüyerek yerine gider (hapta: hapın önüne geçer).
        // Kapanırken aynı yoldan geri girer.
        val sc = cardScaleAt(cc)
        val cx = lerp(originX(), cardRect.exactCenterX(), cc)
        val cy = lerp(originY(), cardRect.exactCenterY(), cc)
        val sw = cardRect.width() * sc; val shh = cardRect.height() * sc
        shapeRect.set(cx - sw / 2 - winX, cy - shh / 2 - winY, cx + sw / 2 - winX, cy + shh / 2 - winY)
        val shapeR = bigR * sc   // şeklin o anki köşe yarıçapı
        buildShape(shapePath, shapeRect, shapeR, shapeR, 0f)
        val det = cc
        // Kahraman kapak: kart henüz görünmeyecek kadar küçükken de çizilir (kapak haptan kalktığı an kaybolmasın)
        val heroOn = pill && heroFrom != null && phase != Phase.Open
        if (shapeRect.width() < 2 || shapeRect.height() < 1) {
            if (heroOn) drawHero(c, cc, el, shapeRect.left, shapeRect.top, f * sc)
            return
        }
        // Hapta küçücükken renkli bir nokta gibi birden belirmesin / kaybolmasın: ilk ve son anlarda yumuşakça
        val fadeA = if (pill) smoothstep(cc / 0.10).toFloat() else 1f
        if (fadeA < 0.01f) {
            if (heroOn) drawHero(c, cc, el, shapeRect.left, shapeRect.top, f * sc)
            return
        }
        val faded = fadeA < 0.99f
        if (faded) c.saveLayerAlpha(shapeRect.left - 24 * d, shapeRect.top - 24 * d, shapeRect.right + 24 * d,
            shapeRect.bottom + 30 * d, (fadeA * 255).toInt())
        val radius = shapeR   // gölge şeklin o anki köşesine uysun

        val sh = det.toFloat().coerceIn(0f, 1f) * renderer.spec.shadow.toFloat()
        if (sh > 0.02f && !io.github.tunacode0.wavecard.core.Perf.off(io.github.tunacode0.wavecard.core.Perf.SHADOW)) {
            for ((grow, a) in SHADOW_STEPS) {
                shadowPaint.color = Color.argb((a * sh).toInt(), 0, 0, 0)
                shadowRect.set(shapeRect.left - grow * d, shapeRect.top - grow * d + 6 * d, shapeRect.right + grow * d, shapeRect.bottom + grow * d + 6 * d)
                c.drawRoundRect(shadowRect, radius + grow * d, radius + grow * d, shadowPaint)
            }
        }
        c.drawPath(shapePath, black)

        // Kamera adası: siyah delikten çıkar → arka plan sonradan belirir. Haptan çıkan kart baştan temalı:
        // arka plan küçükken de görünür (kapanırken siyaha dönmeden hapın içine geri girsin)
        // Apple'da şekil büyürken ~200 ms simsiyah kalır; görüntü ancak şekil neredeyse tam boyuttayken (~%78 → %98)
        // düşük kontrastla siyahtan belirir. Haptan çıkan kartın arka planı baştan görünür, yazılar aynı anda gelir
        val body = if (pill) smoothstep((cc - 0.55) / 0.35) else smoothstep((cc - 0.78) / 0.20)
        val cardSc = sc
        val contentLeft = shapeRect.left
        val contentTop = shapeRect.top
        if (pill && body < 0.995) {
            // Haptan çıkan kart baştan temalı (siyah bir delikten çıkmıyor): arka planı küçükken de görünür,
            // yazılar ve dalgalar sonradan belirir
            c.save(); c.clipPath(shapePath)
            c.translate(shapeRect.left, shapeRect.top)
            c.scale(f * cardSc, f * cardSc)
            renderer.drawThemeBackground(c, np, t, renderer.baseW, renderer.baseH)
            c.restore()
        }
        renderer.hideArt = heroOn
        renderer.heroGlow = smoothstep((cc - 0.75) / 0.25).toFloat()
        val node = contentNode
        if (body > 0 && pill && body < 0.995 && node != null && Build.VERSION.SDK_INT >= 31 && c.isHardwareAccelerated &&
            !FramePacer.deviceSlow && width > 0 && height > 0) {
            // Apple'ın blurReplace geçişi: içerik saydam ve bulanıktan nete gelir (kapanırken tersi); ölçeği kap taşır
            node.setPosition(0, 0, width, height)
            val rc = node.beginRecording(width, height)
            rc.translate(contentLeft, contentTop)
            rc.scale(f * cardSc, f * cardSc)
            renderer.draw(rc, np, t, appear, pressed, scrub)
            node.endRecording()
            val br = ((1 - body) * 12 * d).toFloat()
            node.setRenderEffect(if (br > 0.5f) android.graphics.RenderEffect.createBlurEffect(br, br, android.graphics.Shader.TileMode.DECAL) else null)
            node.setAlpha(body.toFloat())
            c.save(); c.clipPath(shapePath); c.drawRenderNode(node); c.restore()
        } else if (body > 0) {
            val settled = phase == Phase.Open
            c.save()
            if (!settled) c.clipPath(shapePath)
            if (body < 0.995) c.saveLayerAlpha(shapeRect, (body * 255).toInt())
            c.translate(contentLeft, contentTop)
            c.scale(f * cardSc, f * cardSc)
            renderer.draw(c, np, t, appear, pressed, scrub)
            if (body < 0.995) c.restore()
            c.restore()
        }
        if (faded) c.restore()
        if (heroOn) drawHero(c, cc, el, contentLeft, contentTop, f * cardSc)
    }

    /**
     * Kahraman kapak (Apple Music'te mini oynatıcının kapağının büyük oynatıcıya uçması gibi): hapın yuvarlak kapağı
     * haptan kalkar, yolun ortasında hafifçe büyüyüp gölgelenir ve uçarken yuvarlaktan yuvarlatılmış kareye dönüşerek
     * kartın kapak yerine oturur (hedef kartla birlikte hareket eder, aynı yayı izler). One UI düzeninde kapak kartın
     * arka planına karışarak kaybolur. Kapanışta aynı yoldan hapın boş yuvasına geri konar.
     */
    private fun drawHero(c: Canvas, cc: Double, el: Double, contentLeft: Float, contentTop: Float, k: Float) {
        val src = heroFrom ?: return
        val base = renderer.heroArtRect()
        val sx0 = src.left - winX; val sy0 = src.top - winY; val ss = src.width()
        val ts: Float; val tl: Float; val tt: Float; val tr: Float
        if (base != null) {
            val pulse = renderer.artPulse()
            ts = base.width() * k * pulse
            tl = contentLeft + base.centerX() * k - ts / 2; tt = contentTop + base.centerY() * k - ts / 2
            tr = renderer.heroArtRadius * k * pulse
        } else {
            ts = shapeRect.height() * 0.78f
            tl = shapeRect.centerX() - ts / 2; tt = shapeRect.centerY() - ts / 2; tr = ts * 0.12f
        }
        val p = cc.toFloat()
        val alpha = if (base != null) 1f else (1 - smoothstep((cc - 0.35) / 0.5)).toFloat()
        if (alpha < 0.01f) return
        // Kalkış: yolun ortasında hafifçe büyür; basılı tutmadaki çöküşten (%11) yayla açılarak başlar
        val arc = sin(PI * cc.coerceIn(0.0, 1.0)).toFloat()
        val squish = if (phase == Phase.Closing) 1f else 1 - 0.11f * (1 - smoothstep(el / 0.12)).toFloat()
        val g = (1 + 0.08f * arc) * squish
        val size0 = ss + (ts - ss) * p
        val cxh = sx0 + ss / 2 + (tl + ts / 2 - sx0 - ss / 2) * p
        val cyh = sy0 + ss / 2 + (tt + ts / 2 - sy0 - ss / 2) * p
        val size = size0 * g
        val r = (ss / 2 + (tr - ss / 2) * p) * g
        heroRect.set(cxh - size / 2, cyh - size / 2, cxh + size / 2, cyh + size / 2)
        // Gölge: havadayken derinleşir
        if (arc > 0.02f) for ((grow, a) in HERO_SHADOW) {
            heroShadow.color = Color.argb((a * arc * alpha).toInt(), 0, 0, 0)
            val gd = grow * d
            shadowRect.set(heroRect.left - gd, heroRect.top - gd + 5 * d * arc, heroRect.right + gd, heroRect.bottom + gd + 5 * d * arc)
            c.drawRoundRect(shadowRect, r + gd, r + gd, heroShadow)
        }
        val art = np.artwork
        if (art != null) {
            if (art !== heroBmp) { heroBmp = art; heroShader = android.graphics.BitmapShader(art, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP) }
            val sc = maxOf(heroRect.width() / art.width, heroRect.height() / art.height)
            heroM.setScale(sc, sc)
            heroM.postTranslate(heroRect.centerX() - art.width * sc / 2, heroRect.centerY() - art.height * sc / 2)
            heroShader!!.setLocalMatrix(heroM)
            heroPaint.shader = heroShader
        } else {
            val pal = np.palette
            heroPaint.shader = android.graphics.LinearGradient(heroRect.left, heroRect.top, heroRect.right, heroRect.bottom,
                pal[0].argb(), pal[2].argb(), android.graphics.Shader.TileMode.CLAMP)
        }
        heroPaint.alpha = (alpha * 255).toInt()
        c.drawRoundRect(heroRect, r, r, heroPaint)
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
