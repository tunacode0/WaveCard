package io.github.tunacode0.wavecard.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

// Mac'teki ThemeSpec'in birebir karşılığı. `.wavetheme` (JSON) dosyaları iki platformda da aynı.

enum class ThemeLayout(val baseW: Float, val baseH: Float) { wave(540f, 310f), oneUI(603f, 250f) }
enum class WaveDrawStyle { line, filled, both }
enum class FlowDirection { right, left, still }
enum class BackgroundStyle { mesh, artSharp, artBlurred, glass, solid, gradient;
    val usesArtwork get() = this == artSharp || this == artBlurred }
enum class FontStyle { standard, rounded, serif, mono }
enum class ButtonShape { circle, plain }
enum class CardScale(val factor: Float) { small(0.85f), medium(1f), large(1.18f) }

/** Tutamak tabanı (%100 = kullanıcının belirlediği boyut) */
object ThumbScale { const val size = 0.844; const val ring = 1.43 }

sealed class ColorSource {
    data object Album : ColorSource()
    data class AlbumHarmony(val harmony: Harmony) : ColorSource()
    data class Custom(val rgb: Rgb) : ColorSource()
}

data class ThemeSpec(
    val id: String,
    val name: String,
    val layout: ThemeLayout,
    val waveStyle: WaveDrawStyle,
    val lineWidth: Double,
    val waveHeight: Double,
    val flowSpeed: Double,
    val flowDirection: FlowDirection,
    val visibleWaves: List<Boolean>,
    val ghostWaves: Boolean,
    val waveColors: List<ColorSource>,
    val thumbColor: ColorSource,
    val background: BackgroundStyle,
    val backgroundBlur: Double,
    val backgroundDim: Double,
    val backgroundColor1: Rgb,
    val backgroundColor2: Rgb,
    val grain: Double,
    val cardScale: CardScale,
    val cornerRadius: Double,
    val borderOpacity: Double,
    val shadow: Double,
    val thumbSize: Double,
    val thumbRing: Double,
    val glow: Double,
    val fontStyle: FontStyle,
    val showArtist: Boolean,
    val showAppLogo: Boolean,
    val showLegend: Boolean,
    val showOutput: Boolean,
    val showShuffle: Boolean,
    val showAdd: Boolean,
    val buttonShape: ButtonShape,
) {
    fun waveColor(i: Int, palette: List<Rgb>): Rgb = when (val c = waveColors.getOrNull(i)) {
        null, ColorSource.Album -> palette[minOf(i, palette.size - 1)]
        is ColorSource.AlbumHarmony -> c.harmony.colors(palette[0])[minOf(i, 3)]
        is ColorSource.Custom -> c.rgb
    }

    fun thumbColor(palette: List<Rgb>): Rgb = when (val c = thumbColor) {
        ColorSource.Album -> palette[0]
        is ColorSource.AlbumHarmony -> c.harmony.colors(palette[0])[0]
        is ColorSource.Custom -> c.rgb
    }

    val displayName: String get() = when (id) {
        "sunset" -> L("Sunset", "Gün Batımı")
        "ocean" -> L("Ocean", "Okyanus")
        else -> name
    }

    companion object {
        val waveCard = ThemeSpec(
            id = "wave", name = "WaveCard", layout = ThemeLayout.wave,
            waveStyle = WaveDrawStyle.line, lineWidth = 1.0, waveHeight = 1.0, flowSpeed = 1.0, flowDirection = FlowDirection.right,
            visibleWaves = listOf(true, true, true, true), ghostWaves = true,
            waveColors = List(4) { ColorSource.Album }, thumbColor = ColorSource.Album,
            background = BackgroundStyle.mesh, backgroundBlur = 18.0, backgroundDim = 0.32,
            backgroundColor1 = Rgb(0.10, 0.08, 0.16), backgroundColor2 = Rgb(0.02, 0.02, 0.05), grain = 0.5,
            cardScale = CardScale.small, cornerRadius = 34.0, borderOpacity = 0.1, shadow = 0.55,
            thumbSize = 1.0, thumbRing = 1.0, glow = 1.0,
            fontStyle = FontStyle.standard, showArtist = true, showAppLogo = true, showLegend = false, showOutput = false,
            showShuffle = false, showAdd = false, buttonShape = ButtonShape.plain,
        )

        val oneUI = ThemeSpec(
            id = "oneui", name = "One UI", layout = ThemeLayout.oneUI,
            waveStyle = WaveDrawStyle.filled, lineWidth = 1.0, waveHeight = 1.0, flowSpeed = 1.0, flowDirection = FlowDirection.right,
            visibleWaves = listOf(true, true, true, true), ghostWaves = false,
            waveColors = listOf(
                ColorSource.Album,
                ColorSource.Custom(Rgb(0.94, 0.33, 0.86)),
                ColorSource.Custom(Rgb(0.27, 0.42, 1.00)),
                ColorSource.Custom(Rgb(0.50, 0.30, 1.00)),
            ),
            thumbColor = ColorSource.Album,
            background = BackgroundStyle.artSharp, backgroundBlur = 0.0, backgroundDim = 0.45,
            backgroundColor1 = Rgb(0.08, 0.08, 0.12), backgroundColor2 = Rgb(0.0, 0.0, 0.0), grain = 0.0,
            cardScale = CardScale.small, cornerRadius = 50.0, borderOpacity = 0.0, shadow = 0.5,
            thumbSize = 1.0, thumbRing = 1.0, glow = 1.0,
            fontStyle = FontStyle.standard, showArtist = true, showAppLogo = true, showLegend = false, showOutput = true,
            showShuffle = true, showAdd = true, buttonShape = ButtonShape.circle,
        )

        val neon = waveCard.copy(
            id = "neon", name = "Neon", waveStyle = WaveDrawStyle.line, lineWidth = 1.3, glow = 1.6,
            background = BackgroundStyle.solid, backgroundColor1 = Rgb(0.02, 0.02, 0.04), backgroundDim = 0.0,
            waveColors = listOf(Rgb(0.1, 0.95, 1.0), Rgb(1.0, 0.2, 0.8), Rgb(1.0, 0.9, 0.2), Rgb(0.55, 0.3, 1.0)).map { ColorSource.Custom(it) },
            thumbColor = ColorSource.Custom(Rgb(0.1, 0.95, 1.0)), cornerRadius = 24.0, borderOpacity = 0.16,
        )

        val minimal = waveCard.copy(
            id = "minimal", name = "Minimal", waveStyle = WaveDrawStyle.line, lineWidth = 0.7, glow = 0.0,
            background = BackgroundStyle.glass, backgroundDim = 0.12, visibleWaves = listOf(true, true, false, false),
            waveColors = listOf(Rgb(0.96, 0.96, 0.98), Rgb(0.7, 0.7, 0.76), Rgb(0.55, 0.55, 0.6), Rgb(0.4, 0.4, 0.45)).map { ColorSource.Custom(it) },
            thumbColor = ColorSource.Custom(Rgb(1.0, 1.0, 1.0)), thumbRing = 0.0, thumbSize = 0.8,
            fontStyle = FontStyle.rounded, cornerRadius = 28.0, borderOpacity = 0.12, shadow = 0.3, showAppLogo = false,
        )

        val sunset = oneUI.copy(
            id = "sunset", name = "Gün Batımı", background = BackgroundStyle.gradient,
            backgroundColor1 = Rgb(0.38, 0.09, 0.2), backgroundColor2 = Rgb(0.05, 0.02, 0.08), backgroundDim = 0.0,
            waveColors = listOf(Rgb(1.0, 0.55, 0.2), Rgb(1.0, 0.3, 0.5), Rgb(1.0, 0.8, 0.3), Rgb(0.95, 0.25, 0.25)).map { ColorSource.Custom(it) },
            thumbColor = ColorSource.Custom(Rgb(1.0, 0.55, 0.2)), grain = 0.4,
        )

        val ocean = waveCard.copy(
            id = "ocean", name = "Okyanus", waveStyle = WaveDrawStyle.both, glow = 0.8,
            background = BackgroundStyle.gradient, backgroundColor1 = Rgb(0.02, 0.14, 0.28), backgroundColor2 = Rgb(0.0, 0.03, 0.08), backgroundDim = 0.0,
            waveColors = listOf(Rgb(0.2, 0.85, 0.85), Rgb(0.25, 0.5, 1.0), Rgb(0.55, 0.95, 0.9), Rgb(0.35, 0.35, 0.95)).map { ColorSource.Custom(it) },
            thumbColor = ColorSource.Custom(Rgb(0.2, 0.85, 0.85)), fontStyle = FontStyle.rounded, flowSpeed = 0.8,
        )

        val retro = waveCard.copy(
            id = "retro", name = "Retro", waveStyle = WaveDrawStyle.line, lineWidth = 1.1, glow = 1.2,
            background = BackgroundStyle.solid, backgroundColor1 = Rgb(0.02, 0.05, 0.03), backgroundDim = 0.0,
            waveColors = listOf(Rgb(0.3, 1.0, 0.45), Rgb(0.2, 0.8, 0.35), Rgb(0.55, 1.0, 0.6), Rgb(0.15, 0.6, 0.3)).map { ColorSource.Custom(it) },
            thumbColor = ColorSource.Custom(Rgb(0.3, 1.0, 0.45)), thumbRing = 0.0,
            fontStyle = FontStyle.mono, cornerRadius = 12.0, borderOpacity = 0.22, showAppLogo = false,
        )

        val builtIns = listOf(waveCard, oneUI, neon, minimal, sunset, ocean, retro)

        /** Hazır + uygulamayla gelen yaratıcı temalar (assets/themes/ *.wavetheme) + kullanıcının içe aktardıkları */
        fun all(context: Context): List<ThemeSpec> {
            cache?.let { (v, list) -> if (v == ThemeStore.version) return list }
            val extra = context.assets.list("themes").orEmpty().sorted().mapNotNull { file ->
                runCatching { decodeLenient(context.assets.open("themes/$file").bufferedReader().readText()) }.getOrNull()
            }
            val list = builtIns + extra + ThemeStore.custom(context)
            cache = ThemeStore.version to list
            return list
        }

        /** (ThemeStore sürümü, liste): içe aktarma/silme olunca yenilenir */
        @Volatile private var cache: Pair<Int, List<ThemeSpec>>? = null

        /** Eksik alanlar hazır temadan tamamlanır (Mac'teki decodeLenient ile aynı davranış) */
        fun decodeLenient(json: String): ThemeSpec {
            val o = JSONObject(json)
            val layout = enumOr(o, "layout", ThemeLayout.wave)
            val base = if (layout == ThemeLayout.oneUI) oneUI else waveCard
            fun d(key: String, def: Double) = if (o.has(key)) o.optDouble(key, def) else def
            fun b(key: String, def: Boolean) = if (o.has(key)) o.optBoolean(key, def) else def
            fun rgb(key: String, def: Rgb) = o.optJSONArray(key)?.let { rgbOf(it) } ?: def
            return base.copy(
                id = o.optString("id", base.id), name = o.optString("name", base.name), layout = layout,
                waveStyle = enumOr(o, "waveStyle", base.waveStyle),
                lineWidth = d("lineWidth", base.lineWidth), waveHeight = d("waveHeight", base.waveHeight),
                flowSpeed = d("flowSpeed", base.flowSpeed), flowDirection = enumOr(o, "flowDirection", base.flowDirection),
                visibleWaves = o.optJSONArray("visibleWaves")?.let { a -> List(4) { a.optBoolean(it, true) } } ?: base.visibleWaves,
                ghostWaves = b("ghostWaves", base.ghostWaves),
                waveColors = o.optJSONArray("waveColors")?.let { a -> List(a.length()) { colorSource(a.getJSONObject(it)) } } ?: base.waveColors,
                thumbColor = o.optJSONObject("thumbColor")?.let { colorSource(it) } ?: base.thumbColor,
                background = enumOr(o, "background", base.background),
                backgroundBlur = d("backgroundBlur", base.backgroundBlur), backgroundDim = d("backgroundDim", base.backgroundDim),
                backgroundColor1 = rgb("backgroundColor1", base.backgroundColor1), backgroundColor2 = rgb("backgroundColor2", base.backgroundColor2),
                grain = d("grain", base.grain), cardScale = enumOr(o, "cardScale", base.cardScale),
                cornerRadius = d("cornerRadius", base.cornerRadius), borderOpacity = d("borderOpacity", base.borderOpacity),
                shadow = d("shadow", base.shadow), thumbSize = d("thumbSize", base.thumbSize),
                thumbRing = d("thumbRing", base.thumbRing), glow = d("glow", base.glow),
                fontStyle = enumOr(o, "fontStyle", base.fontStyle),
                showArtist = b("showArtist", base.showArtist), showAppLogo = b("showAppLogo", base.showAppLogo),
                showLegend = b("showLegend", base.showLegend), showOutput = b("showOutput", base.showOutput),
                showShuffle = b("showShuffle", base.showShuffle), showAdd = b("showAdd", base.showAdd),
                buttonShape = enumOr(o, "buttonShape", base.buttonShape),
            )
        }

        /** Mac ile aynı JSON (Swift Codable biçimi) */
        fun toJson(t: ThemeSpec): JSONObject {
            fun arr(c: Rgb) = JSONArray().put(c.r).put(c.g).put(c.b)
            fun src(c: ColorSource): JSONObject = when (c) {
                ColorSource.Album -> JSONObject().put("album", JSONObject())
                is ColorSource.AlbumHarmony -> JSONObject().put("albumHarmony", JSONObject().put("_0", c.harmony.name))
                is ColorSource.Custom -> JSONObject().put("custom", JSONObject().put("_0", arr(c.rgb)))
            }
            return JSONObject().apply {
                put("id", t.id); put("name", t.name); put("layout", t.layout.name)
                put("waveStyle", t.waveStyle.name); put("lineWidth", t.lineWidth); put("waveHeight", t.waveHeight)
                put("flowSpeed", t.flowSpeed); put("flowDirection", t.flowDirection.name)
                put("visibleWaves", JSONArray(t.visibleWaves)); put("ghostWaves", t.ghostWaves)
                put("waveColors", JSONArray(t.waveColors.map { src(it) })); put("thumbColor", src(t.thumbColor))
                put("background", t.background.name); put("backgroundBlur", t.backgroundBlur); put("backgroundDim", t.backgroundDim)
                put("backgroundColor1", arr(t.backgroundColor1)); put("backgroundColor2", arr(t.backgroundColor2))
                put("grain", t.grain); put("cardScale", t.cardScale.name); put("cornerRadius", t.cornerRadius)
                put("borderOpacity", t.borderOpacity); put("shadow", t.shadow); put("thumbSize", t.thumbSize)
                put("thumbRing", t.thumbRing); put("glow", t.glow); put("fontStyle", t.fontStyle.name)
                put("showArtist", t.showArtist); put("showAppLogo", t.showAppLogo); put("showLegend", t.showLegend)
                put("showOutput", t.showOutput); put("showShuffle", t.showShuffle); put("showAdd", t.showAdd)
                put("buttonShape", t.buttonShape.name)
            }
        }

        private fun rgbOf(a: JSONArray) = Rgb(a.optDouble(0, 0.0), a.optDouble(1, 0.0), a.optDouble(2, 0.0))

        /** Swift'in enum kodlaması: {"album":{}} · {"albumHarmony":{"_0":"triadic"}} · {"custom":{"_0":[r,g,b]}} */
        private fun colorSource(o: JSONObject): ColorSource = when {
            o.has("custom") -> o.getJSONObject("custom").optJSONArray("_0")?.let { ColorSource.Custom(rgbOf(it)) } ?: ColorSource.Album
            o.has("albumHarmony") -> runCatching {
                ColorSource.AlbumHarmony(Harmony.valueOf(o.getJSONObject("albumHarmony").getString("_0")))
            }.getOrDefault(ColorSource.Album)
            else -> ColorSource.Album
        }

        private inline fun <reified E : Enum<E>> enumOr(o: JSONObject, key: String, def: E): E =
            runCatching { enumValueOf<E>(o.getString(key)) }.getOrDefault(def)
    }
}

/** Uygulama dili: varsayılan İngilizce, ayarlardan Türkçe (Mac'teki L ile aynı kullanım) */
fun L(en: String, tr: String): String = if (!Lang.forceEnglish && Lang.turkish) tr else en

object Lang {
    const val PREF = "language"
    /** Seçili dil Türkçe mi (ilk açılışta İngilizce) */
    @Volatile var turkish = false
        private set
    /** README ekran görüntüleri İngilizce olsun diye (yalnızca adb ile açılan görüntü modunda) */
    @Volatile var forceEnglish = false

    fun load(c: Context) {
        turkish = c.getSharedPreferences("wavecard", Context.MODE_PRIVATE).getString(PREF, "en") == "tr"
    }

    fun set(c: Context, tr: Boolean) {
        turkish = tr
        c.getSharedPreferences("wavecard", Context.MODE_PRIVATE).edit().putString(PREF, if (tr) "tr" else "en").apply()
    }
}
