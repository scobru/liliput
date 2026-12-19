package com.vibe.retralauncher

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.widget.LinearLayout
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Calls and texts go through the system: Liliput only picks the number. */
object Calls {
    /** Calls right away with CALL_PHONE; without it opens the system dialer on the number and asks for next time. */
    fun call(activity: Activity, number: String) {
        if (number.isBlank()) return
        val uri = Uri.fromParts("tel", number, null)
        if (activity.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            open(activity, Intent(Intent.ACTION_CALL, uri))
        } else {
            open(activity, Intent(Intent.ACTION_DIAL, uri))
            activity.requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 7)
        }
    }

    fun text(activity: Activity, number: String) = open(activity, Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)))

    fun open(activity: Activity, intent: Intent) {
        runCatching { activity.startActivity(intent) }
            .onFailure { Toast.makeText(activity, activity.t("No app for this"), Toast.LENGTH_SHORT).show() }
    }

    fun allowed(context: Context, permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun time(context: Context, date: Date): String =
        if (DateFormat.is24HourFormat(context)) SimpleDateFormat("HH:mm", I18n.locale(context)).format(date)
        else SimpleDateFormat("h:mma", Locale.US).format(date).lowercase().dropLast(1)
}

/** Contacts: search, starred first, call or text any number. */
class ContactsActivity : LcdScreen() {
    override val screenTitle = "Contacts"

    private class Person(val id: Long, val name: String, val starred: Boolean, val numbers: MutableList<String>)

    private var people: List<Person> = emptyList()
    private var open: Person? = null
    private var query = ""

    override fun headerRight() = if (people.isEmpty() || open != null) "" else "${people.size}"

    override fun onResume() {
        if (Calls.allowed(this, Manifest.permission.READ_CONTACTS)) people = load()
        super.onResume()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (Calls.allowed(this, Manifest.permission.READ_CONTACTS)) people = load()
        render()
    }

    override fun onBackPressed() {
        if (open != null) { open = null; render() } else super.onBackPressed()
    }

    override fun build() {
        if (!Calls.allowed(this, Manifest.permission.READ_CONTACTS)) {
            add(Lcd.text(this, t("Contacts needs access to your address book. Nothing leaves the phone."), 15f, p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Allow contacts"))) { requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 1) })
            return
        }
        open?.let { detail(it); return }

        val field = Lcd.input(this, p, t("Search")).apply { setText(query) }
        add(field)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            list.removeAllViews()
            val q = query.trim()
            val hits = people.filter { q.isEmpty() || it.name.contains(q, true) || it.numbers.any { n -> n.contains(q) } }
            // shortcut: rows for the first 150 matches only; typing narrows the rest.
            hits.take(150).forEach { person ->
                list.addView(Lcd.row(this, p, (if (person.starred) "* " else "") + person.name.take(28), ">") {
                    open = person; render()
                })
            }
            if (hits.isEmpty()) list.addView(Lcd.text(this, if (people.isEmpty()) t("No contacts yet") else t("No match"), 15f, p.dim))
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s.toString(); fill() }
        })
        add(Lcd.keyRow(this, p, listOf(t("+ New contact")), 16f) {
            Calls.open(this, Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI))
        })
        fill()
        add(list)
    }

    private fun detail(person: Person) {
        add(Lcd.text(this, (if (person.starred) "* " else "") + person.name, 26f, p.fg))
        val box = Lcd.box(this, p, t("Numbers"))
        person.numbers.forEach { n -> box.addView(Lcd.row(this, p, n, t("call >")) { Calls.call(this, n) }) }
        add(box)
        val first = person.numbers.firstOrNull().orEmpty()
        add(Lcd.keyRow(this, p, listOf(t("Call"), t("Text"))) { key ->
            if (key == t("Call")) Calls.call(this, first) else Calls.text(this, first)
        })
        add(Lcd.keyRow(this, p, listOf(t("Edit"), t("Back")), 16f) { key ->
            if (key == t("Edit")) Calls.open(this, Intent(Intent.ACTION_EDIT,
                ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, person.id)))
            else { open = null; render() }
        })
    }

    /** One row per phone number, grouped into people; starred first, then by name. */
    private fun load(): List<Person> {
        val byId = LinkedHashMap<Long, Person>()
        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.STARRED,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ), null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val number = c.getString(3) ?: continue
                val person = byId.getOrPut(c.getLong(0)) {
                    Person(c.getLong(0), c.getString(1) ?: number, c.getInt(2) == 1, mutableListOf())
                }
                val digits = number.filter { it.isDigit() || it == '+' }
                if (person.numbers.none { it.filter { ch -> ch.isDigit() || ch == '+' } == digits }) person.numbers.add(number)
            }
        }
        return byId.values.sortedWith(compareBy({ !it.starred }, { it.name.lowercase() }))
    }
}

/** Phone: keypad and recent calls. */
class PhoneActivity : LcdScreen() {
    override val screenTitle = "Phone"
    private var number = ""
    private var display: LcdTextView? = null

    override fun build() {
        display = Lcd.text(this, number.ifEmpty { " " }, 34f, p.fg).apply { centered = true }
        add(display!!)
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("*", "0", "#")).forEach { row ->
            add(Lcd.keyRow(this, p, row, 26f) { press(it) })
        }
        add(Lcd.keyRow(this, p, listOf("+", t("Call"), t("Del")), 22f) { key ->
            when (key) {
                t("Call") -> Calls.call(this, number)
                t("Del") -> press(null)
                else -> press("+")
            }
        })

        val recent = Lcd.box(this, p, t("Recent"))
        if (!Calls.allowed(this, Manifest.permission.READ_CALL_LOG)) {
            recent.addView(Lcd.row(this, p, t("Show recent calls"), t("allow >")) {
                requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 1)
            })
        } else {
            val calls = recents()
            calls.forEach { (mark, who, numberAndTime) ->
                recent.addView(Lcd.row(this, p, "$mark ${who.take(22)}", numberAndTime.second) {
                    Calls.call(this, numberAndTime.first)
                }.apply {
                    setOnLongClickListener { number = numberAndTime.first; update(); true }
                    contentDescription = "${markName(mark)} $who, ${numberAndTime.second}"
                })
            }
            if (calls.isEmpty()) recent.addView(Lcd.text(this, t("No calls yet"), 15f, p.dim))
            recent.addView(Lcd.text(this, t("Tap to call back, long-press to edit the number"), 13f, p.dim))
        }
        add(recent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    /** Appends [key], or deletes the last character when null. */
    private fun press(key: String?) {
        number = if (key == null) number.dropLast(1) else (number + key).take(24)
        update()
    }

    private fun update() { display?.setText(number.ifEmpty { " " }) }

    private fun markName(mark: String) = when (mark) { "<" -> t("Incoming"); ">" -> t("Outgoing"); else -> t("Missed") }

    /** Last 30 calls: mark (< in, > out, ! missed), name or number, then number and when. */
    private fun recents(): List<Triple<String, String, Pair<String, String>>> {
        val out = ArrayList<Triple<String, String, Pair<String, String>>>()
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        runCatching {
            contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                null, null, CallLog.Calls.DATE + " DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < 30) {
                    val num = c.getString(0) ?: continue
                    val mark = when (c.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE -> "<"
                        CallLog.Calls.OUTGOING_TYPE -> ">"
                        else -> "!"
                    }
                    val date = Date(c.getLong(3))
                    val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(date)
                    val whenText = if (day == today) Calls.time(this, date) else SimpleDateFormat("MMM d", I18n.locale(this)).format(date)
                    out.add(Triple(mark, c.getString(1)?.takeIf { it.isNotBlank() } ?: num, num to whenText))
                }
            }
        }
        return out
    }
}

/** Clock: big time, Liliput alarms (or one set in the system clock app), world clocks. */
class ClockActivity : LcdScreen() {
    override val screenTitle = "Clock"
    private val handler = Handler(Looper.getMainLooper())
    private var timeView: LcdTextView? = null
    private var dateView: LcdTextView? = null
    private val worldViews = ArrayList<Pair<String, LcdTextView>>()
    private var digits = ""
    private var newDays = 0
    private var alarmView: LcdTextView? = null

    private val ticker = object : Runnable {
        override fun run() { tick(); handler.postDelayed(this, 1000) }
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { handler.removeCallbacks(ticker); super.onPause() }

    override fun build() {
        timeView = Lcd.text(this, "", 64f, p.fg).apply { centered = true }
        add(timeView!!)
        dateView = Lcd.text(this, "", 18f, p.dim).apply { centered = true }
        add(dateView!!)

        val next = (getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock
        val alarms = Lcd.box(this, p, t("Alarms"))
        alarms.addView(Lcd.row(this, p, t("Next"), next?.let {
            SimpleDateFormat("EEE", I18n.locale(this)).format(Date(it.triggerTime)) + " " + Calls.time(this, Date(it.triggerTime))
        } ?: t("none")) { Calls.open(this, Intent(AlarmClock.ACTION_SHOW_ALARMS)) })
        Alarms.all(this).forEach { a ->
            val daysLabel = alarmDaysLabel(a.days)
            val stateLabel = if (a.on) t("ON") else t("off")
            alarms.addView(Lcd.row(this, p, "%02d:%02d  %s".format(a.h, a.m, daysLabel), stateLabel) {
                Alarms.update(this, a.copy(on = !a.on)); render()
            }.apply {
                setOnLongClickListener { Lcd.confirm(this@ClockActivity, t("Delete this alarm?")) { Alarms.delete(this@ClockActivity, a.id); render() }; true }
                contentDescription = t("Alarm {0}, {1}, {2}. Tap to switch, long-press to delete",
                    "%d:%02d".format(a.h, a.m), daysLabel, if (a.on) t("on") else t("off"))
            })
        }
        if (Build.VERSION.SDK_INT >= 34 && !(getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent()) {
            alarms.addView(Lcd.row(this, p, t("Show alarms on lock screen"), t("allow >")) {
                Calls.open(this, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            })
        }
        alarmView = Lcd.text(this, "", 34f, p.fg).apply { centered = true }
        alarms.addView(alarmView)
        listOf(listOf("1", "2", "3", "4", "5"), listOf("6", "7", "8", "9", "0")).forEach { row ->
            alarms.addView(Lcd.keyRow(this, p, row, 22f) { if (digits.length < 4) { digits += it; showDigits() } })
        }
        // Repeat days for the next alarm: upper case = selected.
        alarms.addView(Lcd.keyRow(this, p, (0..6).map { i ->
            t(AlarmMath.dayName(i)).let { if (newDays and (1 shl i) != 0) it.uppercase() else it.lowercase() }
        }, 14f) { key ->
            val i = (0..6).first { t(AlarmMath.dayName(it)).equals(key, true) }
            newDays = newDays xor (1 shl i); render()
        })
        alarms.addView(Lcd.keyRow(this, p, listOf(t("Del"), t("Add alarm"), t("In Clock app")), 15f) { key ->
            if (key == t("Del")) { digits = digits.dropLast(1); showDigits(); return@keyRow }
            val hm = ClockMath.parseAlarm(digits)
            if (hm == null) { Toast.makeText(this, t("Type a time like 0730"), Toast.LENGTH_SHORT).show(); return@keyRow }
            if (key == t("Add alarm")) {
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
                val ok = Alarms.add(this, hm.first, hm.second, newDays)
                Toast.makeText(this, if (ok) t("Alarm set for {0}", "%d:%02d".format(hm.first, hm.second))
                    else t("Android blocked exact alarms for Liliput"), Toast.LENGTH_SHORT).show()
                digits = ""; newDays = 0
                render()
            } else {
                Calls.open(this, Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, hm.first)
                    .putExtra(AlarmClock.EXTRA_MINUTES, hm.second)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                digits = ""
                handler.postDelayed({ render() }, 800) // the clock app updates the next alarm a moment later
            }
        })
        add(alarms)
        showDigits()

        val world = Lcd.box(this, p, t("World"))
        worldViews.clear()
        val zones = load("world_clocks")
        for (i in 0 until zones.length()) {
            val id = zones.getString(i)
            val row = Lcd.row(this, p, id.substringAfterLast('/').replace('_', ' '), "").apply {
                setOnLongClickListener { zones.remove(i); save("world_clocks", zones); render(); true }
            }
            worldViews.add(id to (row.getChildAt(1) as LcdTextView))
            world.addView(row)
        }
        val field = Lcd.input(this, p, t("City, e.g. Tokyo"))
        world.addView(field)
        world.addView(Lcd.keyRow(this, p, listOf(t("Add city")), 16f) {
            val id = ClockMath.findZone(field.text.toString(), TimeZone.getAvailableIDs())
            when {
                id == null -> Toast.makeText(this, t("City not found"), Toast.LENGTH_SHORT).show()
                zones.length() >= 6 -> Toast.makeText(this, t("Six cities max"), Toast.LENGTH_SHORT).show()
                else -> { zones.put(id); save("world_clocks", zones); render() }
            }
        })
        if (zones.length() > 0) world.addView(Lcd.text(this, t("Long-press a city to remove it"), 13f, p.dim))
        add(world)

        add(Lcd.row(this, p, t("Stopwatch and timer"), ">") { startActivity(Intent(this, TimerActivity::class.java)) })
        tick()
    }

    private fun alarmDaysLabel(days: Int): String = when (days) {
        0 -> t("once")
        0x7F -> t("every day")
        0x1F -> t("weekdays")
        0x60 -> t("weekends")
        else -> (0..6).filter { days and (1 shl it) != 0 }.joinToString(" ") { t(AlarmMath.dayName(it)) }
    }

    private fun showDigits() {
        val d = digits.padStart(4, '-')
        alarmView?.setText(d.take(2) + ":" + d.takeLast(2))
    }

    private fun tick() {
        val now = Date()
        timeView?.setText(Calls.time(this, now))
        dateView?.setText(SimpleDateFormat("EEEE d MMMM", I18n.locale(this)).format(now))
        worldViews.forEach { (id, view) ->
            val f = SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "EEE HH:mm" else "EEE h:mm a", I18n.locale(this))
            f.timeZone = TimeZone.getTimeZone(id)
            view.setText(f.format(now))
        }
    }
}
