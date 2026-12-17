package com.vibe.retralauncher

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.LinearLayout
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Home screen: header, info strip, TODAY/WEATHER box, app grid and soft keys. Built in code. */
class LcdHome(private val activity: Activity, private val root: LinearLayout) {

    private var apps: List<AppInfo> = emptyList()
    private var p = ThemeManager.current(activity)
    private var modern = ThemeManager.modern(activity)
    private var dateChip: LcdTextView? = null
    private var headerRight: LcdTextView? = null
    private var timeValue: LcdTextView? = null
    private var alarmValue: LcdTextView? = null
    private var stepsValue: LcdTextView? = null

    fun showApps(list: List<AppInfo>) {
        apps = list
        render()
    }

    fun render() {
        p = ThemeManager.current(activity)
        modern = ThemeManager.modern(activity)
        ThemeManager.applyWindow(activity, p)
        // The launcher window is opaque, so the system wallpaper never shows: draw the chosen one ourselves.
        // Modern keeps a flat background: pixel art would fight the rounded cards.
        root.background = if (modern) ColorDrawable(p.bg) else Wallpapers.homeBackground(activity, p)
        root.removeAllViews()
        buildHeader()
        buildInfoStrip()
        buildToday()
        buildGrid()
        buildSoftKeys()
        tick()
        Weather.refreshIfStale(activity) { render() }
    }

    /** Clock-driven texts only; cheap enough to run every second. */
    fun tick() {
        val now = Date()
        dateChip?.setText(SimpleDateFormat("EEE MMM d", Locale.getDefault()).format(now))
        timeValue?.setText(shortTime(now))
        stepsValue?.setText(Steps.today(activity)?.let { "%,d".format(it) } ?: "allow")
        val temp = Weather.currentTemp(activity)?.let { "$it°${Weather.unit(activity)}   " } ?: ""
        headerRight?.setText(temp + battery())
        // Re-read every tick: alarms set or cleared in the clock app while Home is open show up at once.
        val alarm = (activity.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock?.triggerTime
        alarmValue?.setText(alarm?.let { alarmText(it) } ?: "--")
    }

    /** Time alone within 24 hours; otherwise prefixed by the weekday, so "7:00" never means next Monday. */
    private fun alarmText(at: Long): String =
        if (at - System.currentTimeMillis() < 24 * 3_600_000L) shortTime(Date(at))
        else SimpleDateFormat("EEE", Locale.getDefault()).format(Date(at)) + " " + shortTime(Date(at))

    private fun buildHeader() {
        val row = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        dateChip = if (modern) Lcd.text(activity, "", 20f, p.fg) else Lcd.text(activity, "", 16f, p.bg).apply {
            setBackgroundColor(p.fg)
            setPadding(dp(6), 0, dp(6), 0)
        }
        row.addView(dateChip)
        row.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        headerRight = Lcd.text(activity, "", 16f, p.fg)
        row.addView(headerRight)
        root.addView(row)
    }

    private fun buildInfoStrip() {
        val strip = LinearLayout(activity).apply {
            background = Lcd.border(activity, p)
            val pad = dp(if (modern) 8 else 2)
            setPadding(pad, pad, pad, pad)
        }
        fun cell(title: String, value: String, onClick: (() -> Unit)? = null): LcdTextView {
            if (strip.childCount > 0 && !modern) strip.addView(View(activity).apply { setBackgroundColor(p.dim) },
                LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT))
            val v = Lcd.text(activity, value, 20f, p.fg).apply { centered = true }
            strip.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(3), 0, dp(3))
                addView(Lcd.text(activity, title, 11f, p.dim).apply { centered = true }, fill())
                addView(v, fill())
                onClick?.let { c -> setOnClickListener { c() } }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return v
        }
        timeValue = cell("TIME", "")
        stepsValue = cell("STEPS", "") {
            if (!Steps.allowed(activity) && Build.VERSION.SDK_INT >= 29) {
                activity.requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), REQ_STEPS)
            }
        }
        alarmValue = cell("ALARM", "")
        root.addView(strip, margins(8))
    }

    private fun buildToday() {
        val box = Lcd.box(activity, p, "Today")
        events().forEach { (time, title) -> box.addView(Lcd.row(activity, p, "$time  $title", ">") { open(CalendarActivity::class.java) }) }
        if (!calendarAllowed()) {
            box.addView(Lcd.row(activity, p, "Show calendar events", "allow >") {
                activity.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
            })
        }
        if (NotifyService.enabled(activity)) {
            val n = NotifyService.list(activity).size
            if (n > 0) box.addView(Lcd.row(activity, p, if (n == 1) "1 notification" else "$n notifications", ">") {
                open(NotificationsActivity::class.java)
            })
        }
        if (Focus.guarded(activity).isNotEmpty()) {
            val ms = Focus.streak(activity)
            box.addView(Lcd.row(activity, p, "Focus Lv${FocusMath.level(ms)} " + FocusMath.bar(FocusMath.progress(ms)),
                FocusMath.duration(ms) + " >") { open(FocusAppsActivity::class.java) })
        }
        habitsSummary()?.let { box.addView(Lcd.row(activity, p, it, ">") { open(HabitsActivity::class.java) }) }
        nextDays()?.let { box.addView(Lcd.row(activity, p, it, ">") { open(DaysActivity::class.java) }) }
        if (box.childCount == 1) box.addView(Lcd.row(activity, p, "Nothing planned", ""))

        box.addView(View(activity).apply { setBackgroundColor(p.dim) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(4); bottomMargin = dp(4) })
        box.addView(Lcd.text(activity, "WEATHER", 11f, p.dim))
        val days = Weather.days(activity)
        if (days.isEmpty()) {
            box.addView(Lcd.row(activity, p, if (Weather.city(activity) == null) "Set your city" else "Loading…", ">") {
                open(SettingsActivity::class.java)
            })
        }
        days.forEach { d ->
            box.addView(Lcd.row(activity, p, d.label.padEnd(6) + d.text, "${d.max}° ${d.min}°"))
        }
        box.layoutParams = margins(8)
        root.addView(box)
    }

    private fun buildGrid() {
        val grid = GridLayout(activity).apply { columnCount = 4 }
        val pm = activity.packageManager
        homeApps().forEachIndexed { index, app ->
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(if (modern) 8 else 5), 0, dp(if (modern) 8 else 5))
                contentDescription = app.label
                layoutParams = GridLayout.LayoutParams().apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    columnSpec = GridLayout.spec(index % 4, 1f)
                }
                // Modern: the app's own icon; mini apps, shortcuts and web apps (no package icon) keep their glyph on a rounded tile.
                val icon = if (modern) runCatching { pm.getApplicationIcon(app.pkg) }.getOrNull() else null
                addView(if (icon != null) ImageView(activity).apply {
                    setImageDrawable(icon)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                } else GlyphView(activity).apply {
                    set(Glyphs.forApp(app.label, app.pkg), p.fg)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    if (modern) {
                        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(p.card) }
                        setPadding(dp(12), dp(12), dp(12), dp(12))
                    }
                }, LinearLayout.LayoutParams(dp(if (modern) 52 else 28), dp(if (modern) 52 else 28)))
                addView(Lcd.text(activity, app.label.take(10), 13f, p.fg).apply { centered = true }, fill())
                setOnClickListener { Launch.open(activity, app) }
                setOnLongClickListener { AppMenu.show(activity, app) { render() }; true }
            }
            grid.addView(tile)
        }
        // Scrolls when the pinned apps do not fit (up to MAX_PINS).
        root.addView(ScrollView(activity).apply { isVerticalScrollBarEnabled = false; addView(grid) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
    }

    private fun buildSoftKeys() {
        if (!modern) root.addView(View(activity).apply { setBackgroundColor(p.fg) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        val bar = LinearLayout(activity).apply { setPadding(0, dp(6), 0, 0) }
        fun key(label: String, end: Boolean, target: Class<out Activity>) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (end) Gravity.END else Gravity.START
            setPadding(0, dp(4), 0, dp(4))
            addView(Lcd.text(activity, label, 14f, p.fg))
            if (!modern) addView(View(activity).apply { setBackgroundColor(p.fg) }, LinearLayout.LayoutParams(dp(64), dp(3)).apply { topMargin = dp(2) })
            setOnClickListener { open(target) }
        }
        bar.addView(key("SETTINGS", false, SettingsActivity::class.java))
        bar.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(key("APPS", true, AppListActivity::class.java))
        root.addView(bar)
    }

    private fun homeApps(): List<AppInfo> {
        val pins = ThemeManager.pins(activity)
        if (pins.isEmpty()) return apps.take(ThemeManager.MAX_PINS)
        val byPkg = apps.associateBy { it.pkg }
        return pins.mapNotNull { byPkg[it] }
    }

    private fun calendarAllowed() =
        activity.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Up to 3 of today's remaining events as (time, title). */
    private fun events(): List<Pair<String, String>> {
        if (!calendarAllowed()) return emptyList()
        val now = System.currentTimeMillis()
        val end = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
        }.timeInMillis
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(now.toString()).appendPath(end.toString()).build()
        val cols = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY)
        return runCatching {
            activity.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN)?.use { c ->
                val out = mutableListOf<Pair<String, String>>()
                while (c.moveToNext() && out.size < 3) {
                    val time = if (c.getInt(2) == 1) "all day" else shortTime(Date(c.getLong(0)))
                    out.add(time to (c.getString(1) ?: "(no title)").take(24))
                }
                out
            } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private fun miniData(key: String): JSONArray = runCatching {
        JSONArray(activity.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString(key, "[]"))
    }.getOrDefault(JSONArray())

    private fun habitsSummary(): String? {
        val habits = miniData("habits")
        if (habits.length() == 0) return null
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val done = (0 until habits.length()).count { i ->
            val days = habits.getJSONObject(i).optJSONArray("days") ?: return@count false
            (0 until days.length()).any { days.getString(it) == today }
        }
        return "Habits  $done/${habits.length()} done"
    }

    /** The nearest upcoming Days entry. */
    private fun nextDays(): String? {
        val entries = miniData("days")
        val today = DaysMath.today()
        return (0 until entries.length()).mapNotNull { i ->
            val e = entries.getJSONObject(i)
            val date = DaysMath.parse(e.getString("date")) ?: return@mapNotNull null
            val n = DaysMath.daysFrom(today, date, e.optBoolean("yearly"))
            if (n >= 0) n to e.getString("name") else null
        }.minByOrNull { it.first }?.let { (n, name) -> if (n == 0L) "Today: $name" else "$n days to $name" }
    }

    private fun battery(): String {
        val b = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return ""
        val l = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val s = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return (if (charging) "[+]" else "[=]") + if (l >= 0 && s > 0) " ${l * 100 / s}%" else ""
    }

    private fun open(cls: Class<out Activity>) = activity.startActivity(Intent(activity, cls))

    private fun shortTime(date: Date): String =
        if (DateFormat.is24HourFormat(activity)) SimpleDateFormat("HH:mm", Locale.getDefault()).format(date)
        else SimpleDateFormat("h:mma", Locale.US).format(date).lowercase().dropLast(1)

    private fun dp(v: Int) = Lcd.dp(activity, v)

    private fun fill() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun margins(top: Int) = fill().apply { topMargin = dp(top) }

    companion object {
        const val REQ_CALENDAR = 1
        const val REQ_STEPS = 2
    }
}

/**
 * Daily steps from the hardware step counter, which counts since boot.
 * shortcut: the day's baseline is taken the first time Home sees the counter that day, so steps
 * before that are missed; a background job at midnight would fix it.
 */
object Steps : SensorEventListener {
    private var appContext: Context? = null

    fun allowed(context: Context) = Build.VERSION.SDK_INT < 29 ||
        context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    fun start(context: Context) {
        if (!allowed(context)) return
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        appContext = context.applicationContext
        sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop(context: Context) {
        (context.getSystemService(Context.SENSOR_SERVICE) as SensorManager).unregisterListener(this)
    }

    /** Steps today, or null when not allowed / no sensor reading yet. */
    fun today(context: Context): Int? {
        if (!allowed(context)) return null
        val prefs = context.getSharedPreferences("steps", Context.MODE_PRIVATE)
        return if (prefs.getString("day", "") == dayKey()) prefs.getInt("today", 0) else 0
    }

    override fun onSensorChanged(event: SensorEvent) {
        val ctx = appContext ?: return
        val total = event.values[0].toInt()
        val prefs = ctx.getSharedPreferences("steps", Context.MODE_PRIVATE)
        var base = prefs.getInt("base", total)
        if (prefs.getString("day", "") != dayKey()) base = total
        if (total < base) base = -prefs.getInt("today", 0) // rebooted: counter restarted from 0, keep today's count
        prefs.edit().putString("day", dayKey()).putInt("base", base).putInt("today", total - base).apply()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun dayKey() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
