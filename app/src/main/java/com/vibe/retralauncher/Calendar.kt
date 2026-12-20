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
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Calendar: a month grid of the phone's calendars (Google and any account that syncs to Android) and of the Orto
 * account's calendar, read from its vault on Freenet as the Orto mini app does. New events go to a phone calendar or
 * to Orto; Sync copies what one side lacks to the other.
 */
class CalendarActivity : LcdScreen() {
    override val screenTitle = "Calendar"
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy

    private class Ev(val day: String, val start: Long, val end: Long, val allDay: Boolean, val title: String, val id: Long?, val source: String) {
        val key get() = CalendarMath.sameKey(day, allDay, start, title)
    }

    private var orto: JSONArray? = null // Orto's calendar as last read from Freenet; null until read
    private var busy: String? = null
    private var error: String? = null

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
            add(Lcd.wrapped(this, t("Allow calendar access to see the calendars on your phone (Google and every account that syncs)."), p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Allow calendar"))) { askPermissions() })
        }
        val ortoId = OrtoKey.id(this)
        if (ortoId != null && orto == null && busy == null && error == null) root.post { if (busy == null && orto == null) readOrto(ortoId) }
        val events = (if (canRead) phoneEvents() else emptyList()) + ortoEvents()
        val byDay = events.groupBy { it.day }

        val title = SimpleDateFormat("MMMM yyyy", I18n.locale(this)).format(Calendar.getInstance().apply { set(year, month, 1) }.time)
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
            SimpleDateFormat("EEEE d MMMM", I18n.locale(this)).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(selected)!!)
        }.getOrDefault(selected)
        val box = Lcd.box(this, p, label)
        if (day.isEmpty()) box.addView(Lcd.row(this, p, t("Nothing planned"), ""))
        day.forEach { e ->
            val time = if (e.allDay) t("all day") else OrtoMath.time(e.start)
            box.addView(Lcd.row(this, p, "$time  ${e.title.take(24)}", e.source + " >") { open(e) })
        }
        add(box)

        if (adding) addForm() else add(Lcd.row(this, p, t("+ New event"), "") {
            if (allowed(Manifest.permission.WRITE_CALENDAR) || ortoId != null) { adding = true; fields.clear(); render() } else askPermissions()
        })

        val box2 = Lcd.box(this, p, "Orto")
        busy?.let { box2.addView(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { box2.addView(Lcd.wrapped(this, it, p.dim)) }
        if (ortoId == null) {
            box2.addView(Lcd.row(this, p, t("Connect your Orto account"), ">") { startActivity(Intent(this, OrtoActivity::class.java)) })
        } else {
            orto?.let { box2.addView(Lcd.row(this, p, t("{0} events in Orto", ortoEvents().size), "")) }
            box2.addView(Lcd.row(this, p, t("Sync phone and Orto"), ">") { sync(ortoId) })
            box2.addView(Lcd.row(this, p, t("Refresh from Orto"), ">") { orto = null; error = null; readOrto(ortoId) })
            box2.addView(Lcd.text(this, t("Sync copies upcoming events each side lacks (from 30 days ago), matched by day, time and title."), 13f, p.dim))
        }
        add(box2)
    }

    // ---- Orto ----

    private fun readOrto(id: JSONObject) = ask(if (OrtoKey.events(this).length() == 0) t("Opening your Orto vault… (the first time takes a few seconds)") else t("Reading Orto…"),
        "ortoList", JSONArray().put(id).put("calendar")) { orto = JSONArray(it).also { e -> OrtoKey.saveEvents(this, e) } }

    private fun ortoValue(title: String, start: Long, end: Long, allDay: Boolean) = JSONObject().put("value", JSONObject()
        .put("title", title).put("start", start).put("end", maxOf(start, end)).put("allDay", allDay).put("notes", "").put("trash", false))

    private fun writeOrto(id: JSONObject, items: JSONArray, done: String) =
        ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put("calendar").put(items)) {
            toast(done); orto = null // read again, with Orto's other changes
        }

    /** Two-way copy: phone events Orto lacks go to Orto; Orto events the phone lacks go to the first writable phone calendar. */
    private fun sync(id: JSONObject) {
        if (orto == null) return toast(t("Wait for Orto to be read"))
        if (!allowed(Manifest.permission.WRITE_CALENDAR)) return askPermissions()
        val from = OrtoMath.today() - 30 * 86_400_000L
        val phone = syncablePhoneEvents(from)
        val mine = ortoEvents().filter { (if (it.allDay) OrtoMath.start(it.day, "") ?: it.start else it.start) >= from }
        val toOrto = CalendarMath.missing(phone, mine) { it.key }
        val toPhone = CalendarMath.missing(mine, phone) { it.key }
        val cal = writableCalendars().firstOrNull()
        if (toOrto.isEmpty() && (toPhone.isEmpty())) return toast(t("Already in sync"))
        val msg = t("Copy {0} phone events to Orto", toOrto.size) + (if (cal != null) t(" and {0} Orto events to {1}?", toPhone.size, cal.second) else t("? (no phone calendar takes new events)"))
        android.app.AlertDialog.Builder(this)
            .setMessage(msg)
            .setPositiveButton(t("Copy")) { _, _ ->
                var copied = 0
                if (cal != null) toPhone.forEach { e ->
                    val start = if (e.allDay) OrtoMath.start(e.day, "", TimeZone.getTimeZone("UTC")) ?: return@forEach else e.start
                    if (insert(cal.first, e.title, start, e.allDay, if (e.allDay) null else e.end)) copied++
                }
                if (toOrto.isEmpty()) { toast(t("Copied {0} to {1}", copied, cal?.second)); render(); return@setPositiveButton }
                val items = JSONArray()
                toOrto.forEach { e ->
                    // Orto keeps all-day events at local midnight, the phone at UTC midnight
                    val start = if (e.allDay) OrtoMath.start(e.day, "") ?: return@forEach else e.start
                    items.put(ortoValue(e.title, start, if (e.allDay) start else e.end, e.allDay))
                }
                writeOrto(id, items, t("Synced: {0} to Orto, {1} to the phone", items.length(), copied))
            }
            .setNegativeButton(t("Cancel"), null)
            .show()
    }

    /** One engine call with a status line; [ok] gets the JSON answer. */
    private fun ask(label: String, method: String, args: JSONArray, ok: (String) -> Unit) {
        busy = label; error = null; render()
        engine.call(method, args) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess(ok).onFailure { error = t("{0}. Is the Freenet node running? (Freenet app, Node)", it.message) }
            render()
        }
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    private fun shift(delta: Int) {
        val c = Calendar.getInstance().apply { set(year, month, 1); add(Calendar.MONTH, delta) }
        year = c.get(Calendar.YEAR); month = c.get(Calendar.MONTH)
        selected = CalendarMath.dayKey(year, month, 1)
    }

    private fun monthGrid(busy: Set<String>): View {
        val first = Calendar.getInstance().firstDayOfWeek
        val grid = GridLayout(this).apply { columnCount = 7 }
        val names = SimpleDateFormat("EEEEE", I18n.locale(this))
        fun cellParams(i: Int) = GridLayout.LayoutParams().apply {
            width = 0; height = ViewGroup.LayoutParams.WRAP_CONTENT
            columnSpec = GridLayout.spec(i % 7, 1f)
        }
        (0 until 7).forEach { i ->
            val c = Calendar.getInstance().apply { set(Calendar.DAY_OF_WEEK, (first - 1 + i) % 7 + 1) }
            grid.addView(Lcd.text(this, names.format(c.time), 13f, p.dim).apply { centered = true; layoutParams = cellParams(i) })
        }
        val today = CalendarMath.dayKey(System.currentTimeMillis(), false)
        CalendarMath.monthCells(year, month, first).forEachIndexed { i, d ->
            val key = d?.let { CalendarMath.dayKey(year, month, it) }
            val on = key == selected
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(4), 0, dp(4))
                layoutParams = cellParams(i).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) }
                if (d == null) return@apply
                contentDescription = key + if (key in busy) t(", events") else ""
                if (on) background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(p.fg) }
                else if (key == today) background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setStroke(dp(1), p.fg) }
                addView(Lcd.text(this@CalendarActivity, "$d", 17f, if (on) p.bg else p.fg).apply { centered = true },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                // a square dot under days with events
                addView(View(this@CalendarActivity).apply {
                    if (key in busy) background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(if (on) p.bg else p.fg) }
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
        val ortoId = OrtoKey.id(this)
        val cals = (if (allowed(Manifest.permission.WRITE_CALENDAR)) writableCalendars() else emptyList()) +
            (if (ortoId != null) listOf(-1L to "Orto") else emptyList())
        val form = Lcd.box(this, p, t("New event"))
        if (cals.isEmpty()) {
            form.addView(Lcd.wrapped(this, t("No calendar on this phone takes new events. Add an account (e.g. Google) in system settings."), p.dim))
            add(form); return
        }
        target = target.coerceIn(0, cals.lastIndex)
        val name = field("title", t("Title"))
        val date = field("date", t("Date: yyyy-mm-dd"), selected)
        val time = field("time", t("Time: hh:mm (empty: all day)"))
        listOf(name, date, time).forEachIndexed { i, f ->
            form.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { if (i > 0) topMargin = dp(6) })
        }
        form.addView(Lcd.row(this, p, t("Calendar"), cals[target].second.take(22) + if (cals.size > 1) " >" else "") {
            target = (target + 1) % cals.size; render()
        })
        form.addView(Lcd.keyRow(this, p, listOf(t("Save"), t("Cancel")), 15f) { k ->
            if (k == t("Cancel")) { adding = false; fields.clear(); render(); return@keyRow }
            val allDay = time.text.isBlank()
            val toOrto = cals[target].first == -1L
            // all-day events: UTC midnight on the phone, as Android's calendar provider expects; local midnight in Orto
            val start = OrtoMath.start(date.text.toString(), time.text.toString(), if (allDay && !toOrto) TimeZone.getTimeZone("UTC") else TimeZone.getDefault())
            when {
                name.text.isBlank() -> toast(t("Give the event a title"))
                start == null -> toast(t("Date as 2026-12-31, time as 14:30"))
                toOrto -> {
                    selected = date.text.toString().trim(); adding = false; fields.clear()
                    writeOrto(ortoId!!, JSONArray().put(ortoValue(name.text.toString().trim(), start, if (allDay) start else start + 3_600_000L, allDay)), t("Saved in Orto"))
                }
                else -> {
                    val ok = insert(cals[target].first, name.text.toString().trim(), start, allDay)
                    toast(if (ok) t("Saved in {0}", cals[target].second) else t("Could not save the event"))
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
                    out += Ev(CalendarMath.dayKey(c.getLong(0), allDay), c.getLong(0), c.getLong(0), allDay, c.getString(1) ?: t("(no title)"),
                        c.getLong(3), (c.getString(4) ?: t("Phone")).take(12))
                }
                out
            }
        }.getOrNull().orEmpty()
    }

    /** Orto's events as last read (from Freenet now, or the copy kept from the last read while that runs). */
    private fun ortoEvents(): List<Ev> {
        if (OrtoKey.id(this) == null) return emptyList()
        val list = orto ?: OrtoKey.events(this)
        return (0 until list.length()).map { list.getJSONObject(it) }.filter { !it.optBoolean("trash") && it.has("start") }.map {
            val start = it.optLong("start")
            Ev(CalendarMath.dayKey(start, false), start, it.optLong("end", start), it.optBoolean("allDay"),
                it.optString("title").ifBlank { t("(no title)") }, null, "Orto")
        }
    }

    /**
     * Single (not repeating) events from [from] on, in every visible calendar, for Sync.
     * shortcut: repeating events are left out, since Orto has no repeat rule; copy them by hand if needed.
     */
    private fun syncablePhoneEvents(from: Long): List<Ev> = runCatching {
        contentResolver.query(CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.ALL_DAY, CalendarContract.Events.TITLE),
            "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.RRULE} IS NULL AND ${CalendarContract.Events.DELETED} = 0 AND ${CalendarContract.Events.VISIBLE} = 1",
            arrayOf((from - 86_400_000L).toString()), null)?.use { c ->
            val out = mutableListOf<Ev>()
            while (c.moveToNext()) {
                val allDay = c.getInt(2) == 1
                val title = c.getString(3)?.takeIf { it.isNotBlank() } ?: continue
                out += Ev(CalendarMath.dayKey(c.getLong(0), allDay), c.getLong(0), if (c.isNull(1)) c.getLong(0) else c.getLong(1), allDay, title, null, t("Phone"))
            }
            out
        }
    }.getOrNull().orEmpty()

    /** Calendars that take new events, primary first, as (id, name). */
    private fun writableCalendars(): List<Pair<Long, String>> = runCatching {
        contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.IS_PRIMARY),
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${CalendarContract.Calendars.VISIBLE} = 1",
            arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()), null)?.use { c ->
            val out = mutableListOf<Triple<Long, String, Boolean>>()
            while (c.moveToNext()) out += Triple(c.getLong(0), c.getString(1) ?: t("Calendar"), c.getInt(2) == 1)
            out.sortedBy { !it.third }.map { it.first to it.second }
        }
    }.getOrNull().orEmpty()

    private fun insert(calendar: Long, title: String, start: Long, allDay: Boolean, end: Long? = null): Boolean = runCatching {
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendar)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, end?.takeIf { it > start } ?: (start + if (allDay) 86_400_000L else 3_600_000L))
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
            toast(t("No calendar app to open it"))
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
