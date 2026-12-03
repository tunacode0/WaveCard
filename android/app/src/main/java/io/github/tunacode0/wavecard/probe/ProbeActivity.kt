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
                ProbeScreen(
                    onNotif = { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                    onA11y = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    onMic = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                    onBattery = {
                        open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                    },
                    onAutostart = { openMiuiAutostart() },
                    onAppInfo = { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
                    onAudioTest = {
                        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        } else AudioProbe.start()
                    },
                    onCopy = { copyReport() },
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
        // Geliştirme (adb): güncellemeyi denetle
        if (i.getBooleanExtra("check_update", false)) { io.github.tunacode0.wavecard.core.Updater.check(this, userInitiated = true); return }
        // README ekran görüntüsü modu (adb)
        if (i.getBooleanExtra("demo_off", false)) {
            ProbeState.closeIsland?.invoke(); ProbeState.demo = null; io.github.tunacode0.wavecard.core.Lang.forceEnglish = false
            ProbeState.forcePill = false; ProbeState.demoTheme = null; ProbeState.lockPillUpdate?.invoke(); return
        }
        if (i.getBooleanExtra("demo_pill_open", false)) { ProbeState.pillOpen?.invoke(); return }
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
            appendLine("WaveCard test raporu")
            appendLine(ProbeState.screen.value)
            appendLine("Kamera deliği: ${ProbeState.cutout.value.joinToString { it.toShortString() }.ifEmpty { "yok" }}")
            appendLine("İzinler: bildirim=${s.notif} erişilebilirlik=${s.a11y} mikrofon=${s.mic} pil=${s.battery}")
            appendLine("Ada: ${ProbeState.islandInfo.value}")
            appendLine("Ses: ${a.status}")
            appendLine("Oturumlar: " + ProbeState.sessions.value.joinToString { "${it.pkg}=${it.state}" })
            appendLine("--- günlük ---")
            ProbeState.log.value.forEach { appendLine(it) }
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("WaveCard", text))
        ProbeState.log("Rapor panoya kopyalandı")
    }
}

@Composable
private fun ProbeScreen(
    onNotif: () -> Unit, onA11y: () -> Unit, onMic: () -> Unit, onBattery: () -> Unit,
    onAutostart: () -> Unit, onAppInfo: () -> Unit, onAudioTest: () -> Unit, onCopy: () -> Unit,
    status: () -> ProbeActivity.Status,
) {
    // İzin durumunu her saniye yeniden oku (ayarlardan dönünce güncel olsun)
    val tick = remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick.intValue++ } }
    @Suppress("UNUSED_EXPRESSION") tick.intValue
    val st = status()
    val screen by ProbeState.screen.collectAsState()
    val cutout by ProbeState.cutout.collectAsState()
    val island by ProbeState.islandInfo.collectAsState()
    val audio by ProbeState.audio.collectAsState()
    val sessions by ProbeState.sessions.collectAsState()
    val log by ProbeState.log.collectAsState()

    Column(
        Modifier.fillMaxSize().background(Color(0xFF0E0E12)).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("WaveCard · Test", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Text(screen, color = Color.Gray, fontSize = 13.sp)

        UpdatesSection()
        ThemePicker()
        LockScreenSection()
        CameraSection()

        Card("1 · İzinler") {
            PermRow("Bildirim erişimi (çalan şarkı)", st.notif, onNotif)
            PermRow("Erişilebilirlik › WaveCard Island (ada)", st.a11y, onA11y)
            PermRow("Mikrofon (gerçek dalga testi)", st.mic, onMic)
            PermRow("Pil: kısıtlama yok", st.battery, onBattery)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onAutostart) { Text("MIUI otomatik başlatma") }
                OutlinedButton(onClick = onAppInfo) { Text("Uygulama bilgisi") }
            }
        }
        Card("2 · Kamera deliği ve ada") {
            Text(cutout.joinToString { "${it.toShortString()} (${it.width()}×${it.height()} px)" }.ifEmpty { "Bulunamadı" }, color = Color.White)
            Text(island, color = Color.Gray, fontSize = 13.sp)
            Text("Erişilebilirlik açılınca kamera deliğinin etrafında siyah bir hap belirmeli. Saatin/şarjın ÜSTÜNDE mi? Hapa dokun → kart açılır.",
                color = Color.Gray, fontSize = 13.sp)
        }
        Card("3 · Gerçek ses (Visualizer)") {
            Text("Spotify'da bir şarkı çal, sonra:", color = Color.Gray, fontSize = 13.sp)
            Button(onClick = onAudioTest, enabled = !audio.running) { Text(if (audio.running) "Dinleniyor (8 sn)…" else "Ses testini başlat") }
            LinearProgressIndicator(progress = { audio.level }, modifier = Modifier.fillMaxWidth())
            Text(audio.status, color = Color.White)
        }
        Card("4 · Çalan şarkılar") {
            if (sessions.isEmpty()) Text("Yok (bildirim erişimi açık mı?)", color = Color.Gray)
            sessions.forEach {
                Text("${it.title} — ${it.artist}", color = Color.White)
                Text("${it.pkg} · ${it.state} · ${it.positionMs / 1000}/${it.durationMs / 1000} sn", color = Color.Gray, fontSize = 12.sp)
            }
        }
        Button(onClick = onCopy, modifier = Modifier.fillMaxWidth()) { Text("Raporu kopyala") }
        Card("Günlük") {
            log.takeLast(20).reversed().forEach { Text(it, color = Color.Gray, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Kart teması: Mac'teki hazır temalar + yaratıcı temalar + içe aktarılanlar (.wavetheme / "wavetheme:" kodu) */
@Composable
private fun ThemePicker() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("wavecard", android.content.Context.MODE_PRIVATE) }
    val version by ProbeState.themesVersion.collectAsState()
    val themes = remember(version) { io.github.tunacode0.wavecard.core.ThemeSpec.all(context) }
    val customIds = remember(version) { io.github.tunacode0.wavecard.core.ThemeStore.custom(context).map { it.id }.toSet() }
    val selected = remember { androidx.compose.runtime.mutableStateOf(prefs.getString("theme", "wave") ?: "wave") }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importThemeFrom(context, uri)?.let { selected.value = it }
    }
    Card("Kart teması") {
        Text("Kamera deliğine basılı tutunca bu temayla açılır. Basılı tut: temanın kodunu kopyala (Mac'te de açılır).",
            color = Color.Gray, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text(".wavetheme aç") }
            OutlinedButton(onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                importThemeText(context, text)?.let { selected.value = it }
            }) { Text("Kodu yapıştır") }
        }
        themes.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { t ->
                    val on = t.id == selected.value
                    val pal = io.github.tunacode0.wavecard.core.Palette.fallback
                    val chips = (0..3).map { Color(t.waveColor(it, pal).argb()) }
                    Column(
                        Modifier.weight(1f)
                            .background(if (on) Color(0xFF34343F) else Color(0xFF24242C), RoundedCornerShape(14.dp))
                            .combinedClickable(
                                onClick = { selected.value = t.id; prefs.edit().putString("theme", t.id).apply() },
                                onLongClick = {
                                    val code = io.github.tunacode0.wavecard.core.ThemeStore.shareCode(t)
                                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("WaveCard", code))
                                    toast(context, "“${t.displayName}” kodu kopyalandı")
                                },
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text((if (on) "● " else "") + t.displayName, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            chips.forEach { col -> Spacer(Modifier.height(10.dp).weight(1f).background(col, RoundedCornerShape(5.dp))) }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(if (t.layout == io.github.tunacode0.wavecard.core.ThemeLayout.oneUI) "One UI" else "WaveCard",
                                color = Color.Gray, fontSize = 12.sp)
                            if (t.id in customIds) Text("Sil", color = Color(0xFFFF6B6B), fontSize = 12.sp,
                                modifier = Modifier.clickable {
                                    io.github.tunacode0.wavecard.core.ThemeStore.delete(context, t.id)
                                    if (selected.value == t.id) selected.value = "wave"
                                    ProbeState.themesVersion.value++
                                })
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** Güncellemeler: GitHub'dan otomatik indir + kur */
@Composable
private fun UpdatesSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val U = io.github.tunacode0.wavecard.core.Updater
    val prefs = remember { context.getSharedPreferences("wavecard", android.content.Context.MODE_PRIVATE) }
    val auto = remember { androidx.compose.runtime.mutableStateOf(prefs.getBoolean(U.PREF_AUTO, true)) }
    val status by U.status.collectAsState()
    val available by U.available.collectAsState()
    val confirm by U.pendingConfirm.collectAsState()
    // Kurulum onayı bekliyorsa: ekrandayken Android'in "Güncelle" penceresini aç
    LaunchedEffect(confirm) {
        confirm?.let { i -> U.pendingConfirm.value = null; try { context.startActivity(i) } catch (_: Throwable) {} }
    }
    val canInstall = context.packageManager.canRequestPackageInstalls()
    Card("Güncellemeler") {
        Text("Sürüm ${U.currentVersion(context)}" + if (status.isNotEmpty()) " · $status" else "", color = Color.White)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Otomatik güncelle", color = Color.White, modifier = Modifier.padding(top = 12.dp))
            androidx.compose.material3.Switch(checked = auto.value, onCheckedChange = {
                auto.value = it; prefs.edit().putBoolean(U.PREF_AUTO, it).apply()
            })
        }
        val notifOk = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!notifOk) {
            Text("İndirme ilerlemesini bildirimde görmek için bildirim izni ver.", color = Color.Gray, fontSize = 13.sp)
            OutlinedButton(onClick = {
                (context as? android.app.Activity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
            }) { Text("Bildirim izni") }
        }
        if (!canInstall) {
            Text("Güncellemeleri kurabilmesi için WaveCard'a \"Bilinmeyen uygulamaları yükle\" izni ver.", color = Color.Gray, fontSize = 13.sp)
            OutlinedButton(onClick = {
                try { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) } catch (_: Throwable) {}
            }) { Text("İzni aç") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { U.check(context, userInitiated = true) }) { Text("Şimdi denetle") }
            available?.let { r -> if (!auto.value) OutlinedButton(onClick = { U.downloadAndInstall(context, r) }) { Text("${r.version} yükle") } }
        }
    }
}

/** Kilit ekranı müzik hapı (One UI 9 "Now Bar" benzeri) */
@Composable
private fun LockScreenSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("wavecard", android.content.Context.MODE_PRIVATE) }
    val key = io.github.tunacode0.wavecard.island.LockPillController.PREF
    val on = remember { androidx.compose.runtime.mutableStateOf(prefs.getBoolean(key, true)) }
    Card("Kilit ekranı") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Müzik çubuğu", color = Color.White, modifier = Modifier.padding(top = 12.dp))
            androidx.compose.material3.Switch(checked = on.value, onCheckedChange = {
                on.value = it; prefs.edit().putBoolean(key, it).apply()
            })
        }
        Text("Telefon kilitliyken altta kapak, şarkı adı ve ⏮ ⏯ ⏭. Kapağa basılı tut → WaveCard adası açılır.",
            color = Color.Gray, fontSize = 13.sp)
    }
}

/** Kamera konumu: otomatik ya da elle (konum değişince ekranda halka belirir) */
@Composable
private fun CameraSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { io.github.tunacode0.wavecard.island.HoleConfig.prefs(context) }
    val H = io.github.tunacode0.wavecard.island.HoleConfig
    val auto = remember { androidx.compose.runtime.mutableStateOf(prefs.getBoolean(H.AUTO, true)) }
    val dm = context.resources.displayMetrics
    val hole = remember(auto.value) { H.current(context) }
    val x = remember(auto.value) { androidx.compose.runtime.mutableFloatStateOf(hole.cx / dm.widthPixels) }
    val y = remember(auto.value) { androidx.compose.runtime.mutableFloatStateOf(hole.cy / dm.density) }
    val r = remember(auto.value) { androidx.compose.runtime.mutableFloatStateOf(hole.r / dm.density) }
    Card("Kamera konumu") {
        Text("Ada kamera deliğinden açılır. Yer tutmuyorsa elle ayarla; ayarlarken ekranın üstünde pembe bir halka belirir, onu kameraya hizala.",
            color = Color.Gray, fontSize = 13.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Otomatik algıla", color = Color.White, modifier = Modifier.padding(top = 12.dp))
            androidx.compose.material3.Switch(checked = auto.value, onCheckedChange = { on ->
                if (on) prefs.edit().putBoolean(H.AUTO, true).apply() else H.startManual(context)
                auto.value = on
            })
        }
        if (!auto.value) {
            SliderRow("Yatay", x.floatValue, 0f..1f, "%${(x.floatValue * 100).toInt()}") { x.floatValue = it; prefs.edit().putFloat(H.X, it).apply() }
            SliderRow("Dikey", y.floatValue, 0f..60f, "${y.floatValue.toInt()} dp") { y.floatValue = it; prefs.edit().putFloat(H.Y, it).apply() }
            SliderRow("Boyut", r.floatValue, 4f..30f, "${(r.floatValue * 2).toInt()} dp") { r.floatValue = it; prefs.edit().putFloat(H.R, it).apply() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { x.floatValue = 0.08f; prefs.edit().putFloat(H.X, 0.08f).apply() }) { Text("Sol") }
                OutlinedButton(onClick = { x.floatValue = 0.5f; prefs.edit().putFloat(H.X, 0.5f).apply() }) { Text("Orta") }
                OutlinedButton(onClick = { x.floatValue = 0.92f; prefs.edit().putFloat(H.X, 0.92f).apply() }) { Text("Sağ") }
            }
        } else {
            Text("Algılanan: merkez (${hole.cx.toInt()}, ${hole.cy.toInt()}) px · çap ${(hole.r * 2).toInt()} px", color = Color.Gray, fontSize = 12.sp)
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Color.White, modifier = Modifier.padding(top = 12.dp).width(56.dp))
        androidx.compose.material3.Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
        Text(shown, color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp).width(52.dp))
    }
}

private fun toast(c: android.content.Context, msg: String) = android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show()

/** Metin (dosya içeriği, düz JSON ya da "wavetheme:" kodu) → içe aktar; başarılıysa temayı seçer ve kimliğini döner */
fun importThemeText(c: android.content.Context, text: String): String? {
    val t = io.github.tunacode0.wavecard.core.ThemeStore.import(c, text)
    if (t == null) { toast(c, "Bu bir WaveCard teması değil"); return null }
    c.getSharedPreferences("wavecard", android.content.Context.MODE_PRIVATE).edit().putString("theme", t.id).apply()
    ProbeState.themesVersion.value++
    toast(c, "“${t.displayName}” eklendi ve seçildi")
    return t.id
}

fun importThemeFrom(c: android.content.Context, uri: Uri): String? {
    val text = runCatching { c.contentResolver.openInputStream(uri)?.use { it.readBytes().take(512_000).toByteArray().decodeToString() } }.getOrNull()
    if (text == null) { toast(c, "Dosya okunamadı"); return null }
    return importThemeText(c, text)
}

@Composable
private fun Card(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF1B1B22), RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        content()
    }
}

@Composable
private fun PermRow(label: String, ok: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text((if (ok) "✅ " else "⚪️ ") + label, color = Color.White, modifier = Modifier.weight(1f).padding(top = 10.dp))
        if (!ok) OutlinedButton(onClick = onClick) { Text("Aç") }
    }
}
