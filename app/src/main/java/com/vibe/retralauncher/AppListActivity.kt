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
    private var query = ""
    private var ratioTiles: RatioTilesView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        Net.async({ AppLoader.load(this) }) { r -> apps = r.getOrDefault(emptyList()); render() }
    }

    override fun onResume() {
        super.onResume()
        render()
        // Reload so uninstalled apps disappear when coming back from the system dialog.
        Net.async({ AppLoader.load(this) }) { r -> r.getOrNull()?.let { if (it.size != apps.size) { apps = it; render() } } }
    }

    private fun render() {
        val p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        root.setBackgroundColor(p.bg)
        if (ThemeManager.modern(this)) {
            root.setPadding(0, 0, 0, 0)
            if (ratioTiles == null) {
                ratioTiles = RatioTilesView(this, onAppsChanged = { render() })
            }
            if (ratioTiles!!.parent !== root) {
                root.removeAllViews()
                root.addView(ratioTiles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            ratioTiles!!.update(apps)
            return
        }
        ratioTiles = null
        val pad = Lcd.dp(this, 14)
        root.setPadding(pad, pad + Lcd.dp(this, 4), pad, pad)
        root.removeAllViews()
        root.addView(Lcd.header(this, p, "Apps", if (apps.isEmpty()) "" else apps.size.toString()))

        val pins = ThemeManager.pins(this).toMutableSet()
        var shown = filtered()
        val list = ListView(this).apply {
            divider = null
            selector = android.graphics.drawable.ColorDrawable(0)
            background = Lcd.border(this@AppListActivity, p)
            val pad = Lcd.dp(this@AppListActivity, 6)
            setPadding(pad, pad, pad, pad)
            clipToPadding = false
        }
        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val app = shown[position]
                val mark = (if (app.pkg in pins) "*" else "") + (if (Focus.isGuarded(this@AppListActivity, app.pkg)) " #" else "")
                val row = Lcd.row(this@AppListActivity, p, app.label, mark)
                val glyph = GlyphView(this@AppListActivity).apply {
                    set(Glyphs.forApp(app.label, app.pkg), p.fg)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val size = Lcd.dp(this@AppListActivity, 20)
                row.addView(glyph, 0, LinearLayout.LayoutParams(size, size).apply { marginEnd = Lcd.dp(this@AppListActivity, 10) })
                return row
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            shown.getOrNull(position)?.let { Launch.open(this, it) }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val app = shown.getOrNull(position) ?: return@setOnItemLongClickListener false
            AppMenu.show(this, app) { render() }
            true
        }

        val search = Lcd.input(this, p, "Search").apply {
            setText(query)
            setSelection(query.length)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s.toString()
                    shown = filtered()
                    adapter.notifyDataSetChanged()
                }
            })
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Lcd.dp(this@AppListActivity, 8) })
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = Lcd.dp(this@AppListActivity, 8)
        })
        root.addView(Lcd.text(this, "Long-press: Home, Focus, uninstall   * Home  # Focus", 13f, p.dim).apply {
            setPadding(0, Lcd.dp(this@AppListActivity, 8), 0, 0)
        })
    }

    private fun filtered(): List<AppInfo> {
        val q = query.trim().lowercase()
        return if (q.isEmpty()) apps else apps.filter { it.label.lowercase().contains(q) }
    }
}
