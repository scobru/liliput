package com.vibe.retralauncher

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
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
 * account's calendar, read from its vault on Freenet as the Orto mini app does. Events can be added, changed and deleted
 * here; a change to a phone event also reaches its Orto copy, which is not listed twice. New events go to a phone calendar or
 * to Orto; Sync copies what one side lacks to the other and carries over later edits and deletions.
 */
class CalendarActivity : LcdScreen() {
    override val screenTitle = "Calendar"
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy

    private class Ev(val day: String, val start: Long, val end: Long, val allDay: Boolean, val title: String, val source: String,
                     val row: Long = 0, val cal: Long = 0, val soul: String? = null) {
        val key get() = CalendarMath.sameKey(day, allDay, start, title)
    }

    /** The event open in the form; [item] is null for a new one, and [soul] its Orto record, if it has one. */
    private class Edit(val item: CalItem?, val soul: String? = null, val notes: String = "", val source: String = "") {
        val onPhone get() = item != null && item.row != 0L
    }

    private var orto: JSONArray? = null // Orto's calendar as last read from Freenet; null until read
    private var busy: String? = null
    private var error: String? = null

    private var year = 0
    private var month = 0
    private var selected = ""
    private var editing: Edit? = null
    private var repeat = 0 // index into REPEATS
    private var target = 0 // index into writableCalendars()
    private val fields = mutableMapOf<String, EditText>()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        goToday()
        intent.getStringExtra("day")?.split('-')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 3 }?.let { (y, m, d) ->
            year = y; month = m - 1; selected = CalendarMath.dayKey(y, m - 1, d)
        }
    }

    private fun goToday() {
        val now = Calendar.getInstance()
        year = now.get(Calendar.YEAR); month = now.get(Calendar.MONTH)
        selected = CalendarMath.dayKey(System.currentTimeMillis(), false)
    }

    override fun build() {
        editing?.let { return form(it) }
        val canRead = allowed(Manifest.permission.READ_CALENDAR)
        if (!canRead) {
            add(Lcd.wrapped(this, t("Allow calendar access to see the calendars on your phone (Google and every account that syncs)."), p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Allow calendar"))) { askPermissions() })
        }
        val ortoId = OrtoKey.id(this)
        if (ortoId != null && orto == null && busy == null && error == null) root.post { if (busy == null && orto == null) readOrto(ortoId) }
        val phone = if (canRead) phoneEvents() else emptyList()
        val hidden = hidden()
        val hiddenIds = if (canRead) calendars().filter { it.key in hidden }.map { it.id }.toSet() else emptySet()
        // an event and its copy in Orto are one event: shown once, and hidden together with its phone calendar
        val copies = phone.map { it.key }.toSet()
        val events = phone.filter { it.cal !in hiddenIds } + (if (CalendarIndex.ORTO in hidden) emptyList() else ortoEvents().filter { it.key !in copies })
        val byDay = events.groupBy { it.day }

        oldDays()
        val title = SimpleDateFormat("LLL yyyy", I18n.locale(this)).format(Calendar.getInstance().apply { set(year, month, 1) }.time)
        add(Lcd.keyRow(this, p, listOf("<", title.replaceFirstChar { it.uppercase() }, ">"), 17f) { k ->
            when (k) {
                "<" -> shift(-1)
                ">" -> shift(1)
                else -> goToday()
            }
            render()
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
            box.addView(Lcd.row(this, p, "$time  ${e.title.take(40)}", ">") { open(e) })
        }
        add(box)

        add(Lcd.row(this, p, t("+ New event"), "") {
            if (allowed(Manifest.permission.WRITE_CALENDAR) || ortoId != null) edit(Edit(null)) else askPermissions()
        })
        if (canRead) add(Lcd.row(this, p, t("Calendars shown"), ">") { chooseCalendars() })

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

    private fun ortoValue(title: String, start: Long, end: Long, allDay: Boolean, notes: String = "") = JSONObject().put("value", JSONObject()
        .put("title", title).put("start", start).put("end", maxOf(start, end)).put("allDay", allDay).put("notes", notes).put("trash", false))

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

        val items = JSONArray()
        plan.newInOrto.forEach { e ->
            // Orto keeps all-day events at local midnight, the phone at UTC midnight
            val start = if (e.allDay) OrtoMath.start(e.day, "") ?: return@forEach else e.start
            items.put(ortoValue(e.title.trim(), start, if (e.allDay) start else e.end, e.allDay))
        }
        plan.editOrto.forEach { (from, to) -> ortoEdit(from, to)?.let(items::put) }
        plan.trashOrto.forEach { e -> ortoTrash(e.id)?.let(items::put) }
        if (items.length() > 0) return writeOrto(id, items, done)
        syncPlan()?.let { OrtoKey.saveCalendarLinks(this, it.links) }
        toast(done); render()
    }

    private fun ortoRecord(soul: String): JSONObject? = orto.orEmpty().firstOrNull { it.optString("soul") == soul }

    /** Orto's record [to] with the title and time of [from], its other fields kept. */
    private fun ortoEdit(from: CalItem, to: CalItem, notes: String? = null): JSONObject? {
        val value = JSONObject((ortoRecord(to.id) ?: return null).toString())
        val start = if (from.allDay) OrtoMath.start(from.day, "") ?: return null else from.start
        val end = if (!from.allDay) from.end else if (to.allDay) start + (to.end - to.start) else start
        value.put("title", from.title.trim()).put("start", start).put("end", maxOf(start, end)).put("allDay", from.allDay).put("trash", false)
        if (notes != null) value.put("notes", notes)
        return JSONObject().put("soul", to.id).put("value", value)
    }

    private fun ortoTrash(soul: String): JSONObject? =
        ortoRecord(soul)?.let { JSONObject().put("soul", soul).put("value", JSONObject(it.toString()).put("trash", true)) }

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

    // ---- one event: add, change, delete ----

    private fun edit(e: Edit?) { editing = e; repeat = 0; fields.clear(); render() }

    private fun form(e: Edit) {
        val item = e.item
        val form = Lcd.box(this, p, t(if (item == null) "New event" else "Edit event"))
        if (item != null && item.fixed) {
            val time = if (item.allDay) t("all day") else OrtoMath.time(item.start) + " - " + OrtoMath.time(item.end)
            form.addView(Lcd.wrapped(this, listOf(item.title, "${item.day}, $time", e.source, e.notes).filter { it.isNotBlank() }.joinToString("\n"), p.fg))
            form.addView(Lcd.wrapped(this, t("This event has guests or its calendar is read-only, so Liliput does not change it."), p.dim))
            form.addView(Lcd.row(this, p, t("Open in the phone's calendar app"), ">") { openInCalendarApp(item) })
            form.addView(Lcd.keyRow(this, p, listOf(t("Cancel")), 15f) { edit(null) })
            return add(form)
        }
        val ortoId = OrtoKey.id(this)
        val cals = if (item != null) emptyList() else (if (allowed(Manifest.permission.WRITE_CALENDAR)) writableCalendars() else emptyList()) +
            (if (ortoId != null) listOf(-1L to "Orto") else emptyList())
        if (item == null && cals.isEmpty()) {
            form.addView(Lcd.wrapped(this, t("No calendar on this phone takes new events. Add an account (e.g. Google) in system settings."), p.dim))
            form.addView(Lcd.keyRow(this, p, listOf(t("Cancel")), 15f) { edit(null) })
            return add(form)
        }
        val timed = item?.takeIf { !it.allDay }
        val name = field("title", t("Title"), item?.title.orEmpty())
        val date = field("date", t("Date: yyyy-mm-dd"), item?.day ?: selected)
        val time = field("time", t("Time: hh:mm (empty: all day)"), timed?.let { OrtoMath.time(it.start) }.orEmpty())
        val end = field("end", t("End: hh:mm (empty: one hour)"), timed?.let { OrtoMath.time(it.end) }.orEmpty())
        val notes = field("notes", t("Notes"), e.notes, multiline = true).apply { minLines = 3 }
        listOf(name, date, time, end, notes).forEachIndexed { i, f ->
            form.addView(f, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { if (i > 0) topMargin = dp(6) })
        }
        if (item == null) {
            target = target.coerceIn(0, cals.lastIndex)
            form.addView(Lcd.row(this, p, t("Calendar"), cals[target].second.take(22) + if (cals.size > 1) " >" else "") {
                target = (target + 1) % cals.size; render()
            })
            // Orto has no repeat rule
            if (cals[target].first != -1L) form.addView(Lcd.row(this, p, t("Repeats"), repeatName() + " >") { repeat = (repeat + 1) % REPEATS.size; render() })
        } else {
            form.addView(Lcd.row(this, p, t("Calendar"), e.source.take(22)))
            if ('@' in item.id) form.addView(Lcd.wrapped(this, t("A repeating event: Save changes this date only."), p.dim))
            if (e.onPhone) form.addView(Lcd.row(this, p, t("Open in the phone's calendar app"), ">") { openInCalendarApp(item) })
        }
        form.addView(Lcd.keyRow(this, p, if (item == null) listOf(t("Save"), t("Cancel")) else listOf(t("Save"), t("Delete"), t("Cancel")), 15f) { k ->
            if (k == t("Cancel")) return@keyRow edit(null)
            if (k == t("Delete")) return@keyRow delete(e, item!!)
            val day = date.text.toString().trim()
            val allDay = time.text.isBlank()
            val start = OrtoMath.start(day, time.text.toString())
            val stop = if (start == null || allDay) start else CalendarMath.end(day, end.text.toString(), start, timed?.let { CalendarMath.nights(it.start, it.end) } ?: 0)
            when {
                name.text.isBlank() -> toast(t("Give the event a title"))
                start == null || stop == null -> toast(t("Date as 2026-12-31, time as 14:30"))
                else -> save(e, CalItem(item?.id.orEmpty(), day, start, stop, allDay, name.text.toString().trim()), notes.text.toString().trim(), cals.getOrNull(target))
            }
        })
        add(form)
    }

    /** [new] has local times; an all-day event goes by its day. */
    private fun save(e: Edit, new: CalItem, notes: String, cal: Pair<Long, String>?) {
        val old = e.item
        val ortoId = OrtoKey.id(this)
        val newNotes = notes.takeIf { it != e.notes.trim() }
        if (old == null) {
            if (cal!!.first == -1L) {
                writeOrto(ortoId ?: return, JSONArray().put(ortoValue(new.title, new.start, new.end, new.allDay, notes)), t("Saved in Orto"))
            } else {
                val start = if (new.allDay) OrtoMath.start(new.day, "", TimeZone.getTimeZone("UTC"))!! else new.start
                if (!insert(cal.first, new.title, start, new.allDay, if (new.allDay) null else new.end, notes, REPEATS[repeat])) return toast(t("Could not save the event"))
                toast(t("Saved in {0}", cal.second))
            }
        } else if (newNotes != null || new.title != old.title.trim() || new.allDay != old.allDay || new.day != old.day ||
            (!new.allDay && (OrtoMath.time(new.start) != OrtoMath.time(old.start) || new.end - new.start != old.end - old.start))) {
            if (e.onPhone && !editPhone(new, old, newNotes)) return toast(t("Could not save the event"))
            val change = e.soul?.let { soul -> ortoItems().firstOrNull { it.id == soul && !it.trash } }?.let { ortoEdit(new, it, newNotes) }
            if (change != null && ortoId != null) writeOrto(ortoId, JSONArray().put(change), t("Saved"))
            else toast(t(if (e.onPhone) "Saved" else "Could not save the event"))
        }
        selected = new.day
        selected.split("-").let { year = it[0].toInt(); month = it[1].toInt() - 1 }
        edit(null)
    }

    private fun delete(e: Edit, item: CalItem) {
        if ('@' !in item.id) return Lcd.confirm(this, t("Delete \"{0}\"?", item.title)) { delete(e, item, false) }
        android.app.AlertDialog.Builder(this).setTitle(t("Delete \"{0}\"?", item.title))
            .setItems(arrayOf(t("Only this date"), t("The whole series, past dates too"))) { _, i -> delete(e, item, i == 1) }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun delete(e: Edit, item: CalItem, series: Boolean) {
        val master = item.id.substringBefore('@')
        val ok = when {
            !e.onPhone -> true
            series -> runCatching { contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, master.toLong()), null, null) > 0 }.getOrDefault(false)
            else -> removePhone(item)
        }
        if (!ok) return toast(t("Could not delete the event"))
        val souls = if (series) OrtoKey.calendarLinks(this).filter { it.phone.startsWith("$master@") }.map { it.soul } else listOfNotNull(e.soul)
        val items = JSONArray(souls.mapNotNull { ortoTrash(it) })
        val ortoId = OrtoKey.id(this)
        if (ortoId != null && items.length() > 0) writeOrto(ortoId, items, t("Deleted")) else toast(t(if (e.onPhone) "Deleted" else "Could not delete the event"))
        edit(null)
    }

    private fun repeatName() = t(listOf("Never", "Every day", "Every week", "Every month", "Every year")[repeat])

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing != null) edit(null) else super.onBackPressed()
    }

    // ---- dates left from the retired Days app ----

    private fun oldDays() {
        val entries = load("days")
        if (entries.length() == 0) return
        val box = Lcd.box(this, p, t("From Days"))
        box.addView(Lcd.wrapped(this, t("The Days mini app is gone. Its dates can move to a calendar of this phone, yearly ones as repeating events."), p.dim))
        for (i in 0 until entries.length()) entries.getJSONObject(i).let {
            box.addView(Lcd.row(this, p, it.optString("name").take(30), it.optString("date") + if (it.optBoolean("yearly")) " " + t("yearly") else ""))
        }
        box.addView(Lcd.row(this, p, t("Move to the calendar"), ">") { chooseForOldDays() })
        box.addView(Lcd.row(this, p, t("Delete these dates"), ">") {
            Lcd.confirm(this, t("Delete these dates?")) { save("days", JSONArray()); render() }
        })
        add(box)
    }

    private fun chooseForOldDays() {
        if (!allowed(Manifest.permission.READ_CALENDAR) || !allowed(Manifest.permission.WRITE_CALENDAR)) return askPermissions()
        val cals = writableCalendars()
        if (cals.isEmpty()) return toast(t("No phone calendar takes new events"))
        android.app.AlertDialog.Builder(this).setTitle(t("Move to the calendar"))
            .setItems(cals.map { it.second }.toTypedArray()) { _, i -> moveOldDays(cals[i].first) }
            .setNegativeButton(t("Cancel"), null).show()
    }

    /** Dates that could not be written stay listed. */
    private fun moveOldDays(cal: Long) {
        val entries = load("days")
        val left = JSONArray()
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            val day = DaysMath.day(e.optString("date"))
            val start = day?.let { OrtoMath.start(it, "", TimeZone.getTimeZone("UTC")) }
            if (start == null || !insert(cal, e.optString("name"), start, true, freq = if (e.optBoolean("yearly")) DaysMath.yearly(day) else "")) left.put(e)
        }
        save("days", left)
        toast(if (left.length() == 0) t("Moved to the calendar") else t("{0} dates could not be moved", left.length()))
        render()
    }

    // ---- which calendars are shown (Sync still covers them all) ----

    private fun prefs() = getSharedPreferences("mini_apps", MODE_PRIVATE)

    private fun calendars() = CalendarIndex.calendars(this)
    private fun hidden() = CalendarIndex.hidden(this)

    private fun chooseCalendars() {
        val all = calendars().map { it.key to it.name } + (if (OrtoKey.id(this) != null) listOf(CalendarIndex.ORTO to t("Orto (events only there)")) else emptyList())
        val off = hidden().toMutableSet()
        android.app.AlertDialog.Builder(this).setTitle(t("Calendars shown"))
            .setMultiChoiceItems(all.map { it.second }.toTypedArray(), all.map { it.first !in off }.toBooleanArray()) { _, i, on ->
                if (on) off -= all[i].first else off += all[i].first
            }
            .setPositiveButton(t("Save")) { _, _ -> prefs().edit().putString("calendar_hidden", JSONArray(off.toList()).toString()).apply(); render() }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun field(key: String, hint: String, value: String = "", multiline: Boolean = false): EditText {
        val old = fields[key]?.text?.toString() // a redraw must not drop what is being typed
        return Lcd.input(this, p, hint, multiline).apply { setText(old ?: value) }.also { fields[key] = it }
    }

    /** Events of the shown month, with a week's margin either side. */
    private fun phoneEvents(): List<Ev> {
        val from = Calendar.getInstance().apply { set(year, month, 1, 0, 0, 0); add(Calendar.DAY_OF_MONTH, -7) }.timeInMillis
        val to = Calendar.getInstance().apply { set(year, month, 1, 0, 0, 0); add(Calendar.MONTH, 1); add(Calendar.DAY_OF_MONTH, 7) }.timeInMillis
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(from.toString()).appendPath(to.toString()).build()
        val cols = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.END, CalendarContract.Instances.CALENDAR_ID)
        return runCatching {
            contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN)?.use { c ->
                val out = mutableListOf<Ev>()
                while (c.moveToNext()) {
                    val allDay = c.getInt(2) == 1
                    // shortcut: an event shows on its first day only; spread multi-day events if that is missed.
                    out += Ev(CalendarMath.dayKey(c.getLong(0), allDay), c.getLong(0), c.getLong(5), allDay, c.getString(1) ?: t("(no title)"),
                        c.getString(4) ?: t("Phone"), c.getLong(3), c.getLong(6))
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
                it.optString("title").ifBlank { t("(no title)") }, "Orto", soul = it.optString("soul"))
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

    private fun editPhone(from: CalItem, to: CalItem, notes: String? = null): Boolean = runCatching {
        val start = if (from.allDay) OrtoMath.start(from.day, "", TimeZone.getTimeZone("UTC"))!! else from.start
        // Orto shows an all-day event on one day: one that lasts longer on the phone keeps its length
        val length = if (!from.allDay) (from.end - from.start).takeIf { it > 0 } ?: 3_600_000L else if (to.allDay) maxOf(DAY, to.end - to.start) else DAY
        val values = ContentValues().apply {
            put(CalendarContract.Events.TITLE, from.title.trim())
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.ALL_DAY, if (from.allDay) 1 else 0)
            if (notes != null) put(CalendarContract.Events.DESCRIPTION, notes)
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

    private fun insert(calendar: Long, title: String, start: Long, allDay: Boolean, end: Long? = null, notes: String = "", freq: String = ""): Boolean = runCatching {
        val values = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendar)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start)
            if (notes.isNotEmpty()) put(CalendarContract.Events.DESCRIPTION, notes)
            val stop = end?.takeIf { it > start } ?: (start + if (allDay) DAY else 3_600_000L)
            if (freq.isEmpty()) put(CalendarContract.Events.DTEND, stop) else { // Android wants a length, not an end, on repeating events
                put(CalendarContract.Events.RRULE, "FREQ=$freq")
                put(CalendarContract.Events.DURATION, if (allDay) "P1D" else "P${(stop - start) / 1000}S")
            }
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else TimeZone.getDefault().id)
        }
        contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) != null
    }.getOrDefault(false)

    private fun open(e: Ev) {
        if (e.soul != null) {
            val item = ortoItems().firstOrNull { it.id == e.soul } ?: return toast(t("Wait for Orto to be read"))
            return edit(Edit(item, e.soul, ortoRecord(e.soul)?.optString("notes").orEmpty(), "Orto"))
        }
        if (!allowed(Manifest.permission.WRITE_CALENDAR)) return askPermissions()
        edit(runCatching { phoneEdit(e) }.getOrNull() ?: return toast(t("Could not open the event")))
    }

    private fun phoneEdit(e: Ev): Edit? {
        val guests = contentResolver.query(CalendarContract.Attendees.CONTENT_URI, arrayOf(CalendarContract.Attendees._ID),
            "${CalendarContract.Attendees.EVENT_ID} = ${e.row}", null, null)!!.use { it.count }
        val writable = writableCalendars().any { it.first == e.cal }
        return contentResolver.query(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.row), arrayOf(CalendarContract.Events.RRULE,
            CalendarContract.Events.RDATE, CalendarContract.Events.ORIGINAL_ID, CalendarContract.Events.ORIGINAL_INSTANCE_TIME,
            CalendarContract.Events.DESCRIPTION), null, null, null)!!.use { c ->
            if (!c.moveToFirst()) return null
            val id = when { // the same ids as in syncablePhoneEvents, which the links to Orto use
                !c.getString(0).isNullOrEmpty() || !c.getString(1).isNullOrEmpty() -> "${e.row}@${e.start}"
                !c.isNull(2) && !c.isNull(3) -> "${c.getLong(2)}@${c.getLong(3)}"
                else -> "${e.row}"
            }
            val item = CalItem(id, e.day, e.start, e.end, e.allDay, e.title, e.cal, e.row, fixed = !writable || guests > 1)
            Edit(item, OrtoKey.calendarLinks(this).firstOrNull { it.phone == id }?.soul, c.getString(4).orEmpty(), e.source)
        }
    }

    private fun openInCalendarApp(e: CalItem) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.row))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.start).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.end))
            edit(null) // it may change there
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
        val REPEATS = listOf("", "DAILY", "WEEKLY", "MONTHLY", "YEARLY")
    }
}

/** The phone's calendars, those the user hid, and every event the drawer's search looks in. */
object CalendarIndex {
    const val ORTO = "orto" // its key among the hidden calendars

    class Cal(val id: Long, val name: String, account: String) {
        val key = "$account/$name" // ids differ on another phone
    }

    fun calendars(c: Context): List<Cal> = runCatching {
        c.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME), null, null, CalendarContract.Calendars.ACCOUNT_NAME)?.use { q ->
            val out = mutableListOf<Cal>()
            while (q.moveToNext()) out += Cal(q.getLong(0), q.getString(1) ?: c.t("Calendar"), q.getString(2).orEmpty())
            out
        }
    }.getOrNull().orEmpty()

    fun hidden(c: Context): Set<String> =
        runCatching { JSONArray(c.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString("calendar_hidden", "[]")) }.getOrDefault(JSONArray())
            .let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }

    /** The shown calendars from 30 days ago to a year ahead, and Orto's calendar as last read. Not on the main thread. */
    fun events(c: Context): List<SearchMath.Event> {
        val hidden = hidden(c)
        val out = mutableListOf<SearchMath.Event>()
        if (c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) runCatching {
            val now = System.currentTimeMillis()
            val hiddenIds = calendars(c).filter { it.key in hidden }.map { it.id }.toSet()
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("${now - 30 * UpdateMath.DAY}").appendPath("${now + 365 * UpdateMath.DAY}").build()
            c.contentResolver.query(uri, arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.CALENDAR_ID), null, null, null)?.use { q ->
                while (q.moveToNext()) {
                    val title = q.getString(1) ?: continue
                    if (q.getLong(3) in hiddenIds) continue
                    val allDay = q.getInt(2) == 1
                    out += SearchMath.Event(CalendarMath.dayKey(q.getLong(0), allDay), q.getLong(0), allDay, title)
                }
            }
        }
        if (OrtoKey.id(c) != null && ORTO !in hidden) {
            val list = OrtoKey.events(c)
            for (i in 0 until list.length()) {
                val e = list.optJSONObject(i) ?: continue
                val title = e.optString("title")
                if (e.optBoolean("trash") || !e.has("start") || title.isBlank()) continue
                out += SearchMath.Event(CalendarMath.dayKey(e.optLong("start"), false), e.optLong("start"), e.optBoolean("allDay"), title)
            }
        }
        return out
    }
}
