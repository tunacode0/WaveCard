package io.github.tunacode0.wavecard.probe

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tunacode0.wavecard.R
import io.github.tunacode0.wavecard.core.BandLevels
import io.github.tunacode0.wavecard.core.L
import io.github.tunacode0.wavecard.core.Lang
import io.github.tunacode0.wavecard.core.Palette
import io.github.tunacode0.wavecard.core.ThemeLayout
import io.github.tunacode0.wavecard.core.ThemeSpec
import io.github.tunacode0.wavecard.core.ThemeStore
import io.github.tunacode0.wavecard.core.Updater
import io.github.tunacode0.wavecard.core.WaveEngine
import io.github.tunacode0.wavecard.island.CardRenderer
import io.github.tunacode0.wavecard.island.HoleConfig
import io.github.tunacode0.wavecard.island.LockPillController
import io.github.tunacode0.wavecard.island.NowPlaying
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.sin

// WaveCard ana ekranı (ayarlar). Tasarım dili: koyu zemin, simgenin pembe→mor→mavi geçişi tek vurgu rengi,
// canlı kart önizlemesi kahraman öğe, One UI / iOS ayarları gibi gruplu listeler, yumuşak yaylı geçişler.

private object WC {
    val bg = Color(0xFF08080C)
    val surface = Color(0xFF14141B)
    val surfaceHi = Color(0xFF1C1C25)
    val stroke = Color.White.copy(alpha = 0.07f)
    val text = Color(0xFFF4F4F8)
    val dim = Color(0xFF9696A6)
    val faint = Color(0xFF5E5E6E)
    val pink = Color(0xFFFF4F9E)
    val violet = Color(0xFF8C54FF)
    val blue = Color(0xFF3880FF)
    val green = Color(0xFF34D399)
    val amber = Color(0xFFFFB547)
    val accent = Brush.linearGradient(listOf(pink, violet, blue))
}

data class HomeActions(
    val onNotif: () -> Unit, val onA11y: () -> Unit, val onMic: () -> Unit, val onBattery: () -> Unit,
    val onAutostart: () -> Unit, val onAppInfo: () -> Unit, val onAudioTest: () -> Unit, val onCopy: () -> Unit,
)

@Composable
fun HomeScreen(actions: HomeActions, status: () -> ProbeActivity.Status) {
    // İzinleri saniyede bir yeniden oku (ayarlardan dönünce güncel olsun)
    var tick by remember { mutableLongStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    var turkish by remember { mutableStateOf(Lang.turkish) }
    // Dil değişince ekran yeniden kurulur ama kaydırma yeri korunur (dil seçimi sayfanın altında)
    val scroll = rememberScrollState()

    androidx.compose.runtime.key(turkish) {
        @Suppress("UNUSED_EXPRESSION") tick
        val st = status()
        val context = LocalContext.current
        val prefs = remember { context.getSharedPreferences("wavecard", Context.MODE_PRIVATE) }
        val themesVersion by ProbeState.themesVersion.collectAsState()
        var themeId by remember(themesVersion) { mutableStateOf(prefs.getString("theme", "wave") ?: "wave") }

        Box(Modifier.fillMaxSize().background(WC.bg)) {
            AmbientGlow()
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(scroll)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TopBar(active = st.notif && st.a11y)
                Hero(themeId, themesVersion)
                SetupCard(st, actions)

                SectionHeader(L("Appearance", "Görünüm"))
                ThemeStrip(themeId, themesVersion) { id -> themeId = id; prefs.edit().putString("theme", id).apply() }

                SectionHeader(L("Island", "Ada"))
                IslandGroup()

                SectionHeader(L("General", "Genel"))
                GeneralGroup(turkish, tick) { tr -> Lang.set(context, tr); turkish = tr }

                Diagnostics(actions)
                Footer()
            }
        }
    }
}

// MARK: Arka plan ışığı — simgenin renklerinde, çok yavaş gezinen iki yumuşak leke

@Composable
private fun AmbientGlow() {
    val t = rememberInfiniteTransition(label = "glow")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Reverse), label = "p")
    Canvas(Modifier.fillMaxWidth().height(520.dp)) {
        val w = size.width
        fun blob(c: Color, x: Float, y: Float, r: Float) = drawCircle(
            Brush.radialGradient(listOf(c.copy(alpha = 0.32f), c.copy(alpha = 0f)), center = Offset(x, y), radius = r), r, Offset(x, y))
        blob(WC.pink, w * (0.15f + 0.2f * p), 140f + 60f * p, w * 0.75f)
        blob(WC.blue, w * (0.95f - 0.25f * p), 260f - 40f * p, w * 0.7f)
        blob(WC.violet, w * 0.55f, 420f + 50f * sin(p * 3.14f), w * 0.55f)
    }
}

// MARK: Üst satır

@Composable
private fun TopBar(active: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(11.dp)).background(WC.accent), contentAlignment = Alignment.Center) {
            Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.size(56.dp))
        }
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text("WaveCard", color = WC.text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(L("for Android · beta", "Android için · beta"), color = WC.dim, fontSize = 13.sp)
        }
        StatusChip(active)
    }
}

@Composable
private fun StatusChip(active: Boolean) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val a by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "a")
    val c = if (active) WC.green else WC.amber
    Row(
        Modifier.clip(CircleShape).background(c.copy(alpha = 0.12f)).border(1.dp, c.copy(alpha = 0.25f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).alpha(if (active) a else 1f).clip(CircleShape).background(c))
        Text(if (active) L("Active", "Etkin") else L("Setup", "Kurulum"), color = c, fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 7.dp))
    }
}

// MARK: Kahraman: seçili temayla canlı kart

@Composable
private fun Hero(themeId: String, themesVersion: Int) {
    val context = LocalContext.current
    val spec = remember(themeId, themesVersion) { ThemeSpec.all(context).firstOrNull { it.id == themeId } ?: ThemeSpec.waveCard }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        LiveCard(spec, Modifier.fillMaxWidth())
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            HoldHint()
            Text(L("Hold the camera hole — or the cover on the lock screen", "Kamera deliğine — ya da kilit ekranında kapağa — basılı tut"),
                color = WC.dim, fontSize = 12.5.sp, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** Basılı tutmayı anlatan küçük halka: içteki nokta dolup boşalır */
@Composable
private fun HoldHint() {
    val t = rememberInfiniteTransition(label = "hold")
    val k by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Restart), label = "k")
    Canvas(Modifier.size(14.dp)) {
        drawCircle(WC.dim.copy(alpha = 0.5f), size.minDimension / 2, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f))
        drawCircle(WC.pink.copy(alpha = 1f - k), size.minDimension / 2 * (0.25f + 0.75f * k))
    }
}

/** Kartın kendisi (adadaki çizimin aynısı), gerçek zamanlı; çalan bir şey yoksa örnek şarkı */
@Composable
private fun LiveCard(spec: ThemeSpec, modifier: Modifier) {
    val context = LocalContext.current
    val engine = remember { WaveEngine() }
    val renderer = remember { CardRenderer(engine) }
    val np = remember {
        NowPlaying(context).apply {
            sample = DemoShots.track(0).copy(title = L("Your music, alive", "Müziğin canlansın"), artist = "WaveCard")
            onPalette = { p -> android.os.Handler(android.os.Looper.getMainLooper()).post { engine.setTargetColors(p) } }
        }
    }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        engine.beginReveal(SystemClock.uptimeMillis() / 1000.0)
        while (true) withFrameNanos { frame = it }
    }
    val glow = engine.colors.getOrNull(0)?.let { Color(it.argb()) } ?: WC.violet
    Box(
        modifier.aspectRatio(spec.layout.baseW / spec.layout.baseH)
            .drawBehind {
                // Yalnızca daire içinde, kenarda tamamen sönen ışık (dikdörtgen kenarı görünmez)
                val r = size.width * 0.62f
                val c = Offset(size.width / 2, size.height * 0.62f)
                drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.30f), glow.copy(alpha = 0.10f), Color.Transparent),
                    center = c, radius = r), r, c)
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            @Suppress("UNUSED_EXPRESSION") frame
            val t = SystemClock.uptimeMillis() / 1000.0
            np.refresh(t)
            val lv = if (np.isPlaying) WaveEngine.demoLevels(t) else BandLevels()
            engine.step(t, lv, 1.0, spec.flowSpeed)
            renderer.spec = spec
            drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                nc.save()
                nc.scale(size.width / spec.layout.baseW, size.height / spec.layout.baseH)
                renderer.draw(nc, np, t, floatArrayOf(1f, 1f, 1f), CardRenderer.Hit.None, null)
                nc.restore()
            }
        }
    }
}

// MARK: Başlarken (izinler)

private data class Step(val icon: ImageVector, val tint: Color, val title: String, val text: String, val done: Boolean, val optional: Boolean, val action: () -> Unit)

@Composable
private fun SetupCard(st: ProbeActivity.Status, a: HomeActions) {
    val steps = listOf(
        Step(Icons.Rounded.Notifications, WC.pink, L("Notification access", "Bildirim erişimi"),
            L("See what's playing in any music app", "Her müzik uygulamasında çalanı görür"), st.notif, false, a.onNotif),
        Step(Icons.Rounded.Accessibility, WC.violet, L("Accessibility › WaveCard Island", "Erişilebilirlik › WaveCard Island"),
            L("Draws the island and the lock screen bar. Doesn't read your screen.", "Adayı ve kilit ekranı çubuğunu çizer. Ekranını okumaz."), st.a11y, false, a.onA11y),
        Step(Icons.Rounded.Mic, WC.blue, L("Microphone", "Mikrofon"),
            L("Optional · waves follow the real audio. Nothing is recorded.", "İsteğe bağlı · dalgalar gerçek sese uyar. Kayıt yapılmaz."), st.mic, true, a.onMic),
        Step(Icons.Rounded.BatteryChargingFull, WC.green, L("Battery: no restrictions", "Pil: kısıtlama yok"),
            L("So the system doesn't stop the island", "Sistem adayı durdurmasın diye"), st.battery, true, a.onBattery),
    )
    val done = steps.count { it.done }
    val ready = steps.filter { !it.optional }.all { it.done }
    var open by remember { mutableStateOf(!ready) }
    val progress by animateFloatAsState(done / steps.size.toFloat(), spring(dampingRatio = 0.8f), label = "progress")

    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(24.dp)).background(WC.surface)
            .border(1.dp, WC.stroke, RoundedCornerShape(24.dp)),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(if (ready) L("You're all set", "Her şey hazır") else L("Get started", "Başlarken"),
                    color = WC.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(L("$done of ${steps.size} done", "${steps.size} adımdan $done tamam"), color = WC.dim, fontSize = 13.sp)
            }
            if (ready) Box(Modifier.size(30.dp).clip(CircleShape).background(WC.green.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, tint = WC.green, modifier = Modifier.size(18.dp))
            }
            val rot by animateFloatAsState(if (open) 180f else 0f, label = "rot")
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = WC.dim,
                modifier = Modifier.padding(start = 8.dp).rotated(rot))
        }
        // İlerleme çizgisi (vurgu geçişi)
        Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp).height(4.dp).clip(CircleShape).background(WC.surfaceHi)) {
            Box(Modifier.fillMaxWidth(progress).height(4.dp).clip(CircleShape).background(WC.accent))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(top = 8.dp, bottom = 8.dp)) {
                steps.forEach { s ->
                    ListRow(s.icon, s.tint, s.title, s.text) {
                        if (s.done) Icon(Icons.Rounded.Check, null, tint = WC.green, modifier = Modifier.size(22.dp))
                        else PillButton(L("Allow", "İzin ver"), filled = !s.optional, onClick = s.action)
                    }
                }
                Row(Modifier.padding(horizontal = 18.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextLink(L("Xiaomi autostart", "Xiaomi otomatik başlatma"), a.onAutostart)
                    TextLink(L("App info", "Uygulama bilgisi"), a.onAppInfo)
                }
            }
        }
        Spacer(Modifier.height(if (open) 4.dp else 14.dp))
    }
}

private fun Modifier.rotated(deg: Float) = this.graphicsLayer { rotationZ = deg }

/** Sayfanın 18 dp yan boşluğunu aşıp ekran kenarına kadar uzan (kaydırılabilir şerit) */
private fun Modifier.offsetEdgeToEdge() = this.layout { measurable, constraints ->
    val extra = (18 * density).toInt() * 2
    val p = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + extra, minWidth = constraints.minWidth + extra))
    layout(constraints.maxWidth, p.height) { p.place(-extra / 2, 0) }
}

// MARK: Temalar — her biri kartın gerçek küçük önizlemesi

@Composable
private fun ThemeStrip(selected: String, version: Int, onSelect: (String) -> Unit) {
    val context = LocalContext.current
    val themes = remember(version) { ThemeSpec.all(context) }
    val custom = remember(version) { ThemeStore.custom(context).map { it.id }.toSet() }
    val thumbs = remember { mutableStateMapOf<String, Bitmap>() }
    LaunchedEffect(version) {
        withContext(Dispatchers.Default) {
            val track = DemoShots.track(1)
            val pal = runCatching { Palette.extract(track.art) }.getOrDefault(Palette.fallback)
            for (t in themes) if (t.id !in thumbs) runCatching { thumbs[t.id] = renderThumb(context, t, track, pal) }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importThemeFrom(context, uri)?.let(onSelect)
    }
    LazyRow(
        Modifier.fillMaxWidth().padding(horizontal = 0.dp).offsetEdgeToEdge(),
        horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(horizontal = 18.dp),
    ) {
        items(themes, key = { it.id }) { t ->
            val on = t.id == selected
            val s by animateFloatAsState(if (on) 1f else 0.96f, spring(dampingRatio = 0.7f, stiffness = 400f), label = "s")
            Column(
                Modifier.width(152.dp).scale(s).combinedClickable(
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    onClick = { onSelect(t.id) },
                    onLongClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(android.content.ClipData.newPlainText("WaveCard", ThemeStore.shareCode(t)))
                        android.widget.Toast.makeText(context, L("Copied the code of “${t.displayName}”", "“${t.displayName}” kodu kopyalandı"),
                            android.widget.Toast.LENGTH_SHORT).show()
                    },
                ),
            ) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(t.layout.baseW / t.layout.baseH).clip(RoundedCornerShape(16.dp))
                        .then(if (on) Modifier.border(2.dp, WC.accent, RoundedCornerShape(16.dp)) else Modifier.border(1.dp, WC.stroke, RoundedCornerShape(16.dp)))
                        .background(WC.surfaceHi),
                ) {
                    thumbs[t.id]?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                }
                Row(Modifier.padding(top = 8.dp, start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(t.displayName, color = if (on) WC.text else WC.dim, fontSize = 14.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f))
                    if (t.id in custom) Text(L("Delete", "Sil"), color = WC.pink, fontSize = 12.sp, modifier = Modifier.clickable {
                        ThemeStore.delete(context, t.id); ProbeState.themesVersion.value++
                    })
                }
                Text(if (t.layout == ThemeLayout.oneUI) "One UI" else "WaveCard", color = WC.faint, fontSize = 11.5.sp, modifier = Modifier.padding(start = 2.dp))
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ToolButton(Icons.Rounded.FileOpen, L("Import .wavetheme", ".wavetheme içe aktar"), Modifier.weight(1f)) { picker.launch(arrayOf("*/*")) }
        ToolButton(Icons.Rounded.ContentPaste, L("Paste theme code", "Tema kodu yapıştır"), Modifier.weight(1f)) {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            importThemeText(context, text)?.let(onSelect)
        }
    }
    Text(L("Long-press a theme to copy its code — it opens on the Mac too.", "Temaya basılı tut: kodu kopyalanır — Mac'te de açılır."),
        color = WC.faint, fontSize = 12.sp, modifier = Modifier.padding(start = 4.dp))
}

/** Tema önizlemesi: kart, örnek şarkıyla bir kez çizilir (arka planda) */
private fun renderThumb(context: Context, spec: ThemeSpec, track: DemoTrack, pal: List<io.github.tunacode0.wavecard.core.Rgb>): Bitmap {
    val engine = WaveEngine()
    val r = CardRenderer(engine).apply { this.spec = spec }
    val np = NowPlaying(context).apply { applySampleNow(track, pal) }
    engine.snapColors(pal)
    val t0 = 1000.0
    engine.beginReveal(t0 - 5)
    var t = t0
    repeat(70) { t += 1 / 60.0; engine.step(t, WaveEngine.demoLevels(t), 1.0, spec.flowSpeed) }
    val w = 528; val h = (w * spec.layout.baseH / spec.layout.baseW).toInt()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    c.scale(w / spec.layout.baseW, h / spec.layout.baseH)
    r.draw(c, np, t, floatArrayOf(1f, 1f, 1f), CardRenderer.Hit.None, null)
    return bmp
}

// MARK: Ada grubu

@Composable
private fun IslandGroup() {
    val context = LocalContext.current
    val prefs = remember { HoleConfig.prefs(context) }
    var pill by remember { mutableStateOf(prefs.getBoolean(LockPillController.PREF, true)) }
    var auto by remember { mutableStateOf(prefs.getBoolean(HoleConfig.AUTO, true)) }
    Group {
        ListRow(Icons.Rounded.ScreenLockPortrait, WC.violet, L("Lock screen bar", "Kilit ekranı çubuğu"),
            L("Cover, song and controls while locked. Hold the cover to grow it into the card.",
                "Kilitliyken kapak, şarkı ve kontroller. Kapağa basılı tut → karta dönüşür.")) {
            WCSwitch(pill) { pill = it; prefs.edit().putBoolean(LockPillController.PREF, it).apply() }
        }
        Divider()
        ListRow(Icons.Rounded.CameraAlt, WC.pink, L("Find the camera automatically", "Kamerayı otomatik bul"),
            if (auto) L("Uses the cutout reported by your phone", "Telefonun bildirdiği kamera kesimini kullanır")
            else L("Line the pink ring up with your camera", "Pembe halkayı kameraya hizala")) {
            WCSwitch(auto) { on -> if (on) prefs.edit().putBoolean(HoleConfig.AUTO, true).apply() else HoleConfig.startManual(context); auto = on }
        }
        AnimatedVisibility(!auto, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            CameraManual()
        }
    }
}

@Composable
private fun CameraManual() {
    val context = LocalContext.current
    val prefs = remember { HoleConfig.prefs(context) }
    val dm = context.resources.displayMetrics
    val hole = remember { HoleConfig.current(context) }
    var x by remember { mutableFloatStateOf(hole.cx / dm.widthPixels) }
    var y by remember { mutableFloatStateOf(hole.cy / dm.density) }
    var r by remember { mutableFloatStateOf(hole.r / dm.density) }
    Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp)) {
        WCSlider(L("Across", "Yatay"), x, 0f..1f, "${(x * 100).toInt()}%") { x = it; prefs.edit().putFloat(HoleConfig.X, it).apply() }
        WCSlider(L("Down", "Dikey"), y, 0f..60f, "${y.toInt()} dp") { y = it; prefs.edit().putFloat(HoleConfig.Y, it).apply() }
        WCSlider(L("Size", "Boyut"), r, 4f..30f, "${(r * 2).toInt()} dp") { r = it; prefs.edit().putFloat(HoleConfig.R, it).apply() }
        Segmented(listOf(L("Left", "Sol"), L("Center", "Orta"), L("Right", "Sağ")),
            selected = when { x < 0.33f -> 0; x > 0.66f -> 2; else -> 1 }) { i ->
            x = listOf(0.08f, 0.5f, 0.92f)[i]; prefs.edit().putFloat(HoleConfig.X, x).apply()
        }
    }
}

// MARK: Genel grubu (dil + güncellemeler)

@Composable
private fun GeneralGroup(turkish: Boolean, tick: Long, onLanguage: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("wavecard", Context.MODE_PRIVATE) }
    var auto by remember { mutableStateOf(prefs.getBoolean(Updater.PREF_AUTO, true)) }
    val status by Updater.status.collectAsState()
    val available by Updater.available.collectAsState()
    val confirm by Updater.pendingConfirm.collectAsState()
    LaunchedEffect(confirm) { confirm?.let { i -> Updater.pendingConfirm.value = null; runCatching { context.startActivity(i) } } }
    val canInstall = remember(tick) { context.packageManager.canRequestPackageInstalls() }
    val notifOk = remember(tick) {
        Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    Group {
        ListRow(Icons.Rounded.Language, WC.blue, L("Language", "Dil"), null) {}
        Box(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp)) {
            Segmented(listOf("English", "Türkçe"), if (turkish) 1 else 0) { i -> onLanguage(i == 1) }
        }
        Divider()
        ListRow(Icons.Rounded.SystemUpdate, WC.green, L("Update automatically", "Otomatik güncelle"),
            L("Version ", "Sürüm ") + Updater.currentVersion(context) + if (status.isNotEmpty()) " · $status" else "") {
            WCSwitch(auto) { auto = it; prefs.edit().putBoolean(Updater.PREF_AUTO, it).apply() }
        }
        Row(Modifier.padding(start = 66.dp, end = 18.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(L("Check now", "Şimdi denetle"), filled = false) { Updater.check(context, userInitiated = true) }
            available?.let { r -> if (!auto) PillButton(L("Install ${r.version}", "${r.version} yükle"), filled = true) { Updater.downloadAndInstall(context, r) } }
        }
        if (!canInstall || !notifOk) {
            Divider()
            if (!canInstall) ListRow(Icons.Rounded.Download, WC.amber, L("Allow installing updates", "Güncelleme kurmaya izin ver"),
                L("“Install unknown apps” for WaveCard", "WaveCard için “bilinmeyen uygulamaları yükle”")) {
                PillButton(L("Allow", "İzin ver"), filled = true) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }
                }
            }
            if (!notifOk) ListRow(Icons.Rounded.NotificationsActive, WC.amber, L("Show download progress", "İndirme ilerlemesini göster"), L("Notification permission", "Bildirim izni")) {
                PillButton(L("Allow", "İzin ver"), filled = true) {
                    (context as? android.app.Activity)?.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 3)
                }
            }
        }
    }
}

// MARK: Tanılama (katlanır)

@Composable
private fun Diagnostics(a: HomeActions) {
    var open by remember { mutableStateOf(false) }
    val screen by ProbeState.screen.collectAsState()
    val cutout by ProbeState.cutout.collectAsState()
    val island by ProbeState.islandInfo.collectAsState()
    val audio by ProbeState.audio.collectAsState()
    val sessions by ProbeState.sessions.collectAsState()
    val log by ProbeState.log.collectAsState()
    Spacer(Modifier.height(8.dp))
    Group {
        ListRow(Icons.Rounded.BugReport, WC.faint, L("Diagnostics", "Tanılama"), L("For bug reports", "Hata bildirimi için"),
            onClick = { open = !open }) {
            val rot by animateFloatAsState(if (open) 180f else 0f, label = "rot")
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = WC.dim, modifier = Modifier.rotated(rot))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Mono(screen)
                Mono(L("Camera: ", "Kamera: ") + cutout.joinToString { it.toShortString() }.ifEmpty { "-" })
                Mono(L("Island: ", "Ada: ") + islandText(island))
                Mono(L("Sessions: ", "Oturumlar: ") + sessions.joinToString { "${it.pkg} (${it.state})" }.ifEmpty { "-" })
                Mono(L("Audio: ", "Ses: ") + audio.status.ifEmpty { L("not tested", "denenmedi") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    PillButton(if (audio.running) L("Listening…", "Dinleniyor…") else L("Audio test", "Ses testi"), filled = false, onClick = a.onAudioTest)
                    PillButton(L("Copy report", "Raporu kopyala"), filled = false, onClick = a.onCopy)
                }
                log.takeLast(12).reversed().forEach { Mono(it, faint = true) }
            }
        }
    }
}

@Composable
private fun Footer() {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("WaveCard " + Updater.currentVersion(context), color = WC.faint, fontSize = 12.sp)
        Text(L("Made by Tuna Büyükpınar · GPL-3.0", "Tuna Büyükpınar yaptı · GPL-3.0"), color = WC.faint, fontSize = 12.sp)
        Text("github.com/tunacode0/WaveCard", color = WC.violet.copy(alpha = 0.9f), fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp).clickable {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/tunacode0/WaveCard"))) }
            })
    }
}

// MARK: Yapı taşları

@Composable
private fun SectionHeader(text: String) {
    Text(text.uppercase(), color = WC.dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp,
        modifier = Modifier.padding(start = 6.dp, top = 18.dp, bottom = 2.dp))
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(WC.surface).border(1.dp, WC.stroke, RoundedCornerShape(24.dp))
            .padding(vertical = 4.dp),
    ) { content() }
}

@Composable
private fun Divider() {
    Box(Modifier.padding(start = 66.dp).fillMaxWidth().height(1.dp).background(WC.stroke))
}

@Composable
private fun ListRow(
    icon: ImageVector?, tint: Color, title: String, subtitle: String?,
    onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, tint = tint, modifier = Modifier.size(19.dp))
            else Box(Modifier.size(8.dp).clip(CircleShape).background(tint))
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, color = WC.text, fontSize = 15.5.sp, fontWeight = FontWeight.Medium)
            if (subtitle != null) Text(subtitle, color = WC.dim, fontSize = 12.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
        }
        trailing()
    }
}

@Composable
private fun WCSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked, onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = WC.violet, checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = WC.dim, uncheckedTrackColor = WC.surfaceHi, uncheckedBorderColor = WC.stroke,
        ),
    )
}

@Composable
private fun PillButton(text: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .then(if (filled) Modifier.background(WC.accent) else Modifier.background(WC.surfaceHi).border(1.dp, WC.stroke, CircleShape))
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
    ) { Text(text, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun ToolButton(icon: ImageVector, text: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.clip(RoundedCornerShape(16.dp)).background(WC.surface).border(1.dp, WC.stroke, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = WC.text, modifier = Modifier.size(18.dp))
        Text(text, color = WC.text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 10.dp))
    }
}

@Composable
private fun TextLink(text: String, onClick: () -> Unit) {
    Text(text, color = WC.violet, fontSize = 13.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(CircleShape).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp))
}

/** Kayan seçim göstergeli parçalı düğme (dil, kamera konumu) */
@Composable
private fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val pos by animateFloatAsState(selected.toFloat(), spring(dampingRatio = 0.78f, stiffness = 380f), label = "seg")
    Box(Modifier.fillMaxWidth().height(40.dp).clip(CircleShape).background(WC.surfaceHi).padding(3.dp)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth / options.size
            Box(Modifier.offset(x = w * pos).width(w).fillMaxSize().clip(CircleShape).background(WC.accent))
        }
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, o ->
                val c by animateColorAsState(if (i == selected) Color.White else WC.dim, label = "c")
                Box(Modifier.weight(1f).fillMaxSize().clip(CircleShape).clickable { onSelect(i) }, contentAlignment = Alignment.Center) {
                    Text(o, color = c, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun WCSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = WC.text, fontSize = 14.sp, modifier = Modifier.width(64.dp))
        Slider(value, onChange, Modifier.weight(1f), valueRange = range,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = WC.violet, inactiveTrackColor = WC.surfaceHi))
        Text(shown, color = WC.dim, fontSize = 12.sp, modifier = Modifier.width(56.dp).padding(start = 8.dp))
    }
}

@Composable
private fun Mono(text: String, faint: Boolean = false) {
    Text(text, color = if (faint) WC.faint else WC.dim, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 15.sp)
}
