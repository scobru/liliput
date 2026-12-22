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
 * to Orto; Sync copies what one side lacks to the other and carries over later edits and deletions.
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
            box2.addView(Lcd.wrapped(this, t("Sync copies the events each side lacks (from 30 days ago; repeating ones up to 60 days ahead), then keeps edits and deletions aligned."), p.dim))
        }
        add(box2)
    }

    // ---- Orto ----

    private fun readOrto(id: JSONObject) = ask(if (OrtoKey.events(this).length() == 0) t("Opening your Orto vault… (the first time takes a few seconds)") else t("Reading Orto…"),
        "ortoList", JSONArray().put(id).put("calendar")) { gotOrto(it) }

    private fun ortoValue(title: String, start: Long, end: Long, allDay: Boolean) = JSONObject().put("value", JSONObject()
        .put("title", title).put("start", start).put("end", maxOf(start, end)).put("allDay", allDay).put("notes", "").put("trash", false))

    private fun writeOrto(id: JSONObject, items: JSONArray, done: String) =
        ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put("calendar").put(items)) {
            toast(done); orto = null // read again, with Orto's other changes
        }

    private fun gotOrto(json: String) {
        orto = JSONArray(json).also { OrtoKey.saveEvents(this, it) }
        if (allowed(Manifest.permission.READ_CALENDAR)) syncPlan()?.let { OrtoKey.saveCalendarLinks(this, it.links) }
    }

    /** Reads Orto again, so that nothing is decided or overwritten from an old copy, then asks before changing anything. */
    private fun sync(id: JSONObject) {
        if (busy != null) return toast(t("Wait for Orto to be read"))
        if (!allowed(Manifest.permission.READ_CALENDAR) || !allowed(Manifest.permission.WRITE_CALENDAR)) return askPermissions()
        ask(t("Reading Orto…"), "ortoList", JSONArray().put(id).put("calendar")) {
            gotOrto(it)
            val plan = syncPlan()
            when {
                plan == null -> toast(t("Could not read the phone's calendars"))
                plan.isEmpty -> toast(t("Already in sync"))
                else -> confirmSync(id, plan)
            }
        }
    }

    private fun confirmSync(id: JSONObject, plan: CalPlan) {
        val cal = writableCalendars().firstOrNull()
        if (cal == null && plan.newOnPhone.isNotEmpty()) toast(t("No phone calendar takes new events"))
        fun names(list: List<CalItem>) = list.take(8).joinToString("") { "\n- ${it.day} ${it.title.trim().take(30)}" } + if (list.size > 8) "\n- …" else ""
        val lines = listOfNotNull(
            plan.newInOrto.size.takeIf { it > 0 }?.let { t("New in Orto: {0}", it) },
            plan.newOnPhone.size.takeIf { it > 0 && cal != null }?.let { t("New in {0}: {1}", cal!!.second, it) },
            plan.editOrto.size.takeIf { it > 0 }?.let { t("Updated in Orto: {0}", it) },
            plan.editPhone.takeIf { it.isNotEmpty() }?.let { t("Updated on the phone: {0}", it.size) + names(it.map { e -> e.first }) },
            plan.trashOrto.takeIf { it.isNotEmpty() }?.let { t("To Orto's trash: {0}", it.size) + names(it) },
            plan.removePhone.takeIf { it.isNotEmpty() }?.let { t("Deleted from the phone: {0}", it.size) + names(it) })
        if (lines.isEmpty()) return
        android.app.AlertDialog.Builder(this)
            .setTitle(t("Sync phone and Orto"))
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(t("Sync")) { _, _ -> applySync(id, plan, cal?.first) }
            .setNegativeButton(t("Cancel"), null)
            .show()
    }

    private fun applySync(id: JSONObject, plan: CalPlan, cal: Long?) {
        var failed = 0
        if (cal != null) plan.newOnPhone.forEach { e ->
            val start = if (e.allDay) OrtoMath.start(e.day, "", TimeZone.getTimeZone("UTC")) else e.start
            if (start == null || !insert(cal, e.title, start, e.allDay, if (e.allDay) null else e.end)) failed++
        }
        plan.editPhone.forEach { (from, to) -> if (!editPhone(from, to)) failed++ }
        plan.removePhone.forEach { if (!removePhone(it)) failed++ }
        val done = if (failed == 0) t("Synced") else t("Synced, but {0} changes failed on the phone", failed)

        val raw = orto.orEmpty().associateBy { it.optString("soul") }
        val items = JSONArray()
        plan.newInOrto.forEach { e ->
            // Orto keeps all-day events at local midnight, the phone at UTC midnight
            val start = if (e.allDay) OrtoMath.start(e.day, "") ?: return@forEach else e.start
            items.put(ortoValue(e.title.trim(), start, if (e.allDay) start else e.end, e.allDay))
        }
        plan.editOrto.forEach { (from, to) ->
            val start = if (from.allDay) OrtoMath.start(from.day, "") ?: return@forEach else from.start
            val end = if (!from.allDay) from.end else if (to.allDay) start + (to.end - to.start) else start
            val value = JSONObject(raw.getValue(to.id).toString()).put("title", from.title.trim()).put("start", start)
                .put("end", maxOf(start, end)).put("allDay", from.allDay).put("trash", false)
            items.put(JSONObject().put("soul", to.id).put("value", value))
        }
        plan.trashOrto.forEach { items.put(JSONObject().put("soul", it.id).put("value", JSONObject(raw.getValue(it.id).toString()).put("trash", true))) }
        if (items.length() > 0) return writeOrto(id, items, done)
        syncPlan()?.let { OrtoKey.saveCalendarLinks(this, it.links) }
        toast(done); render()
    }

    private fun JSONArray?.orEmpty(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

    /** What Sync would do now, from Orto as last read; null when the phone's calendars could not be read. */
    private fun syncPlan(): CalPlan? {
        val from = OrtoMath.today() - 30 * DAY
        val to = OrtoMath.today() + 61 * DAY
        val links = OrtoKey.calendarLinks(this)
        val (phone, readable) = runCatching { syncablePhoneEvents(from, to, links) }.getOrNull() ?: return null
        val seen = phone.map { it.cal }.toSet()
        val anyOccurrence = phone.any { '@' in it.id }
        val lastDay = CalendarMath.dayKey(to - DAY, false)
        return CalendarSync.plan(phone, ortoItems(), links, CalendarMath.dayKey(from, false), OrtoSync.keepLocal(this)) { l ->
            // an account being removed, hidden or downloaded again shows no events: that is not a deletion
            l.cal in readable && l.cal in seen && ('@' !in l.phone || (anyOccurrence && l.day <= lastDay))
        }
    }

    private fun ortoItems(): List<CalItem> = orto.orEmpty().filter { it.has("start") }.map {
        val start = it.optLong("start")
        CalItem(it.getString("soul"), CalendarMath.dayKey(start, false), start, maxOf(start, it.optLong("end", start)), it.optBoolean("allDay"),
            it.optString("title").ifBlank { t("(no title)") }, trash = it.optBoolean("trash"))
    }

    /** One engine call with a status line; [ok] gets the JSON answer. */
    private fun ask(label: String, method: String, args: JSONArray, ok: (String) -> Unit) {
        busy = label; error = null; render()
        engine.call(method, args) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess(ok).onFailure { error = OrtoKey.failed(this, it.message) }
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
     * The phone's events for Sync, with the ids of the calendars that can be trusted to be complete: single events from
     * [from] on, and each date of repeating events up to [to] (Orto has no repeat rule). Throws when a read fails.
     */
    private fun syncablePhoneEvents(from: Long, to: Long, links: List<CalLink>): Pair<List<CalItem>, Set<Long>> {
        val readable = mutableSetOf<Long>()
        val writable = mutableSetOf<Long>()
        contentResolver.query(CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.SYNC_EVENTS, CalendarContract.Calendars.ACCOUNT_TYPE), "${CalendarContract.Calendars.VISIBLE} = 1", null, null)!!.use { c ->
            while (c.moveToNext()) {
                if (c.getInt(2) == 1 || c.getString(3) == CalendarContract.ACCOUNT_TYPE_LOCAL) readable += c.getLong(0)
                if (c.getInt(1) >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) writable += c.getLong(0)
            }
        }
        val guests = mutableMapOf<Long, Int>()
        contentResolver.query(CalendarContract.Attendees.CONTENT_URI, arrayOf(CalendarContract.Attendees.EVENT_ID), null, null, null)!!.use { c ->
            while (c.moveToNext()) guests.merge(c.getLong(0), 1, Int::plus)
        }
        // changing an event with guests could write to them, so those only go from the phone to Orto
        fun fixed(cal: Long, row: Long) = cal !in writable || (guests[row] ?: 0) > 1

        val out = mutableListOf<CalItem>()
        val series = mutableMapOf<Long, Long>() // repeating event to its calendar
        // linked events are read whatever their date, so that one moved far back does not look deleted
        val known = links.mapNotNull { it.phone.substringBefore('@').toLongOrNull() }.toSet().joinToString(",").ifEmpty { "-1" }
        val f = CalendarContract.Events.DTSTART
        contentResolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID, f, CalendarContract.Events.DTEND, CalendarContract.Events.ALL_DAY,
            CalendarContract.Events.TITLE, CalendarContract.Events.CALENDAR_ID, CalendarContract.Events.RRULE, CalendarContract.Events.RDATE,
            CalendarContract.Events.ORIGINAL_ID, CalendarContract.Events.ORIGINAL_INSTANCE_TIME),
            "${CalendarContract.Events.DELETED} = 0 AND ${CalendarContract.Events.VISIBLE} = 1" +
                " AND (${CalendarContract.Events.STATUS} IS NULL OR ${CalendarContract.Events.STATUS} != ${CalendarContract.Events.STATUS_CANCELED})" +
                " AND ($f >= ${from - DAY} OR ${CalendarContract.Events.RRULE} IS NOT NULL OR ${CalendarContract.Events.RDATE} IS NOT NULL" +
                " OR ${CalendarContract.Events._ID} IN ($known) OR ${CalendarContract.Events.ORIGINAL_ID} IN ($known))",
            null, null)!!.use { c ->
            while (c.moveToNext()) {
                val row = c.getLong(0); val cal = c.getLong(5)
                if (!c.getString(6).isNullOrEmpty() || !c.getString(7).isNullOrEmpty()) { series[row] = cal; continue }
                val allDay = c.getInt(3) == 1
                val start = c.getLong(1)
                // one changed date of a repeating event keeps the id of the date it replaces
                val id = if (c.isNull(8) || c.isNull(9)) "$row" else "${c.getLong(8)}@${c.getLong(9)}"
                out += CalItem(id, CalendarMath.dayKey(start, allDay), start, if (c.isNull(2)) start else c.getLong(2), allDay,
                    c.getString(4).orEmpty(), cal, row, fixed(cal, row))
            }
        }
        val dates = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("${from - DAY}").appendPath("$to").build()
        contentResolver.query(dates, arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.TITLE), null, null, null)!!.use { c ->
            while (c.moveToNext()) {
                val row = c.getLong(0)
                val cal = series[row] ?: continue
                val allDay = c.getInt(3) == 1
                val start = c.getLong(1)
                out += CalItem("$row@$start", CalendarMath.dayKey(start, allDay), start, c.getLong(2), allDay, c.getString(4).orEmpty(), cal, row, fixed(cal, row))
            }
        }
        return out.sortedBy { it.start } to readable
    }

    /** One date of a repeating event that has not been changed yet: changing it means adding an exception to the series. */
    private fun exceptionOf(e: CalItem) = e.id.takeIf { it.startsWith("${e.row}@") }?.substringAfter('@')?.toLong()

    private fun editPhone(from: CalItem, to: CalItem): Boolean = runCatching {
        val start = if (from.allDay) OrtoMath.start(from.day, "", TimeZone.getTimeZone("UTC"))!! else from.start
        // Orto shows an all-day event on one day: one that lasts longer on the phone keeps its length
        val length = if (!from.allDay) (from.end - from.start).takeIf { it > 0 } ?: 3_600_000L else if (to.allDay) maxOf(DAY, to.end - to.start) else DAY
        val values = ContentValues().apply {
            put(CalendarContract.Events.TITLE, from.title.trim())
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.ALL_DAY, if (from.allDay) 1 else 0)
            if (from.allDay != to.allDay) put(CalendarContract.Events.EVENT_TIMEZONE, if (from.allDay) "UTC" else TimeZone.getDefault().id)
        }
        val date = exceptionOf(to)
        if (date == null) {
            values.put(CalendarContract.Events.DTEND, start + length)
            contentResolver.update(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, to.row), values, null, null) > 0
        } else {
            values.put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, date)
            values.put(CalendarContract.Events.DURATION, if (from.allDay) "P${length / DAY}D" else "P${length / 1000}S")
            addException(to.row, values)
        }
    }.getOrDefault(false)

    private fun removePhone(e: CalItem): Boolean = runCatching {
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.row)
        val cancelled = ContentValues().apply { put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CANCELED) }
        val date = exceptionOf(e)
        when {
            date != null -> addException(e.row, cancelled.apply { put(CalendarContract.Events.ORIGINAL_INSTANCE_TIME, date) })
            '@' in e.id -> contentResolver.update(uri, cancelled, null, null) > 0 // deleting the changed date would bring the original back
            else -> contentResolver.delete(uri, null, null) > 0
        }
    }.getOrDefault(false)

    private fun addException(series: Long, values: ContentValues): Boolean {
        val uri = contentResolver.insert(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_EXCEPTION_URI, series), values)
        return uri != null && ContentUris.parseId(uri) > 0
    }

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

    private companion object {
        const val DAY = 86_400_000L
    }
}
