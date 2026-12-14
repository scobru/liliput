package com.vibe.retralauncher

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast

class AppListActivity : Activity() {

    private lateinit var root: LinearLayout
    private var apps: List<AppInfo> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Lcd.dp(this@AppListActivity, 14)
            setPadding(pad, pad + Lcd.dp(this@AppListActivity, 4), pad, pad)
        }
        setContentView(root)
        Thread {
            val loaded = AppLoader.load(this)
            runOnUiThread { apps = loaded; render() }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        root.setBackgroundColor(p.bg)
        root.removeAllViews()
        root.addView(Lcd.header(this, p, "Apps", if (apps.isEmpty()) "" else apps.size.toString()))

        val pins = ThemeManager.pins(this).toMutableSet()
        val list = ListView(this).apply {
            divider = null
            selector = android.graphics.drawable.ColorDrawable(0)
            background = Lcd.border(this@AppListActivity, p.fg)
            val pad = Lcd.dp(this@AppListActivity, 6)
            setPadding(pad, pad, pad, pad)
            clipToPadding = false
        }
        list.adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(position: Int) = apps[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val app = apps[position]
                val row = Lcd.row(this@AppListActivity, p, app.label, if (app.pkg in pins) "*" else "")
                val glyph = GlyphView(this@AppListActivity).apply { set(Glyphs.forApp(app.label, app.pkg), p.fg) }
                val size = Lcd.dp(this@AppListActivity, 20)
                row.addView(glyph, 0, LinearLayout.LayoutParams(size, size).apply { marginEnd = Lcd.dp(this@AppListActivity, 10) })
                return row
            }
        }
        list.setOnItemClickListener { _, _, position, _ ->
            val app = apps.getOrNull(position) ?: return@setOnItemClickListener
            try {
                startActivity(app.launch)
            } catch (e: Exception) {
                Toast.makeText(this, "Cannot open " + app.label, Toast.LENGTH_SHORT).show()
            }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val app = apps.getOrNull(position) ?: return@setOnItemLongClickListener false
            val pinned = ThemeManager.togglePin(this, app.pkg)
            if (pinned) pins.add(app.pkg) else pins.remove(app.pkg)
            Toast.makeText(this, (if (pinned) "Pinned " else "Unpinned ") + app.label, Toast.LENGTH_SHORT).show()
            (list.adapter as BaseAdapter).notifyDataSetChanged()
            true
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = Lcd.dp(this@AppListActivity, 8)
        })
        root.addView(Lcd.text(this, "Long-press to pin to Home  (* = pinned)", 13f, p.dim).apply {
            setPadding(0, Lcd.dp(this@AppListActivity, 8), 0, 0)
        })
    }
}
