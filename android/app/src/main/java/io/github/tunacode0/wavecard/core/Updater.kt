package io.github.tunacode0.wavecard.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * GitHub'dan otomatik güncelleme (Mac'teki Updater'ın karşılığı).
 * • Ada servisi bağlanınca ve 6 saatte bir `android-v…` etiketli en yeni sürüme bakar (beta dahil).
 * • APK'yı indirir; paket adı, sürüm kodu ve İMZA SERTİFİKASI yüklü uygulamayla aynı mı diye doğrular.
 * • PackageInstaller ile kurar. Android 12+'da WaveCard kendini bir kez güncelledikten sonra sonraki
 *   güncellemeler onaysız kurulabilir; ilk seferde Android "Güncelle" onayı ister (bildirimle).
 */
object Updater {
    private const val TAG = "WaveCardUpdater"
    private const val REPO = "tunacode0/WaveCard"
    private const val CHANNEL = "updates"
    const val PREF_AUTO = "auto_update"

    data class Release(val version: String, val apkUrl: String, val page: String)

    val status = MutableStateFlow("")
    val available = MutableStateFlow<Release?>(null)
    /** Android'in "Güncelle" onay ekranı: uygulama ekrandaysa oradan açılır (arka plandan açmayı sistem engelleyebilir) */
    val pendingConfirm = MutableStateFlow<Intent?>(null)
    /** Ana ekran şu an görünür mü (onay penceresini kimin açacağına karar vermek için) */
    @Volatile var uiVisible = false
    /** Aynı kurulum için onay penceresi yalnızca BİR kez açılır (iki pencere = Samsung'da "Session destroyed") */
    @Volatile private var promptedSession = -1
    /** "Session destroyed" vb. iç hatada bir kez kendiliğinden yeniden dene */
    @Volatile private var lastRelease: Release? = null
    @Volatile private var retried = false

    private fun log(msg: String) { Log.i(TAG, msg); }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var busy = false
    private var scheduled = false

    fun currentVersion(c: Context): String =
        c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "0"

    fun autoEnabled(c: Context) = c.getSharedPreferences("wavecard", Context.MODE_PRIVATE).getBoolean(PREF_AUTO, true)

    /** Ada servisinden: 30 sn sonra ve 6 saatte bir denetle */
    fun schedule(c: Context) {
        if (scheduled) return
        scheduled = true
        val app = c.applicationContext
        val tick = object : Runnable {
            override fun run() {
                if (autoEnabled(app)) check(app, userInitiated = false)
                main.postDelayed(this, 6 * 3600_000L)
            }
        }
        main.postDelayed(tick, 30_000)
    }

    fun check(c: Context, userInitiated: Boolean) {
        if (busy) return
        busy = true
        val app = c.applicationContext
        status.value = L("Checking…", "Denetleniyor…")
        io.execute {
            try {
                val rel = latest()
                val current = currentVersion(app)
                Log.i(TAG, "check: current=$current latest=${rel?.version ?: "-"}")
                if (rel == null || !isNewer(rel.version, current)) {
                    available.value = null
                    status.value = L("WaveCard $current is up to date", "WaveCard $current güncel")
                } else {
                    available.value = rel
                    status.value = L("Version ${rel.version} is available", "${rel.version} sürümü hazır")
                    if (userInitiated || autoEnabled(app)) downloadAndInstall(app, rel)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "check failed", e)
                status.value = if (userInitiated) L("Couldn’t reach GitHub", "GitHub'a ulaşılamadı") else ""
            } finally {
                busy = false
            }
        }
    }

    /** En yeni Android sürümü: etiket "android-v<sürüm>", içinde .apk olan; taslaklar atlanır */
    private fun latest(): Release? {
        val conn = URL("https://api.github.com/repos/$REPO/releases?per_page=20").openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "WaveCard-Updater")
        conn.connectTimeout = 15_000; conn.readTimeout = 20_000
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val arr = JSONArray(body)
        var best: Release? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft")) continue
            val tag = r.optString("tag_name")
            if (!tag.startsWith("android-v")) continue
            val assets = r.optJSONArray("assets") ?: continue
            var apk: String? = null
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                if (a.optString("name").endsWith(".apk")) apk = a.optString("browser_download_url")
            }
            if (apk == null || !URL(apk).host.endsWith("github.com")) continue
            val rel = Release(tag.removePrefix("android-v"), apk, r.optString("html_url"))
            if (best == null || isNewer(rel.version, best.version)) best = rel
        }
        return best
    }

    /** "1.2.0" > "1.2.0-beta2" > "1.2.0-beta1" > "1.1.9" */
    fun isNewer(a: String, b: String): Boolean {
        fun split(v: String): Pair<List<Int>, String?> {
            val main = v.substringBefore('-'); val pre = v.substringAfter('-', "").ifEmpty { null }
            return main.split('.').map { it.toIntOrNull() ?: 0 } to pre
        }
        val (na, pa) = split(a); val (nb, pb) = split(b)
        for (i in 0 until maxOf(na.size, nb.size)) {
            val x = na.getOrElse(i) { 0 }; val y = nb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        if (pa == pb) return false
        if (pa == null) return true      // kararlı > ön sürüm
        if (pb == null) return false
        val ka = pa.filter { it.isDigit() }.toIntOrNull() ?: 0
        val kb = pb.filter { it.isDigit() }.toIntOrNull() ?: 0
        return if (pa.filter { !it.isDigit() } == pb.filter { !it.isDigit() }) ka > kb else pa > pb
    }

    fun downloadAndInstall(c: Context, rel: Release) {
        val app = c.applicationContext
        if (lastRelease?.version != rel.version) retried = false
        lastRelease = rel
        io.execute {
            try {
                status.value = L("Downloading ${rel.version}…", "${rel.version} indiriliyor…")
                log("download ${rel.apkUrl}")
                val file = File(app.cacheDir, "update.apk")
                val conn = URL(rel.apkUrl).openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "WaveCard-Updater")
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15_000; conn.readTimeout = 60_000
                val total = conn.contentLengthLong
                Progress.show(app, rel.version, 0, total)
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L; var lastShown = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            val now = System.currentTimeMillis()
                            if (now - lastShown > 250) { lastShown = now; Progress.show(app, rel.version, done, total) }
                        }
                    }
                }
                log("downloaded ${file.length()} bytes")
                verify(app, file)
                log("verified, installing")
                status.value = L("Installing ${rel.version}…", "${rel.version} kuruluyor…")
                Progress.installing(app, rel.version)
                app.getSharedPreferences("wavecard", Context.MODE_PRIVATE).edit().putString("updating_to", rel.version).apply()
                install(app, file)
                log("session committed")
            } catch (e: Throwable) {
                Log.w(TAG, "update failed", e)
                status.value = L("Update failed: ${e.message}", "Güncelleme başarısız: ${e.message}")
                Progress.failed(app, e.message ?: "?")
            }
        }
    }

    /** İndirilen APK bizim mi: aynı paket, daha yeni sürüm kodu, aynı imza sertifikası */
    private fun verify(c: Context, apk: File) {
        val pm = c.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val incoming = pm.getPackageArchiveInfo(apk.path, flags) ?: error(L("not an APK", "APK değil"))
        val mine = pm.getPackageInfo(c.packageName, flags)
        require(incoming.packageName == c.packageName) { L("different app", "farklı uygulama") }
        require(code(incoming) > code(mine)) { L("not newer", "daha yeni değil") }
        // Bazı cihazlar arşivdeki imzayı okuyamaz (boş döner): o zaman denetimi Android'in kendisine bırak —
        // sistem farklı anahtarla imzalı bir güncellemeyi zaten kurmaz.
        val inc = certs(incoming)
        log("verify: pkg=${incoming.packageName} code=${code(incoming)} > ${code(mine)} certs=${inc.size}")
        if (inc.isNotEmpty()) require(inc == certs(mine)) { L("signature mismatch", "imza uyuşmuyor") }
    }

    @Suppress("DEPRECATION")
    private fun code(p: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun certs(p: PackageInfo): Set<String> {
        val sigs = (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else null) ?: p.signatures
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.orEmpty().map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    private fun install(c: Context, apk: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val intent = Intent(c, InstallResultReceiver::class.java)
            val pending = PendingIntent.getBroadcast(c, id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            s.commit(pending.intentSender)
        }
    }

    /** Kurulum onay gerektiriyorsa: onay ekranını aç; açılamazsa bildirim göster */
    class InstallResultReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    if (session == promptedSession) { Log.i(TAG, "confirm already shown for $session"); return }
                    promptedSession = session
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    status.value = L("Tap Update to finish", "Bitirmek için Güncelle'ye dokun")
                    // TEK yol: uygulama ekrandaysa oradan; değilse doğrudan; o da olmazsa bildirim
                    when {
                        uiVisible -> { Log.i(TAG, "confirm via app ($session)"); pendingConfirm.value = confirm }
                        else -> try {
                            Log.i(TAG, "confirm via receiver ($session)")
                            context.startActivity(confirm)
                        } catch (_: Throwable) {
                            Log.i(TAG, "confirm via notification ($session)")
                            Progress.confirm(context, confirm)
                        }
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> { Log.i(TAG, "installed"); status.value = L("Updated", "Güncellendi") }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    Log.i(TAG, "aborted by user ($session)")
                    Progress.cancel(context); status.value = L("Update cancelled", "Güncelleme iptal edildi")
                }
                else -> {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "?"
                    Log.w(TAG, "install failed ($session): $msg")
                    val rel = lastRelease
                    if (!retried && rel != null) {
                        // Ör. Samsung'da "INSTALL_FAILED_INTERNAL_ERROR: Session destroyed": bir kez daha dene
                        retried = true
                        status.value = L("Retrying…", "Yeniden deneniyor…")
                        Handler(Looper.getMainLooper()).postDelayed({ downloadAndInstall(context, rel) }, 1500)
                    } else {
                        status.value = L("Update failed: ", "Güncelleme başarısız: ") + msg
                        Progress.failed(context, msg)
                    }
                }
            }
        }
    }

    /** Güncellemeden sonra (yeni sürüm ilk kez çalışınca): "WaveCard X güncellendi" bildirimi */
    class UpdatedReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            val p = context.getSharedPreferences("wavecard", Context.MODE_PRIVATE)
            p.edit().remove("updating_to").apply()
            Progress.done(context, currentVersion(context))
        }
    }

    /** Tek bildirim, aşama aşama: indiriliyor (ilerleme çubuğu) → kuruluyor → onay / bitti / hata */
    object Progress {
        private const val ID = 7
        private const val CH_PROGRESS = "update_progress"

        private fun nm(c: Context): NotificationManager {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CH_PROGRESS) == null) {
                nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, L("Update progress", "Güncelleme ilerlemesi"), NotificationManager.IMPORTANCE_LOW))
                nm.createNotificationChannel(NotificationChannel(CHANNEL, L("Updates", "Güncellemeler"), NotificationManager.IMPORTANCE_DEFAULT))
            }
            return nm
        }

        private fun openApp(c: Context): PendingIntent? = c.packageManager.getLaunchIntentForPackage(c.packageName)?.let {
            PendingIntent.getActivity(c, 8, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        private fun post(c: Context, b: android.app.Notification.Builder) {
            try { nm(c).notify(ID, b.build()) } catch (_: Throwable) {}   // bildirim izni yoksa sessizce geç
        }

        fun show(c: Context, version: String, done: Long, total: Long) {
            val pct = if (total > 0) (done * 100 / total).toInt() else 0
            val mb = { b: Long -> "%.1f MB".format(b / 1_048_576.0) }
            post(c, android.app.Notification.Builder(c, CH_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(L("Downloading WaveCard $version", "WaveCard $version indiriliyor"))
                .setContentText(if (total > 0) "${mb(done)} / ${mb(total)} · %$pct" else mb(done))
                .setProgress(100, pct, total <= 0)
                .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(openApp(c)))
        }

        fun installing(c: Context, version: String) = post(c, android.app.Notification.Builder(c, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(L("Installing WaveCard $version…", "WaveCard $version kuruluyor…"))
            .setProgress(0, 0, true).setOngoing(true).setOnlyAlertOnce(true))

        fun confirm(c: Context, confirm: Intent) = post(c, android.app.Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(L("WaveCard update ready", "WaveCard güncellemesi hazır"))
            .setContentText(L("Tap to install", "Kurmak için dokun"))
            .setContentIntent(PendingIntent.getActivity(c, 7, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true))

        fun done(c: Context, version: String) = post(c, android.app.Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(L("WaveCard updated ✓", "WaveCard güncellendi ✓"))
            .setContentText(L("Version $version is installed", "$version sürümü kuruldu"))
            .setContentIntent(openApp(c)).setAutoCancel(true))

        fun failed(c: Context, why: String) = post(c, android.app.Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(L("WaveCard update failed", "WaveCard güncellenemedi"))
            .setContentText(why).setContentIntent(openApp(c)).setAutoCancel(true))

        fun cancel(c: Context) { try { nm(c).cancel(ID) } catch (_: Throwable) {} }
    }
}
