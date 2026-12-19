package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import org.json.JSONArray

object ThemeManager {
    private const val PREFS = "retro_prefs"
    private const val KEY_THEME = "lcd_theme"
    private const val KEY_PINS = "pins"
    private const val KEY_MODE = "color_mode"
    private const val KEY_CONTRAST = "contrast"
    private const val KEY_HIDE_BAR = "hide_bar"
    private const val KEY_RETRO = "retro_mode"
    private const val KEY_PAGES = "pages"
    private const val KEY_ICONS = "icons"
    const val MAX_PINS = 80 // apps on all Home pages together
    const val DEFAULT_HOME = 20 // apps Home shows before any is pinned

    data class Palette(
        val name: String,
        val bg: Int,
        val fg: Int,
        val dimT: Float = 0.45f,
        val accent: Int = fg
    ) {
        val isDark: Boolean get() = luma(bg) <= 140
        /** Secondary text and rules: fg blended toward bg. */
        val dim: Int get() = blend(fg, bg, dimT)
        /** Tertiary text for Ratio uppercase section labels. */
        val tertiary: Int get() = blend(fg, bg, 0.62f)
        /** Thin 0.5dp section divider in Modern (Ratio) mode. */
        val divider: Int get() = if (isDark) blend(bg, fg, 0.16f) else blend(bg, fg, 0.14f)
        /** Fill of cards/tiles in Modern mode. */
        val card: Int get() = if (isDark) blend(bg, fg, 0.06f) else blend(bg, fg, 0.08f)
        /** Translucent tile fill and stroke matching Ratio's tile_background. */
        val tileFill: Int get() = if (isDark) Color.argb(21, 255, 255, 255) else Color.argb(18, 0, 0, 0)
        val tileStroke: Int get() = if (isDark) Color.argb(32, 255, 255, 255) else Color.argb(28, 0, 0, 0)
        val dockBg: Int get() = if (isDark) Color.argb(210, 28, 28, 28) else Color.argb(225, 238, 238, 238)
        /** Text color on top of [accent] fills. */
        val onAccent: Int get() = if (luma(accent) > 140) parse("#0B0B0B") else parse("#F2F2F2")
        /** Accent legible as foreground text even on light surfaces. */
        val accentText: Int get() = if (isDark || luma(accent) <= 140) accent else parse("#9A7B00")
    }

    val themes: List<Palette> = listOf(
        Palette("Light", parse("#AEB592"), parse("#1D2419")),
        Palette("Dark", parse("#1C2119"), parse("#B4BE97")),
        Palette("Pea green", parse("#9EB46B"), parse("#1A2610")),
        Palette("Mint", parse("#6FE08B"), parse("#0B2A12")),
        Palette("Amber", parse("#2A1A06"), parse("#E8A93A")),
        Palette("Backlight", parse("#86D3C1"), parse("#0E2E2A")),
        Palette("Ice", parse("#C3D3E6"), parse("#1A2333")),
        Palette("Paper", parse("#ECE8DC"), parse("#1C1C1C")),
        Palette("Terminal", parse("#061A0C"), parse("#6FE08B")),
        Palette("Crash", parse("#0A10B0"), parse("#D8DCF5")),
        Palette("Pocket", parse("#C9CE85"), parse("#2A2E1E")),
        Palette("Ratio Dark", parse("#0B0B0B"), parse("#F2F2F2"), accent = parse("#FFFC33")),
        Palette("Ratio Focus", parse("#242424"), parse("#F2F2F2"), accent = parse("#FFFC33")),
        Palette("Ratio Light", parse("#D9D9D9"), parse("#0B0B0B"), accent = parse("#FFFC33")),
        Palette("Ratio Sun", parse("#FFFFFF"), parse("#0B0B0B"), accent = parse("#FFFC33"))
    )

    /** Colors: as the theme, swapped, or swapped between sunset and sunrise. */
    val modes = listOf("Normal", "Inverted", "Follow sun")

    fun themeIndex(context: Context): Int =
        prefs(context).getInt(KEY_THEME, themes.indexOfFirst { it.name == "Ratio Dark" }.coerceAtLeast(0))
            .coerceIn(0, themes.lastIndex)

    fun mode(context: Context): Int = prefs(context).getInt(KEY_MODE, 0).coerceIn(0, modes.lastIndex)

    /** 1 (soft) .. 5 (strong): how far secondary text is from the background. */
    fun contrast(context: Context): Int = prefs(context).getInt(KEY_CONTRAST, 3).coerceIn(1, 5)

    fun hideBar(context: Context): Boolean = prefs(context).getBoolean(KEY_HIDE_BAR, false)

    /** Retro terminal mode: VT323 pixel font, pixel glyphs and Terminal colors on top of the Modern card layout. */
    fun retro(context: Context): Boolean = prefs(context).getBoolean(KEY_RETRO, false)

    /** App icons in one color (Android monochrome icon, else grey), or as the apps draw them. */
    fun themedIcons(context: Context): Boolean = prefs(context).getBoolean(KEY_ICONS, true)
    fun saveThemedIcons(context: Context, on: Boolean) = put(context) { putBoolean(KEY_ICONS, on) }

    /** Sans text looks larger than VT323 at the same size, so the default sans layout scales sizes down. */
    fun textScale(context: Context): Float = if (retro(context)) 1f else 0.8f

    fun current(context: Context): Palette {
        val base = themes[themeIndex(context)]
        val inverted = when (mode(context)) {
            1 -> true
            2 -> Weather.isNight(context)
            else -> false
        }
        val p = if (inverted) base.copy(bg = base.fg, fg = base.bg) else base
        return p.copy(dimT = 0.75f - contrast(context) * 0.1f)
    }

    fun saveTheme(context: Context, index: Int) = put(context) { putInt(KEY_THEME, index.coerceIn(0, themes.lastIndex)) }
    fun saveMode(context: Context, mode: Int) = put(context) { putInt(KEY_MODE, mode) }
    fun saveContrast(context: Context, value: Int) = put(context) { putInt(KEY_CONTRAST, value.coerceIn(1, 5)) }
    fun saveHideBar(context: Context, hide: Boolean) = put(context) { putBoolean(KEY_HIDE_BAR, hide) }

    /** Switching Retro mode on picks Terminal (unless a non-Ratio palette is already chosen); off returns Ratio Dark from Terminal. */
    fun saveRetro(context: Context, on: Boolean) {
        put(context) { putBoolean(KEY_RETRO, on) }
        val name = themes[themeIndex(context)].name
        if (on && name.startsWith("Ratio")) {
            saveTheme(context, themes.indexOfFirst { it.name == "Terminal" }.coerceAtLeast(0))
        } else if (!on && name == "Terminal") {
            saveTheme(context, themes.indexOfFirst { it.name == "Ratio Dark" }.coerceAtLeast(0))
        }
    }

    /** Home pages, each an ordered list of app keys and widget ids (see [PageMath]). */
    fun pages(context: Context): List<List<String>> {
        val raw = prefs(context).getString(KEY_PAGES, null)
            // before pages: the widgets, then the pinned apps, on one page, as Home looked then
            ?: return listOf(PageMath.WIDGETS + prefs(context).getString(KEY_PINS, "")!!.split('|').filter { it.isNotEmpty() })
        return runCatching {
            val a = JSONArray(raw)
            PageMath.tidy((0 until a.length()).map { i -> a.getJSONArray(i).let { p -> (0 until p.length()).map { p.getString(it) } } })
        }.getOrDefault(listOf(PageMath.WIDGETS))
    }

    fun savePages(context: Context, pages: List<List<String>>) =
        put(context) { putString(KEY_PAGES, JSONArray(PageMath.tidy(pages).map { JSONArray(it) }).toString()) }

    /** Apps pinned to Home, page by page. */
    fun pins(context: Context): List<String> = PageMath.apps(pages(context))

    /** Toggles a pin (new pins go to the last page); returns true if the package is now pinned, false if unpinned or Home is full. */
    fun togglePin(context: Context, pkg: String): Boolean {
        val pages = pages(context)
        if (PageMath.pageOf(pages, pkg) >= 0) { savePages(context, PageMath.remove(pages, pkg)); return false }
        if (PageMath.apps(pages).size >= MAX_PINS) return false
        savePages(context, PageMath.move(pages, pkg, pages.lastIndex))
        return true
    }

    /** Pins every package not yet on Home, up to the limit, on the last page; returns how many were added. */
    fun pinAll(context: Context, pkgs: List<String>): Int {
        var pages = pages(context)
        val before = PageMath.apps(pages).size
        pkgs.forEach { if (PageMath.pageOf(pages, it) < 0 && PageMath.apps(pages).size < MAX_PINS) pages = PageMath.move(pages, it, pages.lastIndex) }
        savePages(context, pages)
        return PageMath.apps(pages).size - before
    }

    /** Moves a Home item up (-1) or down (+1) on its page. */
    fun movePin(context: Context, item: String, delta: Int) = savePages(context, PageMath.shift(pages(context), item, delta))

    /** Moves a Home item to page [to]; past the last page makes a new one. */
    fun moveToPage(context: Context, item: String, to: Int) = savePages(context, PageMath.move(pages(context), item, to))

    fun clearPins(context: Context) = savePages(context, pages(context).map { p -> p.filter(PageMath::isWidget) })

    /** Bar colors; dark status-bar icons on light backgrounds; optional hidden status bar. */
    fun applyWindow(activity: Activity, p: Palette) {
        val window = activity.window
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        val decor = window.decorView
        decor.systemUiVisibility = if (luma(p.bg) > 140) {
            decor.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        } else {
            decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
        val hide = hideBar(activity)
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let { if (hide) it.hide(WindowInsets.Type.statusBars()) else it.show(WindowInsets.Type.statusBars()) }
        } else {
            @Suppress("DEPRECATION")
            if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private inline fun put(context: Context, edit: android.content.SharedPreferences.Editor.() -> Unit) =
        prefs(context).edit().apply(edit).apply()

    fun luma(c: Int): Int = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

    fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    private fun parse(hex: String): Int = Color.parseColor(hex)
}
