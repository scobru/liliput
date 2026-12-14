package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.view.View

object ThemeManager {
    private const val PREFS = "retro_prefs"
    private const val KEY_THEME = "lcd_theme"
    private const val KEY_PINS = "pins"

    data class Palette(val name: String, val bg: Int, val fg: Int) {
        /** Secondary text and rules: fg blended 45% toward bg. */
        val dim: Int get() = blend(fg, bg, 0.45f)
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
        Palette("Pocket", parse("#C9CE85"), parse("#2A2E1E"))
    )

    fun themeIndex(context: Context): Int =
        prefs(context).getInt(KEY_THEME, 0).coerceIn(0, themes.lastIndex)

    fun current(context: Context): Palette = themes[themeIndex(context)]

    fun saveTheme(context: Context, index: Int) {
        prefs(context).edit().putInt(KEY_THEME, index.coerceIn(0, themes.lastIndex)).apply()
    }

    /** Ordered package names pinned to the home grid. */
    fun pins(context: Context): List<String> =
        prefs(context).getString(KEY_PINS, "")!!.split('|').filter { it.isNotEmpty() }

    /** Toggles a pin; returns true if the package is now pinned. */
    fun togglePin(context: Context, pkg: String): Boolean {
        val list = pins(context).toMutableList()
        val pinned = if (list.remove(pkg)) false else { list.add(pkg); true }
        prefs(context).edit().putString(KEY_PINS, list.joinToString("|")).apply()
        return pinned
    }

    fun clearPins(context: Context) {
        prefs(context).edit().remove(KEY_PINS).apply()
    }

    /** Bar colors; dark status-bar icons on light backgrounds. */
    fun applyWindow(activity: Activity, p: Palette) {
        activity.window.statusBarColor = p.bg
        activity.window.navigationBarColor = p.bg
        val decor = activity.window.decorView
        decor.systemUiVisibility = if (luma(p.bg) > 140) {
            decor.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        } else {
            decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun luma(c: Int): Int = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    private fun parse(hex: String): Int = Color.parseColor(hex)
}
