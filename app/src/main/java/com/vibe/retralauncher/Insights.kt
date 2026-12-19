package com.vibe.retralauncher

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import java.util.Calendar

/** Insights: screen time, where it went and unlocks, for today or the last 7 days. */
class InsightsActivity : LcdScreen() {
    override val screenTitle = "Insights"
    private var week = false

    override fun build() {
        if (!allowed()) {
            add(Lcd.text(this, t("Insights needs usage access to count screen time. Nothing leaves the phone."), 15f, p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Allow usage access"))) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            })
            return
        }
        add(Lcd.keyRow(this, p, listOf(if (week) t("Today") else "[${t("Today")}]", if (week) "[${t("Week")}]" else t("Week")), 16f) {
            week = it.trim('[', ']') == t("Week"); render()
        })

        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (week) add(Calendar.DAY_OF_YEAR, -6)
        }
        val start = cal.timeInMillis
        val end = System.currentTimeMillis()
        val (bucket, count) = if (week) 86_400_000L to 7 else 3_600_000L to 24
        val (events, unlocks) = readEvents(start, end)
        val tally = UsageMath.tally(events, start, end, bucket, count)

        val time = Lcd.box(this, p, t("Screen time"))
        time.addView(Lcd.text(this, UsageMath.format(tally.total), 34f, p.fg))
        time.addView(BarsView(this, tally.buckets, p.fg), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Lcd.dp(this, 56)))
        time.addView(Lcd.row(this, p, if (week) t("7 days ago") else "12a   6a   12p   6p", if (week) t("today") else "12a"))
        add(time)

        val top = tally.perApp.entries.sortedByDescending { it.value }.take(5)
        val most = top.firstOrNull()?.value ?: 1L
        val apps = Lcd.box(this, p, t("Top apps"))
        top.forEach { (pkg, ms) ->
            val bar = "#".repeat(maxOf(1, (ms * 10 / most).toInt())).padEnd(10, '.')
            apps.addView(Lcd.row(this, p, label(pkg).take(12).padEnd(13) + bar, UsageMath.format(ms)))
        }
        if (top.isEmpty()) apps.addView(Lcd.row(this, p, t("No screen time yet"), ""))
        add(apps)

        if (Build.VERSION.SDK_INT >= 28) {
            val pick = Lcd.box(this, p, t("Pickups"))
            pick.addView(Lcd.row(this, p, t("Unlocks"), unlocks.toString()))
            add(pick)
        }
    }

    private fun allowed(): Boolean {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Resume/pause events of other apps, plus the number of unlocks. */
    private fun readEvents(start: Long, end: Long): Pair<List<UsageMath.Ev>, Int> {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val iter = usm.queryEvents(start, end)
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
}

/** Simple bar chart: one filled bar per value, scaled to the largest. */
class BarsView(context: Context, private val values: LongArray, color: Int) : View(context) {
    private val paint = Paint().apply { this.color = color }

    init {
        contentDescription = "Screen time chart"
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
