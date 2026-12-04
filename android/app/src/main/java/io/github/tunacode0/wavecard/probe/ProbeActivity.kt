package io.github.tunacode0.wavecard.probe

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import io.github.tunacode0.wavecard.core.L
import io.github.tunacode0.wavecard.core.Lang
import kotlinx.coroutines.delay

/** Test APK'sının tek ekranı: izinler, kamera deliği, ses testi, çalan şarkılar, rapor. */
class ProbeActivity : ComponentActivity() {
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        ProbeState.log("Mikrofon izni: ${if (ok) "verildi" else "reddedildi"}")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ProbeState.screen.value = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" +
            (miuiVersion()?.let { " · MIUI $it" } ?: "")
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                HomeScreen(
                    HomeActions(
                        onNotif = { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                        onA11y = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                        onMic = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                        onBattery = { open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) },
                        onAutostart = { openMiuiAutostart() },
                        onAppInfo = { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
                        onAudioTest = {
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            } else AudioProbe.start()
                        },
                        onCopy = { copyReport() },
                    ),
                    status = { status() },
                )
            }
        }
        if (savedInstanceState == null) handleIncoming(intent)
        if (intent?.getBooleanExtra("render_preview", false) == true) window.decorView.post { PreviewDump.run(this) }
    }

    override fun onResume() { super.onResume(); io.github.tunacode0.wavecard.core.Updater.uiVisible = true }
    override fun onPause() { super.onPause(); io.github.tunacode0.wavecard.core.Updater.uiVisible = false }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    /** Dosya yöneticisi/Telegram vb. "Birlikte aç" ya da "Paylaş" ile gelen tema */
    private fun handleIncoming(i: Intent?) {
        i ?: return
        // Geliştirme (adb): performans ölçümü bayrakları
        if (i.hasExtra("perf_flags")) {
            io.github.tunacode0.wavecard.core.Perf.mask = i.getIntExtra("perf_flags", 0)
            if (i.getBooleanExtra("perf_reset_slow", false)) {
                FramePacer.deviceSlow = false
                getSharedPreferences("wavecard", MODE_PRIVATE).edit().remove("device_slow").apply()
            }
        }
        // Geliştirme (adb): animasyon karelerini dosyaya çiz (kamera deliği / hap)
        if (i.hasExtra("anim_dump")) {
            ProbeState.demo = DemoShots.track(1); io.github.tunacode0.wavecard.core.Lang.forceEnglish = true
            ProbeState.demoTheme = i.getStringExtra("anim_dump")
            ProbeState.animDump?.invoke(i.getBooleanExtra("anim_pill", false)); return
        }
        // Geliştirme (adb): adayı seçili temayla aç (ekran kaydıyla animasyonu incelemek için; tema değişmez)
        if (i.getBooleanExtra("anim_open", false)) { ProbeState.openIsland?.invoke(); return }
        // Geliştirme (adb): ağır çekim
        if (i.hasExtra("anim_slow")) ProbeState.animScale = i.getIntExtra("anim_slow", 1).coerceAtLeast(1).toDouble()
        // Geliştirme (adb): güncellemeyi denetle
        if (i.getBooleanExtra("check_update", false)) { io.github.tunacode0.wavecard.core.Updater.check(this, userInitiated = true); return }
        // README ekran görüntüsü modu (adb)
        if (i.getBooleanExtra("demo_off", false)) {
            ProbeState.closeIsland?.invoke(); ProbeState.demo = null; io.github.tunacode0.wavecard.core.Lang.forceEnglish = false
            ProbeState.forcePill = false; ProbeState.demoTheme = null; ProbeState.lockPillUpdate?.invoke(); return
        }
        if (i.getBooleanExtra("demo_pill_open", false)) { ProbeState.pillOpen?.invoke(); return }
        // Geliştirme (adb): yalnızca demo şarkı — hap zorlanmaz, gerçek kilit ekranı davranışı denenir
        if (i.hasExtra("demo_media")) {
            ProbeState.demo = DemoShots.track(i.getIntExtra("demo_media", 0))
            ProbeState.lockPillUpdate?.invoke(); return
        }
        if (i.hasExtra("demo_pill")) {
            // Kilit ekranı hapı (kilitsizken de) — demo şarkı + tema ile
            io.github.tunacode0.wavecard.core.Lang.forceEnglish = true
            ProbeState.demoTheme = i.getStringExtra("demo_pill")
            ProbeState.demo = DemoShots.track(i.getIntExtra("demo_track", 0))
            ProbeState.forcePill = false; ProbeState.lockPillUpdate?.invoke()      // varsa eski hapı kaldır (tema yenilensin)
            window.decorView.postDelayed({ ProbeState.forcePill = true; ProbeState.lockPillUpdate?.invoke() }, 300)
            return
        }
        i.getStringExtra("demo_theme")?.let { theme ->
            io.github.tunacode0.wavecard.core.Lang.forceEnglish = i.getBooleanExtra("demo_english", true)
            getSharedPreferences("wavecard", MODE_PRIVATE).edit().putString("theme", theme).apply()
            ProbeState.demo = DemoShots.track(i.getIntExtra("demo_track", 0))
            ProbeState.openIsland?.invoke()
            return
        }
        when (i.action) {
            Intent.ACTION_VIEW -> i.data?.let { importThemeFrom(this, it) }
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val stream = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (stream != null) importThemeFrom(this, stream)
                else i.getStringExtra(Intent.EXTRA_TEXT)?.let { importThemeText(this, it) }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Android 10 için de: kamera deliğinin dikdörtgenleri
        val rects = window.decorView.rootWindowInsets?.displayCutout?.boundingRects.orEmpty()
        if (rects.isNotEmpty()) ProbeState.cutout.value = rects
        ProbeState.log("Kamera deliği: ${rects.joinToString { it.toShortString() }.ifEmpty { "yok" }}")
    }

    data class Status(val notif: Boolean, val a11y: Boolean, val mic: Boolean, val battery: Boolean)

    private fun status() = Status(
        notif = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName),
        a11y = (Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .contains(ComponentName(this, ProbeIslandService::class.java).flattenToString()),
        mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
    )

    private fun open(i: Intent) {
        try { startActivity(i) } catch (e: Throwable) { ProbeState.log("Açılamadı: ${i.action} ${e.message}") }
    }

    private fun openMiuiAutostart() {
        val i = Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
        try { startActivity(i) } catch (e: Throwable) {
            ProbeState.log("MIUI otomatik başlatma ekranı bulunamadı; uygulama bilgisine gidiliyor")
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private fun miuiVersion(): String? = try {
        @Suppress("PrivateApi")
        val c = Class.forName("android.os.SystemProperties")
        (c.getMethod("get", String::class.java).invoke(null, "ro.miui.ui.version.name") as? String)?.ifEmpty { null }
    } catch (_: Throwable) { null }

    private fun copyReport() {
        val s = status()
        val a = ProbeState.audio.value
        val text = buildString {
            appendLine(L("WaveCard report", "WaveCard raporu") + " · " + io.github.tunacode0.wavecard.core.Updater.currentVersion(this@ProbeActivity))
            appendLine(ProbeState.screen.value)
            appendLine(L("Camera hole: ", "Kamera deliği: ") + ProbeState.cutout.value.joinToString { it.toShortString() }.ifEmpty { "-" })
            appendLine(L("Permissions: ", "İzinler: ") + "notifications=${s.notif} accessibility=${s.a11y} mic=${s.mic} battery=${s.battery}")
            appendLine(L("Island: ", "Ada: ") + islandText(ProbeState.islandInfo.value))
            appendLine(L("Audio: ", "Ses: ") + a.status.ifEmpty { "-" })
            appendLine(L("Sessions: ", "Oturumlar: ") + ProbeState.sessions.value.joinToString { "${it.pkg}=${it.state}" })
            appendLine("--- log ---")
            ProbeState.log.value.forEach { appendLine(it) }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("WaveCard", text))
        ProbeState.log("Rapor panoya kopyalandı")
    }
}

internal fun islandText(code: String): String = when {
    code == "ready" -> L("Ready: hold the camera hole", "Hazır: kamera deliğine basılı tut")
    code == "off" -> L("Island service is off", "Ada servisi kapalı")
    code.startsWith("error:") -> L("Couldn't add the island: ", "Ada eklenemedi: ") + code.removePrefix("error:")
    else -> code
}

private fun toast(c: android.content.Context, msg: String) = android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show()

/** Metin (dosya içeriği, düz JSON ya da "wavetheme:" kodu) → içe aktar; başarılıysa temayı seçer ve kimliğini döner */
fun importThemeText(c: android.content.Context, text: String): String? {
    val t = io.github.tunacode0.wavecard.core.ThemeStore.import(c, text)
    if (t == null) { toast(c, L("That isn't a WaveCard theme", "Bu bir WaveCard teması değil")); return null }
    c.getSharedPreferences("wavecard", android.content.Context.MODE_PRIVATE).edit().putString("theme", t.id).apply()
    ProbeState.themesVersion.value++
    toast(c, L("Added and selected “${t.displayName}”", "“${t.displayName}” eklendi ve seçildi"))
    return t.id
}

fun importThemeFrom(c: android.content.Context, uri: Uri): String? {
    val text = runCatching { c.contentResolver.openInputStream(uri)?.use { it.readBytes().take(512_000).toByteArray().decodeToString() } }.getOrNull()
    if (text == null) { toast(c, L("Couldn't read the file", "Dosya okunamadı")); return null }
    return importThemeText(c, text)
}

