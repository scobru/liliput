package com.vibe.retralauncher

import android.Manifest
import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object UsageHelper {
    private const val CACHE_MS = 20_000L
    @Volatile private var cachedTally: UsageMath.Tally? = null
    @Volatile private var cachedTallyAt = 0L
    @Volatile private var cachedSuggested: List<String> = emptyList()
    @Volatile private var cachedSuggestedAt = 0L

    fun hasPermission(c: Context): Boolean {
        val ops = c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun requestPermission(c: Context) {
        c.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun peekTodayTally(c: Context): UsageMath.Tally? = if (hasPermission(c)) cachedTally else null

    fun refreshTodayTallyAsync(c: Context, onUpdated: () -> Unit) {
        if (!hasPermission(c)) return
        val now = System.currentTimeMillis()
        if (now - cachedTallyAt < CACHE_MS) return
        cachedTallyAt = now
        val app = c.applicationContext
        Net.async({ tallyToday(app) }) { r ->
            r.getOrNull()?.let { fresh ->
                val prevTotal = cachedTally?.total
                cachedTally = fresh
                if (prevTotal == null || prevTotal != fresh.total) onUpdated()
            }
        }
    }

    fun peekSuggested(c: Context): List<String> = if (hasPermission(c)) cachedSuggested else emptyList()

    fun refreshSuggestedAsync(c: Context, count: Int = 4, onUpdated: () -> Unit) {
        if (!hasPermission(c)) return
        val now = System.currentTimeMillis()
        if (now - cachedSuggestedAt < CACHE_MS) return
        cachedSuggestedAt = now
        val app = c.applicationContext
        Net.async({ topSuggestedPackages(app, count) }) { r ->
            r.getOrNull()?.let { fresh ->
                if (fresh != cachedSuggested) {
                    cachedSuggested = fresh
                    onUpdated()
                }
            }
        }
    }

    fun tallyToday(c: Context): UsageMath.Tally? {
        if (!hasPermission(c)) return null
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        val end = System.currentTimeMillis()
        val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val iter = usm.queryEvents(start, end)
        val events = mutableListOf<UsageMath.Ev>()
        val e = UsageEvents.Event()
        while (iter.hasNextEvent()) {
            iter.getNextEvent(e)
            if (e.packageName == c.packageName) continue
            if (e.eventType == UsageMath.RESUMED || e.eventType == UsageMath.PAUSED) {
                events.add(UsageMath.Ev(e.packageName, e.eventType, e.timeStamp))
            }
        }
        return UsageMath.tally(events, start, end, 3_600_000L, 24)
    }

    fun todayMinutes(c: Context): Long = tallyToday(c)?.let { it.total / 60_000L } ?: -1L

    fun appMinutesToday(c: Context, pkg: String): Long =
        tallyToday(c)?.perApp?.get(pkg)?.let { it / 60_000L } ?: 0L

    fun topSuggestedPackages(c: Context, count: Int = 4): List<String> {
        if (!hasPermission(c)) return emptyList()
        val end = System.currentTimeMillis()
        val start = end - 7L * 86_400_000L
        val usm = c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end) ?: return emptyList()
        val totals = HashMap<String, Long>()
        stats.forEach { s ->
            if (s.packageName != c.packageName && s.totalTimeInForeground >= 60_000L) {
                totals[s.packageName] = (totals[s.packageName] ?: 0L) + s.totalTimeInForeground
            }
        }
        val launchable = c.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName }.toSet()
        return totals.entries
            .filter { it.key in launchable }
            .sortedByDescending { it.value }
            .take(count)
            .map { it.key }
    }
}

object UsageGoals {
    private const val PREFS = "ratio_usage_goals"
    private const val KEY_GOAL = "daily_goal_minutes"
    private const val KEY_WARNED = "last_warning_date"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun dailyGoalMinutes(c: Context): Int = prefs(c).getInt(KEY_GOAL, 240)
    fun setDailyGoalMinutes(c: Context, minutes: Int) = prefs(c).edit().putInt(KEY_GOAL, minutes.coerceAtLeast(0)).apply()

    fun progress(c: Context, usedMinutes: Long): Float {
        val goal = dailyGoalMinutes(c)
        if (goal <= 0 || usedMinutes < 0) return 0f
        return (usedMinutes.toFloat() / goal).coerceIn(0f, 1f)
    }

    fun checkAndNotify(c: Context, usedMinutes: Long) {
        val goal = dailyGoalMinutes(c)
        if (goal <= 0 || usedMinutes < 0) return
        val remaining = (goal - usedMinutes).toInt()
        if (remaining !in 1..5) return
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        if (prefs(c).getString(KEY_WARNED, "") == today) return
        prefs(c).edit().putString(KEY_WARNED, today).apply()
        notify(c, c.t("Screen time goal"), c.t("{0} minutes remaining of your daily goal", remaining), 3101)
    }

    internal fun notify(
        c: Context,
        title: String,
        text: String,
        id: Int,
        channelId: String = "wellbeing_calm",
        channelName: String = "Wellbeing",
        soundRes: Int = R.raw.liliput_soft_chime
    ) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val sound = Sounds.uri(c, soundRes)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(channelId, c.t(channelName), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(sound, android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build())
            })
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, channelId)
        else @Suppress("DEPRECATION") Notification.Builder(c).setSound(sound)
        val n = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }
}

object AppTimers {
    private const val PREFS = "ratio_app_timers"
    private const val KEY_TIMERS = "timers"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getTimers(c: Context): Map<String, Int> = runCatching {
        val obj = JSONObject(prefs(c).getString(KEY_TIMERS, "{}") ?: "{}")
        buildMap { obj.keys().forEach { k -> put(k, obj.getInt(k)) } }
    }.getOrDefault(emptyMap())

    fun getLimit(c: Context, pkg: String): Int? = getTimers(c)[pkg]

    fun setLimit(c: Context, pkg: String, minutes: Int) {
        val map = getTimers(c).toMutableMap()
        map[pkg] = minutes.coerceAtLeast(1)
        prefs(c).edit().putString(KEY_TIMERS, JSONObject(map as Map<*, *>).toString()).apply()
    }

    fun removeLimit(c: Context, pkg: String) {
        val map = getTimers(c).toMutableMap()
        map.remove(pkg)
        prefs(c).edit().putString(KEY_TIMERS, JSONObject(map as Map<*, *>).toString()).apply()
    }

    fun isLimitReached(c: Context, pkg: String): Boolean {
        val limit = getLimit(c, pkg) ?: return false
        return UsageHelper.appMinutesToday(c, pkg) >= limit
    }
}

object DetoxMode {
    private const val PREFS = "ratio_detox"
    private const val KEY_ACTIVE = "detox_active"
    private const val KEY_END = "detox_end_time"
    private const val KEY_ALLOWED = "allowed_apps"

    private val ESSENTIAL_BUILTINS = setOf(
        "liliput.calls"
    )
    private val DEFAULT_ALLOWED = setOf(
        "com.android.dialer", "com.google.android.dialer",
        "com.android.contacts", "com.android.settings",
        "com.google.android.apps.messaging", "com.android.mms"
    )

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isActive(c: Context): Boolean {
        val p = prefs(c)
        if (!p.getBoolean(KEY_ACTIVE, false)) return false
        val end = p.getLong(KEY_END, 0L)
        if (end > 0L && System.currentTimeMillis() > end) {
            deactivate(c)
            return false
        }
        return true
    }

    fun activate(c: Context, durationMinutes: Int = 0) {
        val end = if (durationMinutes > 0) System.currentTimeMillis() + durationMinutes * 60_000L else 0L
        prefs(c).edit().putBoolean(KEY_ACTIVE, true).putLong(KEY_END, end).apply()
    }

    fun deactivate(c: Context) {
        prefs(c).edit().putBoolean(KEY_ACTIVE, false).putLong(KEY_END, 0L).apply()
    }

    fun remainingMinutes(c: Context): Int {
        if (!isActive(c)) return 0
        val end = prefs(c).getLong(KEY_END, 0L)
        if (end <= 0L) return -1
        return ((end - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(1)
    }

    fun allowedApps(c: Context): Set<String> = prefs(c).getStringSet(KEY_ALLOWED, DEFAULT_ALLOWED) ?: DEFAULT_ALLOWED
    fun setAllowedApps(c: Context, pkgs: Set<String>) = prefs(c).edit().putStringSet(KEY_ALLOWED, pkgs).apply()

    fun isAppAllowed(c: Context, pkg: String): Boolean {
        if (!isActive(c)) return true
        return pkg == c.packageName || pkg in ESSENTIAL_BUILTINS || pkg in allowedApps(c)
    }
}

object FocusHours {
    private const val PREFS = "ratio_focus_hours"
    private const val KEY_WINDOWS = "windows"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getWindows(c: Context): List<FocusScheduleMath.FocusWindow> = runCatching {
        val a = JSONArray(prefs(c).getString(KEY_WINDOWS, "[]") ?: "[]")
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            FocusScheduleMath.FocusWindow(
                id = o.getLong("id"),
                startHour = o.getInt("sh"),
                startMinute = o.getInt("sm"),
                endHour = o.getInt("eh"),
                endMinute = o.getInt("em"),
                daysMask = o.getInt("days"),
                enabled = o.optBoolean("enabled", true)
            )
        }
    }.getOrDefault(emptyList())

    fun saveWindows(c: Context, list: List<FocusScheduleMath.FocusWindow>) {
        val a = JSONArray()
        list.forEach { w ->
            a.put(JSONObject().put("id", w.id).put("sh", w.startHour).put("sm", w.startMinute)
                .put("eh", w.endHour).put("em", w.endMinute).put("days", w.daysMask).put("enabled", w.enabled))
        }
        prefs(c).edit().putString(KEY_WINDOWS, a.toString()).apply()
    }

    fun addWindow(c: Context, w: FocusScheduleMath.FocusWindow) = saveWindows(c, getWindows(c) + w)
    fun removeWindow(c: Context, id: Long) = saveWindows(c, getWindows(c).filterNot { it.id == id })
    fun toggleWindow(c: Context, id: Long) =
        saveWindows(c, getWindows(c).map { if (it.id == id) it.copy(enabled = !it.enabled) else it })

    fun isActiveNow(c: Context): Boolean {
        val now = Calendar.getInstance()
        return getWindows(c).any { FocusScheduleMath.isActive(it, now) }
    }
}

object Pomodoro {
    private const val PREFS = "ratio_pomodoro"
    private const val KEY_RUNNING = "running"
    private const val KEY_WORK = "work"
    private const val KEY_END = "end"
    private const val KEY_PAUSED = "paused"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isRunning(c: Context): Boolean {
        checkCompletion(c)
        return prefs(c).getBoolean(KEY_RUNNING, false)
    }

    fun isWorkPhase(c: Context): Boolean {
        checkCompletion(c)
        return prefs(c).getBoolean(KEY_WORK, true)
    }

    fun phaseLabel(c: Context): String = if (isWorkPhase(c)) "Focus" else "Break"

    fun remainingMs(c: Context): Long {
        checkCompletion(c)
        val p = prefs(c)
        return if (p.getBoolean(KEY_RUNNING, false)) {
            (p.getLong(KEY_END, 0L) - System.currentTimeMillis()).coerceAtLeast(0L)
        } else {
            p.getLong(KEY_PAUSED, PomodoroMath.WORK_MS)
        }
    }

    fun toggle(c: Context) {
        if (isRunning(c)) pause(c) else start(c)
    }

    fun start(c: Context) {
        val rem = remainingMs(c).takeIf { it > 0L }
            ?: if (isWorkPhase(c)) PomodoroMath.WORK_MS else PomodoroMath.BREAK_MS
        prefs(c).edit()
            .putBoolean(KEY_RUNNING, true)
            .putLong(KEY_END, System.currentTimeMillis() + rem)
            .apply()
    }

    fun pause(c: Context) {
        val rem = remainingMs(c)
        prefs(c).edit()
            .putBoolean(KEY_RUNNING, false)
            .putLong(KEY_PAUSED, rem)
            .apply()
    }

    fun reset(c: Context) {
        prefs(c).edit()
            .putBoolean(KEY_RUNNING, false)
            .putBoolean(KEY_WORK, true)
            .putLong(KEY_PAUSED, PomodoroMath.WORK_MS)
            .putLong(KEY_END, 0L)
            .apply()
    }

    private fun checkCompletion(c: Context) {
        val p = prefs(c)
        if (!p.getBoolean(KEY_RUNNING, false)) return
        val end = p.getLong(KEY_END, 0L)
        if (end > 0L && System.currentTimeMillis() >= end) {
            val wasWork = p.getBoolean(KEY_WORK, true)
            val nextWork = !wasWork
            val nextMs = if (nextWork) PomodoroMath.WORK_MS else PomodoroMath.BREAK_MS
            p.edit()
                .putBoolean(KEY_RUNNING, false)
                .putBoolean(KEY_WORK, nextWork)
                .putLong(KEY_PAUSED, nextMs)
                .putLong(KEY_END, 0L)
                .apply()
            UsageGoals.notify(
                c,
                if (wasWork) c.t("Focus session complete") else c.t("Break over"),
                if (wasWork) c.t("Take a 5 minute break") else c.t("Ready for the next 25m focus session"),
                3102,
                channelId = "pomodoro_calm",
                channelName = "Pomodoro",
                soundRes = R.raw.liliput_focus_done
            )
        }
    }
}

/** Digital Wellbeing hub: Daily goal, Detox mode, Pomodoro, Focus hours and App timers. */
class WellbeingActivity : LcdScreen() {
    override val screenTitle = "Wellbeing"
    private var apps: List<AppInfo> = emptyList()
    private var week = false // screen time of the last 7 days instead of today

    override fun onResume() {
        if (apps.isEmpty()) {
            Net.async({ AppLoader.load(this) }) { r ->
                apps = r.getOrDefault(emptyList()).filter { !it.pkg.startsWith("liliput.") }
                if (!isDestroyed) render()
            }
        }
        super.onResume()
    }

    override fun build() {
        val goalBox = Lcd.box(this, p, t("Daily screen time goal"))
        val hasStats = UsageHelper.hasPermission(this)
        val used = if (hasStats) UsageHelper.todayMinutes(this) else -1L
        val goal = UsageGoals.dailyGoalMinutes(this)
        if (!hasStats) {
            goalBox.addView(Lcd.row(this, p, t("Usage access"), t("allow >")) { UsageHelper.requestPermission(this) })
        } else {
            goalBox.addView(Lcd.row(this, p, t("Today"), UsageMath.format(used * 60_000L)))
        }
        goalBox.addView(Lcd.row(this, p, t("Daily limit"), if (goal == 0) t("Off") + " >" else UsageMath.format(goal * 60_000L) + " >") {
            val opts = listOf(t("Off") to 0, "1h" to 60, "2h" to 120, "3h" to 180, "4h" to 240, "5h" to 300, "6h" to 360)
            AlertDialog.Builder(this).setTitle(t("Daily goal"))
                .setItems(opts.map { it.first }.toTypedArray()) { _, i ->
                    UsageGoals.setDailyGoalMinutes(this, opts[i].second); render()
                }.show()
        })
        add(goalBox)
        if (hasStats) usage()

        val pomBox = Lcd.box(this, p, "Pomodoro")
        pomBox.addView(Lcd.row(this, p, t(Pomodoro.phaseLabel(this)), PomodoroMath.formatRemaining(Pomodoro.remainingMs(this))))
        pomBox.addView(Lcd.keyRow(this, p, listOf(if (Pomodoro.isRunning(this)) t("Pause") else t("Start"), t("Reset")), 15f) { k ->
            if (k == t("Reset")) Pomodoro.reset(this) else Pomodoro.toggle(this)
            render()
        })
        add(pomBox)

        val detoxBox = Lcd.box(this, p, t("Detox mode"))
        val detoxOn = DetoxMode.isActive(this)
        if (detoxOn) {
            val rem = DetoxMode.remainingMinutes(this)
            detoxBox.addView(Lcd.row(this, p, t("Active"), if (rem < 0) t("Until turned off") else t("{0}m left", rem)))
            detoxBox.addView(Lcd.keyRow(this, p, listOf(t("End Detox")), 15f) { DetoxMode.deactivate(this); render() })
        } else {
            detoxBox.addView(Lcd.wrapped(this, t("Blocks distracting apps temporarily, keeping essentials open."), p.dim, 13f))
            detoxBox.addView(Lcd.keyRow(this, p, listOf("15m", "30m", "1h", "2h"), 14f) { k ->
                val min = when (k) { "15m" -> 15; "30m" -> 30; "1h" -> 60; else -> 120 }
                DetoxMode.activate(this, min); render()
            })
        }
        add(detoxBox)

        val focusBox = Lcd.box(this, p, t("Focus hours"))
        val activeNow = FocusHours.isActiveNow(this)
        focusBox.addView(Lcd.row(this, p, t("Status"), if (activeNow) t("Active") else t("Inactive")))
        focusBox.addView(Lcd.row(this, p, t("Code-locked apps"), "${Focus.guarded(this).size} >") {
            startActivity(Intent(this, FocusAppsActivity::class.java))
        })
        FocusHours.getWindows(this).forEach { w ->
            focusBox.addView(Lcd.row(
                this, p,
                "${FocusScheduleMath.formatWindow(w)} (${AlarmMath.label(w.daysMask) { t(it) }})",
                if (w.enabled) t("ON") else t("OFF")
            ) {
                FocusHours.toggleWindow(this, w.id); render()
            }.apply {
                setOnLongClickListener {
                    Lcd.confirm(this@WellbeingActivity, t("Remove this focus schedule?")) {
                        FocusHours.removeWindow(this@WellbeingActivity, w.id); render()
                    }
                    true
                }
            })
        }
        focusBox.addView(Lcd.row(this, p, t("+ Add focus schedule"), ">") { addFocusSchedule() })
        add(focusBox)

        val timerBox = Lcd.box(this, p, t("App timers"))
        val timers = AppTimers.getTimers(this)
        val byPkg = apps.associateBy { it.pkg }
        if (timers.isEmpty()) {
            timerBox.addView(Lcd.wrapped(this, t("No app timers set. Long-press any app or add one below."), p.dim, 13f))
        } else {
            timers.entries.sortedBy { byPkg[it.key]?.label ?: it.key }.forEach { (pkg, min) ->
                val name = byPkg[pkg]?.label ?: pkg
                timerBox.addView(Lcd.row(this, p, name.take(20), t("{0}m / day", min)) {
                    AppTimers.removeLimit(this, pkg)
                    Toast.makeText(this, t("Removed timer for {0}", name), Toast.LENGTH_SHORT).show()
                    render()
                })
            }
        }
        if (apps.isNotEmpty()) {
            timerBox.addView(Lcd.row(this, p, t("+ Set app timer"), ">") { pickAppForTimer() })
        }
        add(timerBox)
    }

    /** Screen time, where it went and unlocks, for today or the last 7 days. */
    private fun usage() {
        val time = Lcd.box(this, p, t("Screen time"))
        time.addView(Lcd.keyRow(this, p, listOf(if (week) t("Today") else "[${t("Today")}]", if (week) "[${t("Week")}]" else t("Week")), 16f) {
            week = it.trim('[', ']') == t("Week"); render()
        })
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (week) add(Calendar.DAY_OF_YEAR, -6)
        }.timeInMillis
        val end = System.currentTimeMillis()
        val (bucket, count) = if (week) 86_400_000L to 7 else 3_600_000L to 24
        val (events, unlocks) = readEvents(start, end)
        val tally = UsageMath.tally(events, start, end, bucket, count)
        time.addView(Lcd.text(this, UsageMath.format(tally.total), 34f, p.fg))
        time.addView(BarsView(this, tally.buckets, p.fg), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Lcd.dp(this, 56)))
        time.addView(Lcd.row(this, p, if (week) t("7 days ago") else t("12a   6a   12p   6p"), if (week) t("today") else t("12a")))
        if (Build.VERSION.SDK_INT >= 28) time.addView(Lcd.row(this, p, t("Unlocks"), unlocks.toString()))
        add(time)

        val top = tally.perApp.entries.sortedByDescending { it.value }.take(5)
        val most = top.firstOrNull()?.value ?: 1L
        val box = Lcd.box(this, p, t("Top apps"))
        top.forEach { (pkg, ms) ->
            val bar = "#".repeat(maxOf(1, (ms * 10 / most).toInt())).padEnd(10, '.')
            box.addView(Lcd.row(this, p, label(pkg).take(12).padEnd(13) + bar, UsageMath.format(ms)))
        }
        if (top.isEmpty()) box.addView(Lcd.row(this, p, t("No screen time yet"), ""))
        add(box)
    }

    /** Resume/pause events of other apps, plus the number of unlocks. */
    private fun readEvents(start: Long, end: Long): Pair<List<UsageMath.Ev>, Int> {
        val iter = (getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(start, end)
        val out = mutableListOf<UsageMath.Ev>()
        var unlocks = 0
        val e = UsageEvents.Event()
        while (iter.hasNextEvent()) {
            iter.getNextEvent(e)
            when {
                Build.VERSION.SDK_INT >= 28 && e.eventType == UsageEvents.Event.KEYGUARD_HIDDEN -> unlocks++
                e.packageName == packageName -> {}
                e.eventType == UsageMath.RESUMED || e.eventType == UsageMath.PAUSED ->
                    out.add(UsageMath.Ev(e.packageName, e.eventType, e.timeStamp))
            }
        }
        return out to unlocks
    }

    private fun label(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun addFocusSchedule() {
        TimePickerDialog(this, { _, sh, sm ->
            TimePickerDialog(this, { _, eh, em ->
                val presets = listOf(0x7f, 0x1f, 0x60)
                AlertDialog.Builder(this).setTitle(t("Repeat"))
                    .setItems(presets.map { days -> AlarmMath.label(days) { t(it) } }.toTypedArray()) { _, i ->
                        FocusHours.addWindow(
                            this,
                            FocusScheduleMath.FocusWindow(System.currentTimeMillis(), sh, sm, eh, em, presets[i])
                        )
                        render()
                    }.show()
            }, 17, 0, true).apply { setTitle(t("End time")) }.show()
        }, 9, 0, true).apply { setTitle(t("Start time")) }.show()
    }

    private fun pickAppForTimer() {
        val names = apps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this).setTitle(t("Choose app"))
            .setItems(names) { _, idx ->
                val app = apps[idx]
                val opts = listOf("15 min" to 15, "30 min" to 30, t("1 hour") to 60, t("2 hours") to 120)
                AlertDialog.Builder(this).setTitle(t("Daily limit: {0}", app.label))
                    .setItems(opts.map { it.first }.toTypedArray()) { _, j ->
                        AppTimers.setLimit(this, app.pkg, opts[j].second)
                        render()
                    }.show()
            }.show()
    }
}

/** Simple bar chart: one filled bar per value, scaled to the largest. */
class BarsView(context: Context, private val values: LongArray, color: Int) : View(context) {
    private val paint = Paint().apply { this.color = color }

    init {
        contentDescription = context.t("Screen time chart")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val max = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)
        val w = width.toFloat() / values.size
        values.forEachIndexed { i, v ->
            val h = height * v / max.toFloat()
            canvas.drawRect(i * w + w * 0.15f, height - h, (i + 1) * w - w * 0.15f, height.toFloat(), paint)
        }
        canvas.drawRect(0f, height - 2f, width.toFloat(), height.toFloat(), paint)
    }
}
