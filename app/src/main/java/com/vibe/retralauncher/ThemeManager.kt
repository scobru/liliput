package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager

object ThemeManager {
    private const val PREFS = "retro_prefs"
    private const val KEY_THEME = "lcd_theme"
    private const val KEY_PINS = "pins"
    private const val KEY_MODE = "color_mode"
    private const val KEY_CONTRAST = "contrast"
    private const val KEY_HIDE_BAR = "hide_bar"
    private const val KEY_STYLE = "style"
    const val MAX_PINS = 40

    data class Palette(val name: String, val bg: Int, val fg: Int, val dimT: Float = 0.45f) {
        /** Secondary text and rules: fg blended toward bg. */
        val dim: Int get() = blend(fg, bg, dimT)
        /** Fill of the rounded cards in the Modern style: near white on light backgrounds, a lifted grey on dark. */
        val card: Int get() = if (luma(bg) > 140) blend(bg, Color.WHITE, 0.85f) else blend(bg, fg, 0.1f)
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
        Palette("One UI Light", parse("#F2F2F2"), parse("#111111")),
        Palette("One UI Dark", parse("#000000"), parse("#F5F5F5"))
    )

    /** Retro: VT323, pixel glyphs, 1px borders. Modern: system sans, app icons, rounded cards (after Samsung's One UI). */
    val styles = listOf("Retro", "Modern")

    /** Colors: as the theme, swapped, or swapped between sunset and sunrise. */
    val modes = listOf("Normal", "Inverted", "Follow sun")

    fun themeIndex(context: Context): Int =
        prefs(context).getInt(KEY_THEME, 0).coerceIn(0, themes.lastIndex)

    fun mode(context: Context): Int = prefs(context).getInt(KEY_MODE, 0).coerceIn(0, modes.lastIndex)

    /** 1 (soft) .. 5 (strong): how far secondary text is from the background. */
    fun contrast(context: Context): Int = prefs(context).getInt(KEY_CONTRAST, 3).coerceIn(1, 5)

    fun hideBar(context: Context): Boolean = prefs(context).getBoolean(KEY_HIDE_BAR, false)

    fun modern(context: Context): Boolean = prefs(context).getInt(KEY_STYLE, 0) == 1

    /** Sans text looks larger than VT323 at the same size, so Modern scales every size down. */
    fun textScale(context: Context): Float = if (modern(context)) 0.8f else 1f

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

    /** Switching to Modern also picks One UI Light, unless a One UI palette is already chosen. */
    fun saveStyle(context: Context, style: Int) {
        put(context) { putInt(KEY_STYLE, style) }
        if (style == 1 && !themes[themeIndex(context)].name.startsWith("One UI")) saveTheme(context, themes.indexOfFirst { it.name == "One UI Light" })
    }

    /** Ordered package names pinned to the home grid. */
    fun pins(context: Context): List<String> =
        prefs(context).getString(KEY_PINS, "")!!.split('|').filter { it.isNotEmpty() }

    private fun savePins(context: Context, list: List<String>) = put(context) { putString(KEY_PINS, list.joinToString("|")) }

    /** Toggles a pin; returns true if the package is now pinned, false if unpinned or Home is full. */
    fun togglePin(context: Context, pkg: String): Boolean {
        val list = pins(context).toMutableList()
        val pinned = when {
            list.remove(pkg) -> false
            list.size >= MAX_PINS -> false
            else -> { list.add(pkg); true }
        }
        savePins(context, list)
        return pinned
    }

    /** Pins every package not yet on Home, up to the limit; returns how many were added. */
    fun pinAll(context: Context, pkgs: List<String>): Int {
        val list = pins(context).toMutableList()
        val before = list.size
        pkgs.filter { it !in list }.forEach { if (list.size < MAX_PINS) list.add(it) }
        savePins(context, list)
        return list.size - before
    }

    /** Moves a pinned package up (-1) or down (+1) in the Home order. */
    fun movePin(context: Context, pkg: String, delta: Int) {
        val list = pins(context).toMutableList()
        val i = list.indexOf(pkg)
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        list[i] = list[j].also { list[j] = pkg }
        savePins(context, list)
    }

    fun clearPins(context: Context) = put(context) { remove(KEY_PINS) }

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
