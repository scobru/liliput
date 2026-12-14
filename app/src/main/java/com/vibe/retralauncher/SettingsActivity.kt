package com.vibe.retralauncher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

class SettingsActivity : Activity() {

    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Lcd.dp(this@SettingsActivity, 14)
            setPadding(pad, pad + Lcd.dp(this@SettingsActivity, 4), pad, pad)
        }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    /** Rebuilt from scratch on every change so every view always uses the current palette. */
    private fun render() {
        val p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        (root.parent as ScrollView).setBackgroundColor(p.bg)
        root.removeAllViews()
        root.addView(Lcd.header(this, p, "Settings"))

        val screen = Lcd.box(this, p, "Screen")
        screen.addView(Lcd.text(this, "Theme", 17f, p.fg).apply { setPadding(0, Lcd.dp(this@SettingsActivity, 6), 0, 0) })
        val selected = ThemeManager.themeIndex(this)
        ThemeManager.themes.forEachIndexed { i, theme ->
            val row = Lcd.row(this, p, (if (i == selected) "> " else "  ") + theme.name, "") {
                ThemeManager.saveTheme(this, i)
                render()
            }
            // Swatch of the palette itself: its background with its text color as border.
            val swatch = android.view.View(this).apply {
                background = Lcd.border(this@SettingsActivity, theme.fg).apply { setColor(theme.bg) }
            }
            val size = Lcd.dp(this, 18)
            row.addView(swatch, LinearLayout.LayoutParams(size * 2, size))
            screen.addView(row)
        }
        root.addView(screen)

        val pins = ThemeManager.pins(this).size
        val home = Lcd.box(this, p, "Home")
        home.addView(Lcd.row(this, p, "Apps", if (pins == 0) "first ${LcdHome.MAX_TILES}" else "$pins pinned >") {
            startActivity(Intent(this, AppListActivity::class.java))
        })
        if (pins > 0) {
            home.addView(Lcd.row(this, p, "Clear pins", "reset >") {
                ThemeManager.clearPins(this)
                Toast.makeText(this, "Pins cleared", Toast.LENGTH_SHORT).show()
                render()
            })
        }
        home.addView(Lcd.row(this, p, "Your phone", "Change home app >") {
            try {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (e: Exception) {
                val chooser = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                startActivity(Intent.createChooser(chooser, "Choose launcher"))
            }
        })
        home.addView(Lcd.row(this, p, "System settings", ">") {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        })
        root.addView(home)
    }
}
