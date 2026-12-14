package com.vibe.retralauncher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var clockView: PixelTextView
    private lateinit var dateView: PixelTextView
    private lateinit var divider: View
    private lateinit var grid: GridLayout
    private lateinit var softLeft: PixelTextView
    private lateinit var softRight: PixelTextView

    private val tiles = mutableListOf<LinearLayout>()
    private val tileLabels = mutableListOf<PixelTextView>()
    private val tileTexts = mutableListOf<String>()
    private var selected = 0
    private var apps: List<AppInfo> = emptyList()
    private var style = ThemeManager.STYLE_CLASSIC
    private var lcd: LcdHome? = null

    private val clockRunnable = object : Runnable {
        override fun run() {
            lcd?.tick() ?: updateClock()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        style = ThemeManager.style(this)
        if (style == ThemeManager.STYLE_LCD) {
            setContentView(R.layout.activity_home_lcd)
            lcd = LcdHome(this)
            return
        }
        setContentView(R.layout.activity_main)

        clockView = findViewById(R.id.clock)
        dateView = findViewById(R.id.date)
        divider = findViewById(R.id.divider)
        grid = findViewById(R.id.grid)
        softLeft = findViewById(R.id.softLeft)
        softRight = findViewById(R.id.softRight)

        clockView.setScale(7)
        dateView.setScale(2)
        softLeft.setScale(2)
        softRight.setScale(2)
        softLeft.setText("APPS")
        softRight.setText("OPT")
        softLeft.setOnClickListener { openAppList() }
        softRight.setOnClickListener { openSettings() }

        loadApps()
    }

    override fun onResume() {
        super.onResume()
        if (ThemeManager.style(this) != style) {
            recreate()
            return
        }
        lcd?.let {
            it.applyTheme()
            loadApps()
        } ?: applyTheme()
        handler.post(clockRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(clockRunnable)
    }

    override fun onBackPressed() {
        // Home screen: ignore back so the launcher stays.
    }

    private fun applyTheme() {
        val p = ThemeManager.current(this)
        window.statusBarColor = p.bg
        window.navigationBarColor = p.bg
        findViewById<View>(android.R.id.content).setBackgroundColor(p.bg)
        clockView.setPixelColor(p.fg)
        dateView.setPixelColor(p.dim)
        divider.setBackgroundColor(p.fg)
        softLeft.setPixelColor(p.accent)
        softRight.setPixelColor(p.accent)
        softLeft.setBackgroundColor(p.panel)
        softRight.setBackgroundColor(p.panel)
        highlight(selected)
    }

    private fun updateClock() {
        val now = Date()
        clockView.setText(SimpleDateFormat("HH:mm", Locale.getDefault()).format(now))
        dateView.setText(SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(now))
    }

    private fun loadApps() {
        Thread {
            val loaded = AppLoader.load(this)
            runOnUiThread { lcd?.showApps(loaded) ?: showApps(loaded) }
        }.start()
    }

    private fun showApps(list: List<AppInfo>) {
        apps = list
        grid.removeAllViews()
        tiles.clear()
        tileLabels.clear()
        tileTexts.clear()
        list.take(6).forEachIndexed { index, app ->
            addTile(app.label.take(10), app.icon, index)
        }
        addTextTile("ALL APPS", 2)
        highlight(0)
    }

    private fun addTile(label: String, icon: android.graphics.drawable.Drawable, index: Int) {
        val labelView = PixelTextView(this).apply {
            setScale(1)
            setText(label)
        }
        val iconView = ImageView(this).apply {
            setImageDrawable(icon)
            val size = dp(40)
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = dp(8)
            setPadding(pad, pad, pad, pad)
            layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(index % 3, 1f)
            }
            addView(iconView)
            addView(labelView)
            setOnClickListener { launch(apps.getOrNull(index)) }
        }
        grid.addView(tile)
        tiles.add(tile)
        tileLabels.add(labelView)
        tileTexts.add(label)
    }

    private fun addTextTile(label: String, scale: Int) {
        val labelView = PixelTextView(this).apply {
            setScale(scale)
            setText(label)
        }
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val pad = dp(10)
            setPadding(pad, pad, pad, pad)
            layoutParams = GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(tiles.size % 3, 1f)
            }
            addView(labelView)
            setOnClickListener { openAppList() }
        }
        grid.addView(tile)
        tiles.add(tile)
        tileLabels.add(labelView)
        tileTexts.add(label)
    }

    private fun highlight(index: Int) {
        if (tiles.isEmpty()) return
        selected = index.coerceIn(0, tiles.lastIndex)
        val p = ThemeManager.current(this)
        tileLabels.forEachIndexed { i, label ->
            if (i == selected) {
                label.setPixelColor(p.accent)
                label.setText(">" + tileTexts[i])
            } else {
                label.setPixelColor(p.fg)
                label.setText(tileTexts[i])
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (lcd != null || tiles.isEmpty()) return super.onKeyDown(keyCode, event)
        val cols = 3
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                highlight((selected - 1 + tiles.size) % tiles.size)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                highlight((selected + 1) % tiles.size)
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                highlight((selected - cols + tiles.size) % tiles.size)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                highlight((selected + cols) % tiles.size)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                activate(selected)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun activate(index: Int) {
        if (index < apps.size.coerceAtMost(6)) {
            launch(apps.getOrNull(index))
        } else {
            openAppList()
        }
    }

    private fun launch(app: AppInfo?) {
        if (app == null) return
        try {
            startActivity(app.launch)
        } catch (e: Exception) {
            Toast.makeText(this, "CANNOT OPEN " + app.label, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppList() {
        startActivity(Intent(this, AppListActivity::class.java))
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
