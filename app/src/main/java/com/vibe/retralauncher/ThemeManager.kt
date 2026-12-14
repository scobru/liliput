package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.view.View
import kotlin.math.abs
import android.graphics.Color

object ThemeManager {
    private const val PREFS = "retro_prefs"
    const val KEY_THEME = "theme_index"
    const val KEY_ACCENT = "accent_color"
    private const val KEY_STYLE = "style"
    private const val KEY_PINS = "pins"

    data class Palette(
        val name: String,
        val bg: Int,
        val panel: Int,
        val fg: Int,
        val accent: Int,
        val dim: Int
    )

    val themes: List<Palette> = listOf(
        Palette("LCD GREEN", parse("#9BBC0F"), parse("#8BAC0F"), parse("#0F380F"), parse("#306230"), parse("#306230")),
        Palette("LCD DARK", parse("#0F380F"), parse("#1E4A1E"), parse("#9BBC0F"), parse("#C4E07A"), parse("#306230")),
        Palette("AMBER", parse("#140A00"), parse("#2A1500"), parse("#FFB000"), parse("#FFD060"), parse("#7A4A00")),
        Palette("ICE BLUE", parse("#081420"), parse("#0F2438"), parse("#8FD8FF"), parse("#C8ECFF"), parse("#2E6A8A")),
        Palette("MONO", parse("#000000"), parse("#161616"), parse("#F2F2F2"), parse("#FFFFFF"), parse("#666666")),
        Palette("SUNSET", parse("#20081A"), parse("#38102C"), parse("#FF9E6D"), parse("#FFC49B"), parse("#8A3A5E")),
        Palette("LIGHT", parse("#AEB592"), parse("#A2AA85"), parse("#1D2419"), parse("#1D2419"), parse("#5A6250")),
        Palette("DARK", parse("#1C2119"), parse("#2A3126"), parse("#B4BE97"), parse("#D2DBB4"), parse("#6B7560")),
        Palette("PEA GREEN", parse("#9EB46B"), parse("#91A85F"), parse("#1A2610"), parse("#1A2610"), parse("#4E6236")),
        Palette("MINT", parse("#6FE08B"), parse("#5FCF7B"), parse("#0B2A12"), parse("#0B2A12"), parse("#2F7A43"))
    )

    val accentChoices: List<Int> = listOf(
        parse("#9BBC0F"), parse("#FFB000"), parse("#FF5C5C"), parse("#FF8AC2"),
        parse("#8A7CFF"), parse("#5CD6FF"), parse("#7CFF6B"), parse("#FFFFFF")
    )

    fun current(context: Context): Palette {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val index = prefs.getInt(KEY_THEME, 0).coerceIn(0, themes.lastIndex)
        val theme = themes[index]
        val accent = prefs.getInt(KEY_ACCENT, theme.accent)
        // An accent close to the background would make selected items invisible.
        return if (prefs.contains(KEY_ACCENT) && abs(luma(accent) - luma(theme.bg)) >= 60) {
            theme.copy(accent = accent)
        } else {
            theme
        }
    }

    fun saveTheme(context: Context, index: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THEME, index.coerceIn(0, themes.lastIndex))
            .apply()
    }

    fun saveAccent(context: Context, color: Int?) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (color == null) editor.remove(KEY_ACCENT) else editor.putInt(KEY_ACCENT, color)
        editor.apply()
    }

    const val STYLE_CLASSIC = 0
    const val STYLE_LCD = 1
    val styles = listOf("CLASSIC", "LCD")

    fun style(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_STYLE, STYLE_CLASSIC)

    fun saveStyle(context: Context, style: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_STYLE, style).apply()
    }

    /** Ordered package names pinned to the LCD home grid. */
    fun pins(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PINS, "")!!
            .split('|').filter { it.isNotEmpty() }

    /** Toggles a pin; returns true if the package is now pinned. */
    fun togglePin(context: Context, pkg: String): Boolean {
        val list = pins(context).toMutableList()
        val pinned = if (list.remove(pkg)) false else { list.add(pkg); true }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PINS, list.joinToString("|")).apply()
        return pinned
    }

    /** Bar colors; dark status-bar icons on light backgrounds. */
    fun applyWindow(activity: Activity, p: Palette) {
        activity.window.statusBarColor = p.bg
        activity.window.navigationBarColor = p.bg
        val light = luma(p.bg) > 140
        val decor = activity.window.decorView
        decor.systemUiVisibility = if (light) {
            decor.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        } else {
            decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
    }

    private fun luma(c: Int): Int = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

    private fun parse(hex: String): Int = Color.parseColor(hex)
}
