package com.vibe.retralauncher

import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** "LCD" home style: header chip, info strip, today box and a 4-column pixel-icon grid. */
class LcdHome(private val activity: Activity) {

    private val root: View = activity.findViewById(R.id.lcdRoot)
    private val dateChip: LcdTextView = activity.findViewById(R.id.dateChip)
    private val headerRight: LcdTextView = activity.findViewById(R.id.headerRight)
    private val infoBox: LinearLayout = activity.findViewById(R.id.infoBox)
    private val todayBox: LinearLayout = activity.findViewById(R.id.todayBox)
    private val grid: GridLayout = activity.findViewById(R.id.lcdGrid)
    private val rule: View = activity.findViewById(R.id.rule)
    private val softLeftLabel: LcdTextView = activity.findViewById(R.id.softLeftLabel)
    private val softRightLabel: LcdTextView = activity.findViewById(R.id.softRightLabel)
    private val softLeftBar: View = activity.findViewById(R.id.softLeftBar)
    private val softRightBar: View = activity.findViewById(R.id.softRightBar)

    private val infoValues = mutableListOf<LcdTextView>()
    private val infoSeparators = mutableListOf<View>()
    private val todayRows = mutableListOf<Pair<LcdTextView, LcdTextView>>()
    private val todayLabels = mutableListOf<LcdTextView>()
    private var todayRule: View? = null

    private var apps: List<AppInfo> = emptyList()
    private var palette = ThemeManager.current(activity)

    init {
        softLeftLabel.setText("SETTINGS")
        softRightLabel.setText("APPS")
        listOf(softLeftLabel, softRightLabel).forEach { it.setSizeSp(14f) }
        activity.findViewById<View>(R.id.softLeft).setOnClickListener {
            activity.startActivity(Intent(activity, SettingsActivity::class.java))
        }
        activity.findViewById<View>(R.id.softRight).setOnClickListener {
            activity.startActivity(Intent(activity, AppListActivity::class.java))
        }
        buildInfoBox()
        buildTodayBox()
    }

    private fun buildInfoBox() {
        listOf("TIME", "ALARM", "BATTERY").forEachIndexed { i, title ->
            if (i > 0) {
                val sep = View(activity).apply { layoutParams = LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT) }
                infoBox.addView(sep)
                infoSeparators.add(sep)
            }
            val label = LcdTextView(activity).apply { setText(title); setSizeSp(11f); centered = true }
            val value = LcdTextView(activity).apply { setSizeSp(20f); centered = true }
            val cell = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(3), 0, dp(3))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            infoBox.addView(cell)
            todayLabels.add(label)
            infoValues.add(value)
        }
    }

    private fun buildTodayBox() {
        fun label(text: String) = LcdTextView(activity).apply { setText(text); setSizeSp(11f) }.also {
            todayBox.addView(it)
            todayLabels.add(it)
        }
        fun row() {
            val left = LcdTextView(activity).apply { setSizeSp(16f) }
            val right = LcdTextView(activity).apply { setSizeSp(16f) }
            val line = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(2), 0, dp(2))
                addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(right)
            }
            todayBox.addView(line)
            todayRows.add(left to right)
        }
        label("TODAY")
        row(); row()
        todayRule = View(activity).also {
            todayBox.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(6); bottomMargin = dp(6)
            })
        }
        label("YEAR")
        row(); row()
    }

    fun applyTheme() {
        palette = ThemeManager.current(activity)
        val p = palette
        ThemeManager.applyWindow(activity, p)
        root.setBackgroundColor(p.bg)
        dateChip.setBackgroundColor(p.fg)
        dateChip.setColor(p.bg)
        headerRight.setColor(p.fg)
        infoBox.background = border(p.fg)
        todayBox.background = border(p.fg)
        infoSeparators.forEach { it.setBackgroundColor(p.dim) }
        todayRule?.setBackgroundColor(p.dim)
        todayLabels.forEach { it.setColor(p.dim) }
        infoValues.forEach { it.setColor(p.fg) }
        todayRows.forEach { (l, r) -> l.setColor(p.fg); r.setColor(p.fg) }
        rule.setBackgroundColor(p.fg)
        softLeftLabel.setColor(p.fg)
        softRightLabel.setColor(p.fg)
        softLeftBar.setBackgroundColor(p.fg)
        softRightBar.setBackgroundColor(p.fg)
        buildGrid()
        tick()
    }

    fun tick() {
        val now = Date()
        val cal = Calendar.getInstance()
        dateChip.setText(SimpleDateFormat("EEE MMM d", Locale.getDefault()).format(now))
        infoValues[0].setText(shortTime(now))

        val alarm = (activity.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock
        infoValues[1].setText(alarm?.let { shortTime(Date(it.triggerTime)) } ?: "--")

        val battery = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && s > 0) l * 100 / s else null
        }
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        infoValues[2].setText(level?.let { "$it%" } ?: "--")
        headerRight.setText((if (charging) "[+] " else "[=] ") + (level?.let { "$it%" } ?: ""))

        todayRows[0].first.setText("Next alarm")
        todayRows[0].second.setText(alarm?.let { SimpleDateFormat("EEE", Locale.getDefault()).format(Date(it.triggerTime)) + " " + shortTime(Date(it.triggerTime)) } ?: "none")
        todayRows[1].first.setText("Battery")
        todayRows[1].second.setText(if (charging) "charging" else "on battery")

        val day = cal.get(Calendar.DAY_OF_YEAR)
        val days = cal.getActualMaximum(Calendar.DAY_OF_YEAR)
        val filled = day * 10 / days
        todayRows[2].first.setText("Day $day/$days")
        todayRows[2].second.setText("[" + "#".repeat(filled) + ".".repeat(10 - filled) + "]")
        todayRows[3].first.setText("Week " + cal.get(Calendar.WEEK_OF_YEAR))
        todayRows[3].second.setText("${days - day} days left")
    }

    fun showApps(list: List<AppInfo>) {
        apps = list
        buildGrid()
    }

    private fun homeApps(): List<AppInfo> {
        val pins = ThemeManager.pins(activity)
        if (pins.isEmpty()) return apps.take(MAX_TILES)
        val byPkg = apps.associateBy { it.pkg }
        return pins.mapNotNull { byPkg[it] }.take(MAX_TILES)
    }

    private fun buildGrid() {
        grid.removeAllViews()
        homeApps().forEachIndexed { index, app ->
            val icon = ImageView(activity).apply {
                setImageDrawable(PixelIcon.make(app.icon, palette.fg, activity.resources))
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            }
            val label = LcdTextView(activity).apply {
                setText(app.label.take(10))
                setSizeSp(13f)
                setColor(palette.fg)
                centered = true
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(6), 0, dp(6))
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(index % 4, 1f)
                }
                addView(icon)
                addView(label)
                setOnClickListener {
                    try {
                        activity.startActivity(app.launch)
                    } catch (e: Exception) {
                        Toast.makeText(activity, "Cannot open " + app.label, Toast.LENGTH_SHORT).show()
                    }
                }
                setOnLongClickListener {
                    if (ThemeManager.pins(activity).contains(app.pkg)) {
                        ThemeManager.togglePin(activity, app.pkg)
                        Toast.makeText(activity, "Unpinned " + app.label, Toast.LENGTH_SHORT).show()
                        buildGrid()
                    } else {
                        Toast.makeText(activity, "Long-press apps in APPS to pin", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
            }
            grid.addView(tile)
        }
    }

    private fun shortTime(date: Date): String =
        if (DateFormat.is24HourFormat(activity)) SimpleDateFormat("HH:mm", Locale.getDefault()).format(date)
        else SimpleDateFormat("h:mma", Locale.US).format(date).lowercase().dropLast(1)

    private fun border(color: Int) = GradientDrawable().apply { setStroke(dp(1), color) }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        const val MAX_TILES = 16
    }
}
