package io.github.tunacode0.wavecard.core

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Kullanıcının içe aktardığı temalar (.wavetheme dosyası ya da "wavetheme:…" kodu).
 * Biçim Mac ile birebir aynı: Mac'te paylaşılan kod/dosya burada, buradaki Mac'te açılır.
 */
object ThemeStore {
    private const val KEY = "custom_themes"
    private const val PREFIX = "wavetheme:"
    /** Tema listesi değişince artar (ThemeSpec.all önbelleği için) */
    @Volatile var version = 0; private set

    private fun prefs(c: Context) = c.getSharedPreferences("wavecard", Context.MODE_PRIVATE)

    fun custom(c: Context): List<ThemeSpec> {
        val arr = runCatching { JSONArray(prefs(c).getString(KEY, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { runCatching { ThemeSpec.decodeLenient(arr.getString(it)) }.getOrNull() }
    }

    fun isCustom(c: Context, id: String) = custom(c).any { it.id == id }

    /** Dosya içeriği, düz JSON ya da "wavetheme:" kodu → kaydedilen tema; tanınmazsa null */
    fun import(c: Context, text: String): ThemeSpec? {
        val json = decodeShare(text) ?: return null
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (!o.has("layout") && !o.has("waveColors") && !o.has("background")) return null   // tema değil
        val existing = ThemeSpec.builtIns.map { it.id }.toSet() + custom(c).map { it.id }
        var id = o.optString("id", "")
        if (id.isEmpty() || id in existing) id = "custom-" + UUID.randomUUID().toString().take(8)
        o.put("id", id)
        if (o.optString("name", "").isEmpty()) o.put("name", L("My Theme", "Temam"))
        val spec = runCatching { ThemeSpec.decodeLenient(o.toString()) }.getOrNull() ?: return null
        val arr = runCatching { JSONArray(prefs(c).getString(KEY, "[]")) }.getOrDefault(JSONArray())
        arr.put(o.toString())
        prefs(c).edit().putString(KEY, arr.toString()).apply()
        version++
        return spec
    }

    fun delete(c: Context, id: String) {
        val arr = runCatching { JSONArray(prefs(c).getString(KEY, "[]")) }.getOrDefault(JSONArray())
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val s = arr.getString(i)
            if (runCatching { JSONObject(s).optString("id") }.getOrNull() != id) kept.put(s)
        }
        prefs(c).edit().putString(KEY, kept.toString()).apply()
        version++
        if (prefs(c).getString("theme", "") == id) prefs(c).edit().putString("theme", ThemeSpec.waveCard.id).apply()
    }

    /** Mac'teki shareCode: kimlik boş, JSON base64 */
    fun shareCode(t: ThemeSpec): String {
        val o = ThemeSpec.toJson(t).put("id", "")
        return PREFIX + Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP)
    }

    fun fileContents(t: ThemeSpec): String = ThemeSpec.toJson(t).toString(2)

    private fun decodeShare(text: String): String? {
        val t = text.trim()
        val at = t.indexOf(PREFIX)
        if (at >= 0) {
            val code = t.substring(at + PREFIX.length).trim().takeWhile { !it.isWhitespace() }
            return runCatching { String(Base64.decode(code, Base64.DEFAULT)) }.getOrNull()
        }
        return if (t.startsWith("{")) t else null
    }
}
