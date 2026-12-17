package com.vibe.retralauncher

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.provider.CalendarContract
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Calendar: a month grid of the phone's calendars (Google and any account that syncs to Android) and of Orto's events
 * (as the Orto mini app last read them). New events go to a phone calendar, so they sync like any other.
 */
class CalendarActivity : LcdScreen() {
    override val screenTitle = "Calendar"

    private class Ev(val day: String, val start: Long, val allDay: Boolean, val title: String, val id: Long?, val source: String)

    private var year = 0
    private var month = 0
    private var selected = ""
    private var adding = false
    private var target = 0 // index into writableCalendars()
    private val fields = mutableMapOf<String, EditText>()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        goToday()
    }

    private fun goToday() {
        val now = Calendar.getInstance()
        year = now.get(Calendar.YEAR); month = now.get(Calendar.MONTH)
        selected = CalendarMath.dayKey(System.currentTimeMillis(), false)
    }

    override fun build() {
        val canRead = allowed(Manifest.permission.READ_CALENDAR)
        if (!canRead) {
            add(Lcd.wrapped(this, "Allow calendar access to see the calendars on your phone (Google and every account that syncs).", p.dim))
            add(Lcd.keyRow(this, p, listOf("Allow calendar")) { askPermissions() })
        }
        val events = (if (canRead) phoneEvents() else emptyList()) + ortoEvents()
        val byDay = events.groupBy { it.day }

        val title = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Calendar.getInstance().apply { set(year, month, 1) }.time)
        add(Lcd.keyRow(this, p, listOf("<", title.replaceFirstChar { it.uppercase() }, ">"), 17f) { k ->
            when (k) {
                "<" -> shift(-1)
                ">" -> shift(1)
                else -> goToday()
            }
            adding = false; render()
        })
        add(monthGrid(byDay.keys))

        val day = byDay[selected].orEmpty().sortedWith(compareBy({ !it.allDay }, { it.start }))
        val label = runCatching {
            SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(selected)!!)
        }.getOrDefault(selected)
        val box = Lcd.box(this, p, label)
        if (day.isEmpty()) box.addView(Lcd.row(this, p, "Nothing planned", ""))
        day.forEach { e ->
            val time = if (e.allDay) "all day" else OrtoMath.time(e.start)
            box.addView(Lcd.row(this, p, "$time  ${e.title.take(24)}", e.source + " >") { open(e) })
        }
        add(box)

        if (adding) addForm() else add(Lcd.row(this, p, "+ New event", "") {
            if (allowed(Manifest.permission.WRITE_CALENDAR)) { adding = true; fields.clear(); render() } else askPermissions()
        })

        val orto = Lcd.box(this, p, "Orto")
        val count = OrtoKey.events(this).length()
        orto.addView(Lcd.row(this, p, if (OrtoKey.id(this) == null) "Connect your Orto account" else "$count Orto events", "Open Orto >") {
            startActivity(Intent(this, OrtoActivity::class.java))
        })
        orto.addView(Lcd.text(this, "Shown as Orto last read them: open Orto to refresh or edit them.", 13f, p.dim))
        add(orto)
    }

    private fun shift(delta: Int) {
        val c = Calendar.getInstance().apply { set(year, month, 1); add(Calendar.MONTH, delta) }
        year = c.get(Calendar.YEAR); month = c.get(Calendar.MONTH)
        selected = CalendarMath.dayKey(year, month, 1)
    }

    private fun monthGrid(busy: Set<String>): View {
        val first = Calendar.getInstance().firstDayOfWeek
        val grid = GridLayout(this).apply { columnCount = 7 }
        val names = SimpleDateFormat("EEEEE", Locale.getDefault())
        fun cellParams(i: Int) = GridLayout.LayoutParams().apply {
            width = 0; height = ViewGroup.LayoutParams.WRAP_CONTENT
            columnSpec = GridLayout.spec(i % 7, 1f)
        }
        (0 until 7).forEach { i ->
            val c = Calendar.getInstance().apply { set(Calendar.DAY_OF_WEEK, (first - 1 + i) % 7 + 1) }
            grid.addView(Lcd.text(this, names.format(c.time), 13f, p.dim).apply { centered = true; layoutParams = cellParams(i) })
        }
        val today = CalendarMath.dayKey(System.currentTimeMillis(), false)
        val modern = ThemeManager.modern(this)
        CalendarMath.monthCells(year, month, first).forEachIndexed { i, d ->
            val key = d?.let { CalendarMath.dayKey(year, month, it) }
            val on = key == selected
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(4), 0, dp(4))
                layoutParams = cellParams(i).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) }
                if (d == null) return@apply
                contentDescription = key + if (key in busy) ", events" else ""
                if (on) background = GradientDrawable().apply { if (modern) cornerRadius = dp(14).toFloat(); setColor(p.fg) }
                else if (key == today) background = GradientDrawable().apply { if (modern) cornerRadius = dp(14).toFloat(); setStroke(dp(1), p.fg) }
                addView(Lcd.text(this@CalendarActivity, "$d", 17f, if (on) p.bg else p.fg).apply { centered = true },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                // a square dot under days with events
                addView(View(this@CalendarActivity).apply {
                    if (key in busy) background = GradientDrawable().apply { if (modern) cornerRadius = dp(2).toFloat(); setColor(if (on) p.bg else p.fg) }
                }, LinearLayout.LayoutParams(dp(4), dp(4)).apply { topMargin = dp(2) })
                setOnClickListener { Sounds.key(this@CalendarActivity); selected = key!!; render() }
            })
        }
        return grid.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        }
    }

    private fun addForm() {
        val cals = writableCalendars()
        val form = Lcd.box(this, p, "New event")
        if (cals.isEmpty()) {
            form.addView(Lcd.wrapped(this, "No calendar on this phone takes new events. Add an account (e.g. Google) in system settings.", p.dim))
            add(form); return
        }
        target = target.coerceIn(0, cals.lastIndex)
        val name = field("title", "Title")
        val date = field("date", "Date: yyyy-mm-dd", selected)
        val time = field("time", "Time: hh:mm (empty: all day)")
        listOf(name, date, time).forEachIndexed { i, f ->
            form.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { if (i > 0) topMargin = dp(6) })
        }
        form.addView(Lcd.row(this, p, "Calendar", cals[target].second.take(22) + if (cals.size > 1) " >" else "") {
            target = (target + 1) % cals.size; render()
        })
        form.addView(Lcd.keyRow(this, p, listOf("Save", "Cancel"), 15f) { k ->
            if (k == "Cancel") { adding = false; fields.clear(); render(); return@keyRow }
            val allDay = time.text.isBlank()
            // all-day events are stored at UTC midnight, as Android's calendar provider expects
            val start = OrtoMath.start(date.text.toString(), time.text.toString(), if (allDay) TimeZone.getTimeZone("UTC") else TimeZone.getDefault())
            when {
                name.text.isBlank() -> toast("Give the event a title")
                start == null -> toast("Date as 2026-12-31, time as 14:30")
                else -> {
                    val ok = insert(cals[target].first, name.text.toString().trim(), start, allDay)
                    toast(if (ok) "Saved in ${cals[target].second}" else "Could not save the event")
                    if (ok) { selected = date.text.toString().trim(); adding = false; fields.clear() }
                    render()
                }
            }
        })
        add(form)
    }

    private fun field(key: String, hint: String, value: String = ""): EditText {
        val old = fields[key]?.text?.toString() // a redraw must not drop what is being typed
        return Lcd.input(this, p, hint).apply { setText(old ?: value) }.also { fields[key] = it }
    }

    /** Events of the shown month, with a week's margin either side. */
    private fun phoneEvents(): List<Ev> {
        val from = Calendar.getInstance().apply { set(year, month, 1, 0, 0, 0); add(Calendar.DAY_OF_MONTH, -7) }.timeInMillis
        val to = Calendar.getInstance().apply { set(year, month, 1, 0, 0, 0); add(Calendar.MONTH, 1); add(Calendar.DAY_OF_MONTH, 7) }.timeInMillis
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(from.toString()).appendPath(to.toString()).build()
        val cols = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.CALENDAR_DISPLAY_NAME)
        return runCatching {
            contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN)?.use { c ->
                val out = mutableListOf<Ev>()
                while (c.moveToNext()) {
                    val allDay = c.getInt(2) == 1
                    // shortcut: an event shows on its first day only; spread multi-day events if that is missed.
                    out += Ev(CalendarMath.dayKey(c.getLong(0), allDay), c.getLong(0), allDay, c.getString(1) ?: "(no title)",
                        c.getLong(3), (c.getString(4) ?: "Phone").take(12))
                }
                out
            }
        }.getOrNull().orEmpty()
    }

    private fun ortoEvents(): List<Ev> {
        val list = OrtoKey.events(this)
        return (0 until list.length()).map { list.getJSONObject(it) }.filter { !it.optBoolean("trash") && it.has("start") }.map {
            val start = it.optLong("start")
            Ev(CalendarMath.dayKey(start, false), start, it.optBoolean("allDay"), it.optString("title").ifBlank { "(no title)" }, null, "Orto")
        }
    }

    /** Calendars that take new events, primary first, as (id, name). */
    private fun writableCalendars(): List<Pair<Long, String>> = runCatching {
        contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.IS_PRIMARY),
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${CalendarContract.Calendars.VISIBLE} = 1",
            arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), null)?.use { c ->
            val out = mutableListOf<Triple<Long, String, Boolean>>()
            while (c.moveToNext()) out += Triple(c.getLong(0), c.getString(1) ?: "Calendar", c.getInt(2) == 1)
            out.sortedBy { !it.third }.map { it.first to it.second }
        }
    }.getOrNull().orEmpty()

    private fun insert(calendar: Long, title: String, start: Long, allDay: Boolean): Boolean = runCatching {
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendar)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, start + if (allDay) 86_400_000L else 3_600_000L)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else TimeZone.getDefault().id)
        }
        contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) != null
    }.getOrDefault(false)

    /** Phone events open in the phone's calendar app (to edit or delete them); Orto events in the Orto mini app. */
    private fun open(e: Ev) {
        if (e.id == null) { startActivity(Intent(this, OrtoActivity::class.java)); return }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.id)))
        } catch (x: android.content.ActivityNotFoundException) {
            toast("No calendar app to open it")
        }
    }

    private fun askPermissions() =
        requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), 1)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private fun allowed(perm: String) = checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int) = Lcd.dp(this, v)
}
