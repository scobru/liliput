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
    /** Runs on Freenet: shows a "start the node" screen instead of the app while the node does not answer. */
    protected open val needsNode = false
    private var nodeUp: Boolean? = null // null while checking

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
        if (needsNode && !FreenetNode.recentlyUp()) checkNode() else nodeUp = true
        render()
    }

    private fun checkNode() {
        nodeUp = null
        FreenetNode.probe(this) { up -> if (!isDestroyed) { nodeUp = up; render() } }
    }

    fun render() {
        p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        window.decorView.setBackgroundColor(p.bg)
        root.removeAllViews()
        root.addView(Lcd.header(this, p, screenTitle, headerRight()))
        if (needsNode && nodeUp != true) nodeGate() else build()
    }

    private fun nodeGate() {
        val box = Lcd.box(this, p, "Freenet node")
        if (nodeUp == null) {
            box.addView(Lcd.text(this, "Checking the Freenet node…", 15f, p.dim))
            return add(box)
        }
        val app = packageManager.getLaunchIntentForPackage(FreenetNode.APP)
        box.addView(Lcd.wrapped(this, "$screenTitle runs on Freenet, and the Freenet node (${FreenetNode.address(this)}) is not running. " +
            if (app != null) "Start it in Freenet Node, then come back here." else "Install Freenet Android Node and start it, then come back here.", p.fg))
        box.addView(Lcd.keyRow(this, p, listOf(if (app != null) "Start node" else "Install node", "Retry"), 15f) { k ->
            when (k) {
                "Retry" -> { checkNode(); render() }
                "Start node" -> startActivity(app)
                else -> startActivity(android.content.Intent(this, FreenetActivity::class.java)) // installs the node from there
            }
        })
        add(box)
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
