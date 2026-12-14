package com.vibe.retralauncher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast

class SettingsActivity : Activity() {

    private lateinit var titleView: PixelTextView
    private lateinit var sectionTheme: PixelTextView
    private lateinit var sectionStyle: PixelTextView
    private lateinit var styleList: LinearLayout
    private val styleRows = mutableListOf<PixelTextView>()
    private lateinit var sectionAccent: PixelTextView
    private lateinit var sectionLauncher: PixelTextView
    private lateinit var themeList: LinearLayout
    private lateinit var accentRow: LinearLayout
    private lateinit var defaultLauncher: PixelTextView
    private lateinit var hint: PixelTextView
    private lateinit var softLeft: PixelTextView

    private val themeRows = mutableListOf<PixelTextView>()
    private val accentSwatches = mutableListOf<View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        titleView = findViewById(R.id.title)
        sectionTheme = findViewById(R.id.sectionTheme)
        sectionStyle = findViewById(R.id.sectionStyle)
        styleList = findViewById(R.id.styleList)
        sectionAccent = findViewById(R.id.sectionAccent)
        sectionLauncher = findViewById(R.id.sectionLauncher)
        themeList = findViewById(R.id.themeList)
        accentRow = findViewById(R.id.accentRow)
        defaultLauncher = findViewById(R.id.defaultLauncher)
        hint = findViewById(R.id.hint)
        softLeft = findViewById(R.id.softLeft)

        titleView.setScale(3)
        titleView.setText("SETTINGS")
        sectionStyle.setScale(2)
        sectionStyle.setText("HOME STYLE")
        sectionTheme.setScale(2)
        sectionTheme.setText("THEME")
        sectionAccent.setScale(2)
        sectionAccent.setText("ACCENT COLOR")
        sectionLauncher.setScale(2)
        sectionLauncher.setText("LAUNCHER")
        defaultLauncher.setScale(2)
        defaultLauncher.setText("SET AS DEFAULT")
        hint.setScale(1)
        hint.setText("OPENS SYSTEM LAUNCHER CHOOSER")
        softLeft.setScale(2)
        softLeft.setText("BACK")
        softLeft.setOnClickListener { finish() }

        defaultLauncher.setOnClickListener {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            startActivity(Intent.createChooser(home, "CHOOSE LAUNCHER"))
        }

        buildStyleList()
        buildThemeList()
        buildAccentRow()
    }

    private fun buildStyleList() {
        ThemeManager.styles.forEachIndexed { index, name ->
            val label = PixelTextView(this).apply {
                setScale(2)
                setText(name)
                val pad = dp(8)
                setPadding(pad, pad, pad, pad)
                setOnClickListener {
                    ThemeManager.saveStyle(this@SettingsActivity, index)
                    refreshSelection()
                }
            }
            styleList.addView(label)
            styleRows.add(label)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSelection()
    }

    private fun buildThemeList() {
        themeList.removeAllViews()
        themeRows.clear()
        ThemeManager.themes.forEachIndexed { index, theme ->
            val label = PixelTextView(this).apply {
                setScale(2)
                setText(theme.name)
            }
            val swatch = View(this).apply {
                val size = dp(22)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = dp(10)
                }
                setBackgroundColor(theme.bg)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pad = dp(8)
                setPadding(pad, pad, pad, pad)
                addView(swatch)
                addView(label)
                setOnClickListener {
                    ThemeManager.saveTheme(this@SettingsActivity, index)
                    refreshSelection()
                    Toast.makeText(this@SettingsActivity, theme.name, Toast.LENGTH_SHORT).show()
                }
            }
            themeList.addView(row)
            themeRows.add(label)
        }
    }

    private fun buildAccentRow() {
        accentRow.removeAllViews()
        accentSwatches.clear()
        val colors = ThemeManager.accentChoices + listOf(-1)
        colors.forEach { color ->
            if (color == -1) {
                val def = PixelTextView(this).apply {
                    setScale(1)
                    setText("DEF")
                    val pad = dp(6)
                    setPadding(pad, pad, pad, pad)
                }
                def.setOnClickListener {
                    ThemeManager.saveAccent(this, null)
                    refreshSelection()
                }
                accentRow.addView(def)
                accentSwatches.add(def)
            } else {
                val swatch = View(this).apply {
                    val size = dp(30)
                    layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        marginEnd = dp(8)
                    }
                    setBackgroundColor(color)
                    setOnClickListener {
                        ThemeManager.saveAccent(this@SettingsActivity, color)
                        refreshSelection()
                    }
                }
                accentRow.addView(swatch)
                accentSwatches.add(swatch)
            }
        }
    }

    private fun refreshSelection() {
        // Repaint everything: a theme/accent change alters background and text colors together.
        applyTheme()
        val p = ThemeManager.current(this)
        val themeIndex = getSharedPreferences("retro_prefs", MODE_PRIVATE)
            .getInt(ThemeManager.KEY_THEME, 0).coerceIn(0, ThemeManager.themes.lastIndex)
        themeRows.forEachIndexed { i, label ->
            if (i == themeIndex) {
                label.setPixelColor(p.accent)
                label.setText(">" + ThemeManager.themes[i].name)
            } else {
                label.setPixelColor(p.fg)
                label.setText(ThemeManager.themes[i].name)
            }
        }
        val style = ThemeManager.style(this)
        styleRows.forEachIndexed { i, label ->
            label.setPixelColor(if (i == style) p.accent else p.fg)
            label.setText((if (i == style) ">" else "") + ThemeManager.styles[i])
        }
        val hasAccent = getSharedPreferences("retro_prefs", MODE_PRIVATE).contains(ThemeManager.KEY_ACCENT)
        accentSwatches.forEachIndexed { i, swatch ->
            val selected = if (i == accentSwatches.lastIndex) !hasAccent else hasAccent &&
                ThemeManager.accentChoices.getOrNull(i) == p.accent
            swatch.alpha = if (selected) 1f else 0.35f
            (swatch as? PixelTextView)?.setPixelColor(p.fg)
        }
    }

    private fun applyTheme() {
        val p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        findViewById<View>(android.R.id.content).setBackgroundColor(p.bg)
        titleView.setPixelColor(p.fg)
        sectionTheme.setPixelColor(p.accent)
        sectionStyle.setPixelColor(p.accent)
        sectionAccent.setPixelColor(p.accent)
        sectionLauncher.setPixelColor(p.accent)
        hint.setPixelColor(p.dim)
        defaultLauncher.setPixelColor(p.accent)
        defaultLauncher.setBackgroundColor(p.panel)
        softLeft.setPixelColor(p.accent)
        softLeft.setBackgroundColor(p.panel)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
