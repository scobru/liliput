package com.vibe.retralauncher

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast

class AppListActivity : Activity() {

    private lateinit var root: LinearLayout
    private var apps: List<AppInfo> = emptyList()
    private var ratioTiles: RatioTilesView? = null
    private val badgeListener: () -> Unit = {
        if (!isDestroyed && !isFinishing) ratioTiles?.update(apps)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        apps = AppLoader.peek(this).orEmpty()
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        if (apps.isNotEmpty()) render()
        Net.async({ AppLoader.load(this) }) { r -> apps = r.getOrDefault(emptyList()); render() }
    }

    override fun onResume() {
        super.onResume()
        BadgeCounts.addListener(badgeListener)
        render()
        // Reload so uninstalled apps disappear when coming back from the system dialog.
        Net.async({ AppLoader.load(this) }) { r -> r.getOrNull()?.let { if (it.size != apps.size) { apps = it; render() } } }
    }

    override fun onPause() {
        BadgeCounts.removeListener(badgeListener)
        super.onPause()
    }

    private fun render() {
        val p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        root.setBackgroundColor(p.bg)
        root.setPadding(0, 0, 0, 0)
        if (ratioTiles == null) {
            ratioTiles = RatioTilesView(this, onAppsChanged = { render() })
        }
        if (ratioTiles!!.parent !== root) {
            root.removeAllViews()
            root.addView(ratioTiles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ratioTiles!!.update(apps)
    }
}
