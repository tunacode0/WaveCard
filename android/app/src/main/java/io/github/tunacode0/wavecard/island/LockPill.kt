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
import android.os.Build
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
/** Haptan açılan kartın hapla konuşması (koreografi) */
interface PillLink {
    /** Kart hapı tamamen örttü / yeniden açtı: hap arkada çizmeyi duraklatır */
    fun covered(b: Boolean)
    /** Kapak haptan kalktı (karta uçuyor) / yuvasına geri kondu */
    fun artLifted(b: Boolean)
    /** Kart öne çıkarken hap geri çekilir: 0 normal … 1 tamamen geride (biraz küçük, karanlık) */
    fun depth(k: Float)
}

/**
 * openIsland(hapın ekrandaki yeri, kapağın ekrandaki yeri, kartın alt kenarı, hapla bağlantı, kapanınca çağrılacak).
 * Kart hapın İÇİNDEN çıkıp önüne geçer, kapak haptan kalkıp kartın kapak yerine uçar; hap arkada geri çekilir.
 * Kartı kapatan işlevi döndürür (true: animasyonla hapın içine geri girer · false: hemen kaldırılır).
 */
typealias OpenFromPill = (RectF, RectF, Int, PillLink, () -> Unit) -> ((Boolean) -> Unit)?

/**
 * [onLockScreen]: kilit ekranı hapın mı (kilitli ve hap ayarı açık) — kamera deliği adası o sırada devre dışı kalır,
 * kilit ekranının girişi hap olur.
 */
class LockPillController(
    private val context: Context,
    private val openIsland: OpenFromPill,
    private val onLockScreen: (Boolean) -> Unit = {},
) {
    companion object { const val PREF = "lock_pill" }
    /** Kilit ekranının üstünde bir uygulama var (kilit ekranı kamerası, gelen arama…): hap gizlenir */
    private var occluded = false
    private var lockScreenState: Boolean? = null
    /** Ana ekran uygulaması: kilitliyken görünemez (kilidin arkasında öne gelmesi "üstte uygulama" değildir) */
    private val homePackage by lazy {
        runCatching {
            context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
    }
    /** Kilit ekranı yeniden göründü — kısa bir doğrulamadan sonra (arada uygulama olayı gelirse iptal) */
    private val reveal = Runnable {
        if (occluded) {
            occluded = false
            io.github.tunacode0.wavecard.probe.ProbeState.log("Kilit ekranı yeniden görünür")
            update()
        }
    }
    /** Klavye paketleri: PIN girerken açılan klavye "üstte bir uygulama" sayılmasın */
    private val imePackages by lazy {
        runCatching {
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .enabledInputMethodList.map { it.packageName }.toSet()
        }.getOrDefault(emptySet())
    }

    private val wm = context.getSystemService(WindowManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val prefs = context.getSharedPreferences("wavecard", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var view: LockPillView? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // Ekran kapanınca kilit ekranının üstündeki uygulama da (kamera) kapanır: yeniden açılışta hap görünsün
            if (i.action == Intent.ACTION_SCREEN_OFF || i.action == Intent.ACTION_USER_PRESENT) {
                occluded = false; handler.removeCallbacks(reveal)
            }
            update()
        }
    }

    /**
     * Erişilebilirlik "pencere değişti" olayı (yalnızca paket adı; ekran içeriği okunmaz). Kilitliyken sistem
     * arayüzü dışında bir uygulama öne geldiyse kilit ekranının üstündedir → hap Apple tarzı söner; kilit ekranına
     * dönülünce geri gelir. Kilit açılırken de USER_PRESENT'i beklemeden hemen tepki verir.
     */
    fun onWindowChanged(pkg: String?) {
        pkg ?: return
        val locked = keyguard.isKeyguardLocked
        if (!locked) {
            if (occluded) { occluded = false; handler.removeCallbacks(reveal) }
            if (view != null) update()
            return
        }
        // Bilgi taşımayanlar: kendi pencerelerimiz, klavye, kilidin arkasındaki ana ekran
        if (pkg == context.packageName || pkg in imePackages || pkg == homePackage) return
        val keyguardSide = pkg == "com.android.systemui" || pkg == "android" || pkg == "com.android.keyguard"
        if (keyguardSide) {
            // Uygulama açılırken/kapanırken de sistem arayüzü olay üretir: hemen değil, doğrulayarak geri getir
            if (occluded) { handler.removeCallbacks(reveal); handler.postDelayed(reveal, 500) }
        } else {
            handler.removeCallbacks(reveal)
            if (!occluded) {
                occluded = true
                io.github.tunacode0.wavecard.probe.ProbeState.log("Kilit ekranının üstünde: $pkg → hap gizlenir")
                update()
            }
        }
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
        hide(animated = false)
    }

    private fun update() {
        val locked = keyguard.isKeyguardLocked
        val on = power.isInteractive
        val enabled = prefs.getBoolean(PREF, true)
        io.github.tunacode0.wavecard.probe.ProbeMediaListener.refreshTopDirect(context)
        val hasMedia = io.github.tunacode0.wavecard.probe.ProbeState.topController?.metadata != null ||
            io.github.tunacode0.wavecard.probe.ProbeState.demo != null
        val force = io.github.tunacode0.wavecard.probe.ProbeState.forcePill
        val lockScreen = locked && enabled
        if (lockScreen != lockScreenState) { lockScreenState = lockScreen; onLockScreen(lockScreen) }
        if ((locked && on && enabled && hasMedia && !occluded) || (force && hasMedia)) show()
        // Ekran açıkken Apple tarzı çıkış (kilit açılınca kart önce hapın içine döner; üstte uygulama varsa kart hemen kalkar)
        else hide(animated = on, cardAnimated = !occluded)
        handler.removeCallbacks(poll)
        if (locked && on) handler.postDelayed(poll, 1000)
    }

    private fun show() {
        if (view != null) return
        val dm = context.resources.displayMetrics
        val d = dm.density
        val w = (dm.widthPixels * 0.62f).toInt()
        val pillH = (62 * d).toInt()
        val gap = (14 * d).toInt()
        val v = LockPillView(context, pillH, gap, openIsland)
        v.onWindowMode = { expanded -> if (view === v) runCatching { wm.updateViewLayout(v, pillParams(w, pillH, gap, expanded)) } }
        try { wm.addView(v, pillParams(w, pillH, gap, expanded = true)); view = v; v.appear() } catch (_: Throwable) {}
    }

    /**
     * Hap yerindeyken pencere tam hap boyundadır (alt kenardan [gap] yukarıda). Girişte hap ekranın altından yükselir,
     * çıkışta oraya batar: o sırada pencere alt kenara kadar uzar ve dokunmaları sisteme geçirir (alttan kaydırma
     * jesti engellenmez).
     */
    private fun pillParams(w: Int, pillH: Int, gap: Int, expanded: Boolean) = WindowManager.LayoutParams(
        w, if (expanded) pillH + gap else pillH,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            (if (expanded) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = if (expanded) 0 else gap
    }

    private fun hide(animated: Boolean, cardAnimated: Boolean = true) {
        val v = view ?: return
        if (!animated) { remove(v); return }
        v.dismiss(cardAnimated) {
            remove(v)
            // Çıkış sürerken koşullar değiştiyse (ör. kameradan hemen geri dönüldü) hap yeniden belirsin
            handler.post { update() }
        }
    }

    private fun remove(v: LockPillView) {
        if (view === v) view = null
        v.release()
        runCatching { wm.removeView(v) }
    }
}

@SuppressLint("ViewConstructor")
class LockPillView(
    context: Context,
    private val pillH: Int,
    /** Hap ile ekranın alt kenarı arasındaki boşluk: giriş/çıkışta hap bu kenarın altından yükselir / oraya batar */
    private val bottomGap: Int,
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
    private val socket = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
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
    private var cardCloser: ((Boolean) -> Unit)? = null
    /** Kart öne çıkarken hap geri çekilir (0…1) · kapak haptan kalktı mı */
    private var depth = 0f
    private var artLifted = false
    private val link = object : PillLink {
        override fun covered(b: Boolean) { post { if (b) pauseFrames() else resumeFrames() } }
        override fun artLifted(b: Boolean) { if (artLifted != b) { artLifted = b; invalidate() } }
        override fun depth(k: Float) { if (k != depth) { depth = k; invalidate() } }
    }

    /**
     * Basılı tutma (Haptic Touch gibi): parmağın altında hap yavaşça çöker, kapak biraz daha derine batar;
     * bırakınca yayla geri gelir. Süre dolunca kapak haptan kalkar.
     */
    private var holdAt = 0.0
    private var releaseAt = -10.0
    private var releaseFrom = 0f
    private fun holdK(t: Double): Float =
        if (artHold) smooth01((t - holdAt) / 0.30).toFloat()
        else releaseFrom * (1 - smooth01((t - releaseAt) / 0.22)).toFloat()
    private fun releaseHold() {
        if (!artHold) return
        releaseFrom = holdK(now()); releaseAt = now(); artHold = false
    }

    private val longPressArt = Runnable {
        releaseHold()
        if (cardOpen || dismissing) return@Runnable
        cardOpen = true
        val loc = IntArray(2); getLocationOnScreen(loc)
        val from = RectF(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + width).toFloat(), (loc[1] + pillH).toFloat())
        // Kapağın dinlenme hâlindeki yeri (kahraman oradan kalkar ve kapanışta oraya geri konar)
        val art = RectF(loc[0] + artCx - artSize / 2, loc[1] + pillH / 2f - artSize / 2,
            loc[0] + artCx + artSize / 2, loc[1] + pillH / 2f + artSize / 2)
        // Kartın alt kenarı hapınkinden 2 dp aşağıda: kart tam açıkken hapın kenarı kartın altından sızmasın
        cardCloser = openIsland(from, art, loc[1] + pillH + (2 * d).toInt(), link) {
            cardOpen = false; cardCloser = null
            artLifted = false; depth = 0f; invalidate()
            // Hap kaldırılırken kart açıktıysa: kart hapın içine döndü, şimdi hap çıkar
            if (dismissing && !exiting) startExit() else resumeFrames()
        }
        if (cardCloser == null) cardOpen = false
    }

    /**
     * Apple tarzı çıkış (kilit açıldı / kilit ekranının üstüne uygulama geldi): hap oranı hiç değişmeden düzgünce
     * küçülerek ekranın altına batar — girişin tam tersi yoldan (WWDC18 "Designing Fluid Interfaces": giren/çıkan
     * öğe simetrik yol izler). Kart açıksa önce kart kapanır ([cardAnimated]: hapın içine geri girerek; değilse hemen).
     */
    private var dismissing = false
    private var exiting = false
    private var exitAt = 0.0
    private var onExited: (() -> Unit)? = null

    fun dismiss(cardAnimated: Boolean, done: () -> Unit) {
        if (dismissing) return
        dismissing = true; onExited = done
        io.github.tunacode0.wavecard.probe.ProbeState.log("Hap çıkıyor (kart açık: $cardOpen)")
        handler.removeCallbacks(longPressArt); releaseHold(); pressed = -1
        val closer = cardCloser
        if (cardOpen && closer != null) closer(cardAnimated) else startExit()
    }

    /** Pencere kipi: true = alt kenara kadar uzun ve dokunulmaz (giriş/çıkış) · false = hap boyunda */
    var onWindowMode: ((Boolean) -> Unit)? = null
    private var expanded = true
    private fun setExpanded(b: Boolean) { if (expanded != b) { expanded = b; onWindowMode?.invoke(b) } }

    /** Geliştirme: adb ağır çekimi */
    private val slow get() = io.github.tunacode0.wavecard.probe.ProbeState.animScale
    private val travel get() = (pillH + bottomGap) * 1.06f

    /**
     * Hapın gizlilik oranı 0 (yerinde) … 1 (ekranın altında). Giriş ve çıkış Apple'ın sıçramasız yayıyla
     * (WWDC23 "Animate with springs": bounce 0 = kritik sönümlü; dokunma/kilit açma momentum taşımaz → sekme yok).
     */
    private fun hiddenAt(t: Double): Float {
        val a = 1 - smoothSpring(t - appearAt, APPEAR_D * slow)
        val e = if (exiting) smoothSpring(t - exitAt, EXIT_D * slow) else 0.0
        return (a + e).coerceIn(0.0, 1.0).toFloat()
    }

    private fun startExit() {
        io.github.tunacode0.wavecard.probe.ProbeState.log("Hap çıkış animasyonu")
        setExpanded(true)   // alt kenara kadar uzan, dokunmaları sisteme bırak
        exiting = true; exitAt = now()
        resumeFrames()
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

    private var blurOn = false
    /** Giriş/çıkışta dikey hareket bulanıklığı: hızı oranında (1/180 sn deklanşör), yavaşlarken netleşir (Android 12+, yavaş telefonda yok) */
    private fun updateBlur(t: Double) {
        if (Build.VERSION.SDK_INT < 31) return
        val moving = exiting || t - appearAt < APPEAR_D * slow * 1.2
        val r = if (!moving || io.github.tunacode0.wavecard.probe.FramePacer.deviceSlow) 0f else {
            val dt = 0.008
            val speed = kotlin.math.abs(hiddenAt(t) - hiddenAt(t - dt)) / dt.toFloat() * travel   // px/sn
            (speed / 180f).coerceAtMost(8 * d)
        }
        if (r > 0.6f) {
            setRenderEffect(android.graphics.RenderEffect.createBlurEffect(0.01f, r, Shader.TileMode.DECAL)); blurOn = true
        } else if (blurOn) { setRenderEffect(null); blurOn = false }
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(n: Long) {
            Choreographer.getInstance().postFrameCallback(this)
            if (exiting && smoothSpring(now() - exitAt, EXIT_D * slow) >= 0.97) {
                // Çıkış bitti: çizmeyi durdur, denetleyici pencereyi kaldırır
                exiting = false
                pauseFrames()
                val done = onExited; onExited = null
                handler.post { done?.invoke() }
                return
            }
            val settling = now() - appearAt < APPEAR_D * slow * 1.25
            // Hap yerine oturdu: pencere hap boyuna döner, dokunulabilir olur
            if (!settling && !exiting && !dismissing) setExpanded(false)
            updateBlur(now())
            if (!pacer.shouldDraw(n, animating = settling || exiting)) return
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
        // Hap kalkarken kart hâlâ açıksa (ekran kapandı) onu da hemen kaldır
        if (cardOpen) cardCloser?.invoke(false)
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
        // Giriş/çıkış: hap oranı hiç değişmeden (eşit ölçek, alt kenarın ortasına göre) küçülerek ekranın altından
        // yükselir / oraya batar. Pencerenin alt kenarı ekranın altı: hap o kenarın altına girerek kaybolur
        val h = hiddenAt(t)
        c.save()
        val sc = 1 - 0.16f * h
        c.translate(0f, travel * h)
        c.scale(sc, sc, width / 2f, pillH.toFloat())
        // Basılı tutarken çökme + kart öne çıkarken geri çekilme (derinlik)
        val hk = holdK(t)
        val pz = (1 - 0.035f * hk) * (1 - 0.06f * depth)
        if (pz != 1f) c.scale(pz, pz, width / 2f, pillH / 2f)
        val alpha = ((1 - smooth01((h - 0.7) / 0.3)) * 255).toInt()
        if (alpha <= 0) { c.restore(); return }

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
        if (artLifted) {
            // Kapak karta uçtu: yerinde boş, hafif gölgeli bir yuva kalır
            socket.alpha = alpha * 90 / 255
            c.drawCircle(artCx, cy, s / 2 * (1 - 0.08f * hk), socket)
        } else if (art != null) {
            if (art !== shaderArt) { shaderArt = art; artShader = BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            val shader = artShader!!
            val scale = s / min(art.width, art.height)
            matrix.reset(); matrix.setScale(scale, scale)
            matrix.postTranslate(artCx - art.width * scale / 2, cy - art.height * scale / 2)
            shader.setLocalMatrix(matrix)
            artPaint.shader = shader; artPaint.alpha = alpha
            val hold = 1 - 0.08f * hk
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
        // Kart öne çıkarken hap kararır
        if (depth > 0.01f) {
            socket.alpha = (110 * depth * alpha / 255).toInt()
            c.drawRoundRect(p, p.height() / 2, p.height() / 2, socket)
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
        if (dismissing) return true   // çıkış sırasında dokunma yok
        val onArt = (e.x - artCx) * (e.x - artCx) + (e.y - pillH / 2f) * (e.y - pillH / 2f) <= (artSize / 2 + 6 * d).let { it * it }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) touched()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (onArt) { artHold = true; holdAt = now(); handler.postDelayed(longPressArt, 300) }
                else pressed = buttonAt(e.x, e.y)
            }
            MotionEvent.ACTION_MOVE -> if (pressed >= 0 && buttonAt(e.x, e.y) != pressed) pressed = -1
            MotionEvent.ACTION_UP -> {
                if (artHold) { releaseHold(); handler.removeCallbacks(longPressArt) }
                if (pressed >= 0) {
                    haptic(VibrationEffect.EFFECT_CLICK)
                    when (pressed) { 0 -> np.previous(); 1 -> np.playPause(); 2 -> np.next() }
                }
                pressed = -1
            }
            MotionEvent.ACTION_CANCEL -> { pressed = -1; releaseHold(); handler.removeCallbacks(longPressArt) }
        }
        return true
    }
}

/** Hapın girişi / çıkışı: Apple yayının algılanan süresi (sn) — WWDC23'teki .smooth (0,5 sn, bounce 0) */
private const val APPEAR_D = 0.50
private const val EXIT_D = 0.45
private fun smooth01(x: Double): Double { val k = x.coerceIn(0.0, 1.0); return k * k * (3 - 2 * k) }

/**
 * Apple'ın sıçramasız yayı (bounce 0, kritik sönümlü): kütle 1, sertlik (2π/D)², sönüm 4π/D →
 * konum = 1 − (1 + ωt)·e^(−ωt), ω = 2π/D. [d] algılanan süre.
 */
private fun smoothSpring(t: Double, d: Double): Double {
    if (t <= 0) return 0.0
    val w = 2 * PI / d
    return 1 - (1 + w * t) * kotlin.math.exp(-w * t)
}
