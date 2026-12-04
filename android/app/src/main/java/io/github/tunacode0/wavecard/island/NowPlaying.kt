package io.github.tunacode0.wavecard.island

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import io.github.tunacode0.wavecard.core.L
import io.github.tunacode0.wavecard.core.Palette
import io.github.tunacode0.wavecard.core.Rgb
import io.github.tunacode0.wavecard.probe.ProbeState
import java.util.concurrent.Executors

/**
 * Çalan şarkının kart için gereken her şeyi (Mac'teki NowPlaying karşılığı).
 * Kaynak: bildirim dinleyicinin bulduğu en önemli medya oturumu.
 */
class NowPlaying(private val context: Context) {
    var controller: MediaController? = null
        private set
    var title = ""; private set
    var artist = ""; private set
    var sourceName = ""; private set
    var packageName = ""; private set
    var artwork: Bitmap? = null; private set
    var blurredArt: Bitmap? = null; private set
    var appGlyph: Bitmap? = null; private set
    var palette: List<Rgb> = Palette.fallback; private set
    var outputLabel = L("This phone", "Bu telefon"); private set
    /** Kapak/şarkı değişince artar (geçiş animasyonu için) */
    var trackVersion = 0; private set
    var trackChangedAt = 0.0; private set

    /** Palet hazır olunca (arka planda hesaplanır) */
    var onPalette: ((List<Rgb>) -> Unit)? = null

    private var trackKey = ""
    private val worker = Executors.newSingleThreadExecutor()
    private val glyphCache = HashMap<String, Bitmap?>()

    val hasSession get() = controller != null || ProbeState.demo != null
    /**
     * MediaController.getMetadata()/getPlaybackState() her çağrıda müzik uygulamasına sistem çağrısı (binder) yapar.
     * Karede birkaç kez çağırmak zayıf telefonlarda (Galaxy M31) takılmaya yol açıyordu: saniyede 4 kez okunup önbellekte tutulur.
     */
    private var md: MediaMetadata? = null
    private var st: PlaybackState? = null
    private var lastIpc = -1.0
    /** Kontrol düğmesine basılınca bir sonraki karede taze oku */
    private fun invalidateState() { lastIpc = -1.0 }

    val isPlaying get() = ProbeState.demo != null || (sample != null && controller == null) || st?.state == PlaybackState.STATE_PLAYING
    val durationMs get() = ProbeState.demo?.durationMs ?: sample?.takeIf { controller == null }?.durationMs ?: md?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: 0L
    val canSeek get() = durationMs > 0 && ((st?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) != 0L

    /** İleri/geri sarma isteği: müzik uygulaması yeni konumu bildirene kadar tutamak hedefte kalsın */
    private var seekTarget = -1L
    private var seekAt = 0L

    /** Şu anki konum (ms), son güncellemeden bu yana geçen süreyle */
    fun positionMs(): Long {
        (ProbeState.demo ?: sample?.takeIf { controller == null })?.let { return it.startPos + (SystemClock.elapsedRealtime() - it.startedAt) }
        val st = st ?: return 0
        val now = SystemClock.elapsedRealtime()
        var p = st.position
        if (st.state == PlaybackState.STATE_PLAYING && st.lastPositionUpdateTime > 0) {
            p += ((now - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        if (seekTarget >= 0) {
            // Uygulama sarmayı ~0,2 sn sonra bildirir; o arada eski konuma "ışınlanmasın" (Mac'teki ignorePositionUntil)
            val elapsed = now - seekAt
            val predicted = seekTarget + if (st.state == PlaybackState.STATE_PLAYING) elapsed else 0L
            if (kotlin.math.abs(p - predicted) < 1200 || elapsed > 2500) seekTarget = -1 else p = predicted
        }
        val d = durationMs
        return if (d > 0) p.coerceIn(0, d) else p.coerceAtLeast(0)
    }

    /** Her karede çağrılabilir: değişiklik yoksa iş yapmaz */
    /** Ayarlar ekranı önizlemesi: çalan bir şey yoksa bu örnek şarkı gösterilir (adanın kendisini etkilemez) */
    var sample: io.github.tunacode0.wavecard.probe.DemoTrack? = null

    fun refresh(now: Double) {
        io.github.tunacode0.wavecard.probe.ProbeMediaListener.refreshTopDirect(context)
        (ProbeState.demo ?: sample?.takeIf { ProbeState.topController == null })?.let { d ->
            val key = "demo|${d.title}"
            if (trackKey != key) {
                trackKey = key; title = d.title; artist = d.artist; sourceName = L("Music", "Müzik"); packageName = ""
                appGlyph = null; trackChangedAt = now
                refreshOutput()
                setArtwork(d.art, key, d.title, d.artist)
            }
            return
        }
        val c = ProbeState.topController
        if (c === controller && now - lastIpc < 0.25) return
        controller = c
        lastIpc = now
        md = c?.metadata
        st = c?.playbackState
        if (c == null) {
            if (trackKey != "none") {
                trackKey = "none"; title = L("Nothing playing", "Çalan bir şey yok"); artist = ""; sourceName = "WaveCard"
                packageName = ""; artwork = null; blurredArt = null; artSource = null; artSignature = 0L; artPendingSince = 0.0
                appGlyph = null; trackVersion++; trackChangedAt = now
                setPalette(Palette.fallback)
            }
            return
        }
        val md = md
        val t = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val a = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty()
        val key = "${c.packageName}|$t|$a"
        val art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (key == trackKey) {
            // Spotify vb. kapağı şarkı adından SONRA ayrı bir güncellemeyle gönderir: gelince/değişince al
            if (art != null && signature(art) != artSignature) setArtwork(art, key, t, a)
            else if (art == null && artPendingSince > 0 && now - artPendingSince > 2.5) {
                // Bu şarkının kapağı yok: önceki şarkınınki kalmasın
                artPendingSince = 0.0
                artSource = null; artSignature = 0L; artwork = null; blurredArt = null; trackVersion++
                worker.execute { val pal = Palette.forTrack("$t|$a"); if (trackKey == key) setPalette(pal) }
            }
            return
        }
        trackKey = key
        seekTarget = -1
        title = t.ifEmpty { L("Unknown track", "Bilinmeyen parça") }
        artist = a
        if (packageName != c.packageName) {
            packageName = c.packageName
            sourceName = appLabel(c.packageName)
            appGlyph = glyphCache.getOrPut(c.packageName) { monoGlyph(c.packageName) }
        }
        trackChangedAt = now
        if (art != null) setArtwork(art, key, t, a)
        else {
            // Kapak henüz gelmedi: önceki kapak birkaç saniye kalsın (boş bir an yerine), yenisi gelince değişir
            artPendingSince = now
            if (artwork == null) {
                trackVersion++
                worker.execute { val pal = Palette.forTrack("$t|$a"); if (trackKey == key) setPalette(pal) }
            }
        }
        refreshOutput()
    }

    /** Kapağın asıl (ölçeklenmemiş) nesnesi: aynı kapağı her karede yeniden işlememek için */
    private var artSource: Bitmap? = null
    private var artPendingSince = 0.0

    /**
     * Kapağın "parmak izi": boyut + 16 örnek piksel. Her okumada müzik uygulaması kapağı YENİ bir Bitmap nesnesi
     * olarak gönderir; nesne karşılaştırması her seferinde "değişti" der ve kapak her karede yeniden işlenirdi.
     */
    private var artSignature = 0L
    private fun signature(b: Bitmap): Long {
        var h = b.width * 31L + b.height
        try {
            for (y in 1..4) for (x in 1..4) h = h * 1_000_003L + b.getPixel(b.width * x / 5, b.height * y / 5)
        } catch (_: Throwable) {}
        return h
    }

    private fun setArtwork(art: Bitmap, key: String, t: String, a: String) {
        artSignature = signature(art)
        artSource = art
        artPendingSince = 0.0
        artwork = scaled(art, 512)
        blurredArt = artwork?.let { blurCheap(it) }
        trackVersion++
        // Palet hemen (40×40 küçük k-means, ~1–2 ms): yeni açılan kart ilk karede varsayılan renklerle başlayıp
        // sonra gerçek renklere atlamasın (haptan açılan kart her seferinde yeni oluşturuluyor)
        val image = artwork
        setPalette(image?.let { runCatching { Palette.extract(it) }.getOrNull() } ?: Palette.forTrack("$t|$a"))
    }

    private fun setPalette(p: List<Rgb>) {
        palette = p
        onPalette?.invoke(p)
    }

    // MARK: kontroller

    fun playPause() { val c = controller ?: return; if (isPlaying) c.transportControls.pause() else c.transportControls.play(); invalidateState() }
    fun next() { controller?.transportControls?.skipToNext(); invalidateState() }
    fun previous() { controller?.transportControls?.skipToPrevious(); invalidateState() }
    fun seekTo(ms: Long) {
        val c = controller ?: return
        seekTarget = ms; seekAt = SystemClock.elapsedRealtime()
        c.transportControls.seekTo(ms)
        invalidateState()
    }

    /** Müzik uygulamasını öne getir */
    fun openApp() {
        val pkg = packageName.ifEmpty { return }
        val i = controller?.sessionActivity
        try {
            if (i != null) i.send() else context.packageManager.getLaunchIntentForPackage(pkg)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(it)
            }
        } catch (_: Throwable) {}
    }

    /** Tema önizleme görselleri için (arka planda): örnek şarkıyı ve paletini hemen uygula */
    fun applySampleNow(d: io.github.tunacode0.wavecard.probe.DemoTrack, pal: List<Rgb>) {
        title = d.title; artist = d.artist; sourceName = L("Music", "Müzik"); packageName = ""; appGlyph = null
        artwork = scaled(d.art, 512); blurredArt = artwork?.let { blurCheap(it) }
        palette = pal; trackKey = "sample|${d.title}"
    }

    /** Dil değişince: dile bağlı yazıları (ses çıkışı, "çalan bir şey yok") yeniden üret */
    fun relocalize() {
        refreshOutput()
        if (trackKey == "none") title = L("Nothing playing", "Çalan bir şey yok")
        if (ProbeState.demo != null) sourceName = L("Music", "Müzik")
    }

    /** Ses çıkışı: kulaklık/Bluetooth adı ya da "Bu telefon" (One UI'daki gibi) */
    fun refreshOutput() {
        val am = context.getSystemService(AudioManager::class.java)
        val ext = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type in setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
            ) || (android.os.Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        outputLabel = ext?.productName?.toString()?.takeIf { it.isNotBlank() } ?: L("This phone", "Bu telefon")
    }

    private fun appLabel(pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Throwable) { pkg.substringAfterLast('.') .replaceFirstChar { it.uppercase() } }

    /** Uygulama simgesinden beyaz tek renkli glif (Mac'teki AppGlyph ile aynı parlaklık → saydamlık) */
    private fun monoGlyph(pkg: String): Bitmap? = try {
        val d: Drawable = context.packageManager.getApplicationIcon(pkg)
        val n = 96
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, n, n); d.draw(Canvas(bmp))
        val px = IntArray(n * n); bmp.getPixels(px, 0, n, 0, 0, n, n)
        for (i in px.indices) {
            val c = px[i]; val al = Color.alpha(c) / 255.0
            val lum = (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255 * al
            val a = ((lum * 4 - 1.2).coerceIn(0.0, 1.0) * 255).toInt()
            px[i] = Color.argb(a, 255, 255, 255)
        }
        bmp.setPixels(px, 0, n, 0, 0, n, n)
        bmp
    } catch (_: Throwable) { null }

    private fun scaled(b: Bitmap, max: Int): Bitmap {
        val s = max.toFloat() / maxOf(b.width, b.height)
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
    }

    /** Ucuz bulanıklık: çok küçült, filtreli büyüt (iki kez) */
    private fun blurCheap(b: Bitmap): Bitmap {
        val tiny = Bitmap.createScaledBitmap(b, 12, 12, true)
        val mid = Bitmap.createScaledBitmap(tiny, 48, 48, true)
        return Bitmap.createScaledBitmap(mid, 192, 192, true)
    }
}
