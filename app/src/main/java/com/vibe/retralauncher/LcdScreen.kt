package com.vibe.retralauncher

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONArray

/** Base for the built-in mini apps: themed "< Title" screen rebuilt by [render]. */
abstract class LcdScreen : Activity() {
    protected lateinit var root: LinearLayout
    protected var p: ThemeManager.Palette = ThemeManager.themes[0]
    protected abstract val screenTitle: String
    protected open val scrolls = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Lcd.dp(this@LcdScreen, 14)
            setPadding(pad, pad + Lcd.dp(this@LcdScreen, 4), pad, pad)
        }
        setContentView(if (scrolls) ScrollView(this).apply { isFillViewport = true; addView(root) } else root)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    fun render() {
        p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        window.decorView.setBackgroundColor(p.bg)
        root.removeAllViews()
        root.addView(Lcd.header(this, p, screenTitle, headerRight()))
        build()
    }

    protected open fun headerRight(): String = ""

    protected abstract fun build()

    protected fun add(view: View) = root.addView(view)

    /** JSON array stored in the launcher's preferences under [key]. */
    protected fun load(key: String): JSONArray =
        runCatching { JSONArray(getSharedPreferences("mini_apps", MODE_PRIVATE).getString(key, "[]")) }
            .getOrDefault(JSONArray())

    protected fun save(key: String, data: JSONArray) {
        getSharedPreferences("mini_apps", MODE_PRIVATE).edit().putString(key, data.toString()).apply()
    }
}
