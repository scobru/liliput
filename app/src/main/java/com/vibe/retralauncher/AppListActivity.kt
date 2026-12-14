package com.vibe.retralauncher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.Toast

class AppListActivity : Activity() {

    private lateinit var titleView: PixelTextView
    private lateinit var countView: PixelTextView
    private lateinit var divider: View
    private lateinit var listView: ListView
    private lateinit var softLeft: PixelTextView
    private lateinit var softRight: PixelTextView

    private var apps: List<AppInfo> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_list)

        titleView = findViewById(R.id.title)
        countView = findViewById(R.id.count)
        divider = findViewById(R.id.divider)
        listView = findViewById(R.id.list)
        softLeft = findViewById(R.id.softLeft)
        softRight = findViewById(R.id.softRight)

        titleView.setScale(3)
        titleView.setText("ALL APPS")
        countView.setScale(1)
        softLeft.setScale(2)
        softRight.setScale(2)
        softLeft.setText("HOME")
        softRight.setText("OPT")
        softLeft.setOnClickListener { finish() }
        softRight.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        listView.adapter = object : BaseAdapter() {
            override fun getCount(): Int = apps.size
            override fun getItem(position: Int): Any = apps[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView ?: LayoutInflater.from(this@AppListActivity)
                    .inflate(R.layout.item_app, parent, false)
                val app = apps[position]
                view.findViewById<ImageView>(R.id.appIcon).setImageDrawable(app.icon)
                val label = view.findViewById<PixelTextView>(R.id.appLabel)
                label.setScale(2)
                label.setText(app.label.take(24))
                applyThemeToRow(label)
                return view
            }
        }

        listView.setOnItemClickListener { _, _, position, _ ->
            val app = apps.getOrNull(position) ?: return@setOnItemClickListener
            try {
                startActivity(app.launch)
            } catch (e: Exception) {
                Toast.makeText(this, "CANNOT OPEN " + app.label, Toast.LENGTH_SHORT).show()
            }
        }

        listView.setOnItemLongClickListener { _, _, position, _ ->
            val app = apps.getOrNull(position) ?: return@setOnItemLongClickListener false
            val pinned = ThemeManager.togglePin(this, app.pkg)
            Toast.makeText(this, (if (pinned) "PINNED " else "UNPINNED ") + app.label, Toast.LENGTH_SHORT).show()
            true
        }

        loadApps()
    }

    override fun onResume() {
        super.onResume()
        applyTheme()
    }

    private fun applyTheme() {
        val p = ThemeManager.current(this)
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        findViewById<View>(android.R.id.content).setBackgroundColor(p.bg)
        titleView.setPixelColor(p.fg)
        countView.setPixelColor(p.dim)
        divider.setBackgroundColor(p.fg)
        softLeft.setPixelColor(p.accent)
        softRight.setPixelColor(p.accent)
        softLeft.setBackgroundColor(p.panel)
        softRight.setBackgroundColor(p.panel)
        (listView.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    private fun applyThemeToRow(label: PixelTextView) {
        label.setPixelColor(ThemeManager.current(this).fg)
    }

    private fun loadApps() {
        Thread {
            val loaded = AppLoader.load(this)
            runOnUiThread {
                apps = loaded
                countView.setText(loaded.size.toString() + " APPS INSTALLED")
                (listView.adapter as? BaseAdapter)?.notifyDataSetChanged()
            }
        }.start()
    }
}
