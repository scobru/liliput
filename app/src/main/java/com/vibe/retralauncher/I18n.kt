package com.vibe.retralauncher

import android.content.Context
import java.util.Locale

/** Pure Kotlin localization helpers (JSON parsing, language resolution, placeholder formatting). */
object I18nMath {
    private val NATIVE_NAMES = mapOf(
        "en" to "English",
        "it" to "Italiano",
        "es" to "Español",
        "fr" to "Français",
        "de" to "Deutsch",
        "pt" to "Português",
        "nl" to "Nederlands",
        "pl" to "Polski",
        "ro" to "Română",
        "ru" to "Русский",
        "uk" to "Українська",
        "ja" to "日本語",
        "zh" to "中文",
        "ko" to "한국어",
        "ar" to "العربية"
    )
    private val PLACEHOLDER = Regex("\\{(\\d+)\\}")

    fun nativeName(code: String): String = NATIVE_NAMES[code.lowercase()]
        ?: Locale(code).getDisplayLanguage(Locale(code)).replaceFirstChar { it.uppercase() }

    fun resolveCode(pref: String, systemLang: String, available: Set<String>): String {
        if (pref.isBlank() || pref == "system") {
            val sys = systemLang.lowercase().substringBefore('-').substringBefore('_')
            return if (sys in available) sys else "en"
        }
        val clean = pref.lowercase()
        return if (clean == "en" || clean in available) clean else "en"
    }

    fun format(template: String, vararg args: Any?): String {
        if (args.isEmpty()) return template
        return PLACEHOLDER.replace(template) { m ->
            val idx = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            if (idx in args.indices) args[idx]?.toString().orEmpty() else m.value
        }
    }

    /** Parses a flat JSON object (`{"key": "value"}`) without relying on Android's org.json. */
    fun parseFlatJson(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        val n = raw.length
        fun skipWs() { while (i < n && raw[i].isWhitespace()) i++ }
        fun readString(): String? {
            skipWs()
            if (i >= n || raw[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = raw[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= n) return null
                        when (val e = raw[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > n) return null
                                val hex = raw.substring(i, i + 4).toIntOrNull(16) ?: return null
                                sb.append(hex.toChar())
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }
        skipWs()
        if (i >= n || raw[i] != '{') return emptyMap()
        i++
        while (i < n) {
            skipWs()
            if (i < n && raw[i] == '}') break
            val k = readString() ?: break
            skipWs()
            if (i >= n || raw[i] != ':') break
            i++
            val v = readString() ?: break
            out[k] = v
            skipWs()
            if (i < n && raw[i] == ',') { i++; continue }
            if (i < n && raw[i] == '}') break
        }
        return out
    }
}

/**
 * Lightweight runtime localization backed by `assets/lang/<code>.json` dictionaries.
 * Adding a new language only requires dropping `assets/lang/<code>.json`.
 */
object I18n {
    private const val PREFS = "retro_prefs"
    private const val KEY_LANG = "language"

    @Volatile private var cachedCodes: List<String>? = null
    @Volatile private var cachedLang: String? = null
    @Volatile private var cachedDict: Map<String, String> = emptyMap()

    fun preference(c: Context): String =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LANG, "system") ?: "system"

    fun setPreference(c: Context, code: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LANG, code).apply()
        cachedLang = null
    }

    fun availableCodes(c: Context): List<String> = cachedCodes ?: synchronized(this) {
        cachedCodes ?: run {
            val discovered = runCatching { c.assets.list("lang").orEmpty() }.getOrDefault(emptyArray())
                .filter { it.endsWith(".json") && !it.startsWith("_") }
                .map { it.removeSuffix(".json") }
                .filter { it != "en" }
                .sorted()
            (listOf("en") + discovered).also { cachedCodes = it }
        }
    }

    fun activeCode(c: Context): String {
        val codes = availableCodes(c).toSet()
        return I18nMath.resolveCode(preference(c), Locale.getDefault().language, codes)
    }

    fun locale(c: Context): Locale =
        if (preference(c) == "system") Locale.getDefault() else Locale(activeCode(c))

    fun currentLabel(c: Context): String {
        val pref = preference(c)
        return if (pref == "system") c.t("System ({0})", I18nMath.nativeName(activeCode(c)))
        else I18nMath.nativeName(activeCode(c))
    }

    fun options(c: Context): List<Pair<String, String>> {
        val sysCode = I18nMath.resolveCode("system", Locale.getDefault().language, availableCodes(c).toSet())
        val sys = "system" to c.t("System ({0})", I18nMath.nativeName(sysCode))
        return listOf(sys) + availableCodes(c).map { it to I18nMath.nativeName(it) }
    }

    private fun dict(c: Context): Map<String, String> {
        val code = activeCode(c)
        if (code == "en") return emptyMap()
        if (cachedLang == code) return cachedDict
        return synchronized(this) {
            if (cachedLang == code) cachedDict else {
                val loaded = runCatching {
                    c.assets.open("lang/$code.json").bufferedReader().use { I18nMath.parseFlatJson(it.readText()) }
                }.getOrDefault(emptyMap())
                cachedDict = loaded
                cachedLang = code
                loaded
            }
        }
    }

    fun tr(c: Context, key: String, vararg args: Any?): String {
        val tmpl = dict(c)[key] ?: key
        return I18nMath.format(tmpl, *args)
    }
}

fun Context.t(key: String, vararg args: Any?): String = I18n.tr(this, key, *args)
