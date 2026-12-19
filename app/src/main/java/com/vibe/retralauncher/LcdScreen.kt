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
        root.addView(Lcd.header(this, p, t(screenTitle), headerRight()))
        if (needsNode && nodeUp != true) nodeGate() else build()
    }

    private fun nodeGate() {
        val box = Lcd.box(this, p, t("Freenet node"))
        if (nodeUp == null) {
            box.addView(Lcd.text(this, t("Checking the Freenet node…"), 15f, p.dim))
            return add(box)
        }
        val own = NodeService.available(this)
        box.addView(Lcd.wrapped(this, t("{0} runs on Freenet, and the Freenet node ({1}) is ", t(screenTitle), FreenetNode.address(this)) +
            (if (NodeService.running) t("still starting. Wait a moment, then Retry.") else t("not running. ") +
                if (own) t("Start Liliput's node, then Retry.") else t("Start the node on your other computer, then Retry.")), p.fg))
        box.addView(Lcd.keyRow(this, p, if (own && !NodeService.running) listOf(t("Start node"), t("Retry")) else listOf(t("Retry")), 15f) { k ->
            if (k == t("Start node")) NodeService.start(this)
            checkNode(); render()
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
