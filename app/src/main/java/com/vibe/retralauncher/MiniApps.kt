package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Built-in mini apps, listed alongside installed apps. */
object MiniApps {
    val all: List<Pair<String, Class<out Activity>>> = listOf(
        "Phone" to PhoneActivity::class.java,
        "Contacts" to ContactsActivity::class.java,
        "Clock" to ClockActivity::class.java,
        "Notifications" to NotificationsActivity::class.java,
        "Chats" to ChatsActivity::class.java,
        "Torch" to TorchActivity::class.java,
        "Notes" to NotesActivity::class.java,
        "Checklist" to ChecklistActivity::class.java,
        "Habits" to HabitsActivity::class.java,
        "Calculator" to CalculatorActivity::class.java,
        "Converter" to ConverterActivity::class.java,
        "Timer" to TimerActivity::class.java,
        "Calendar" to CalendarActivity::class.java,
        "Days" to DaysActivity::class.java,
        "Currency" to CurrencyActivity::class.java,
        "Music" to MusicActivity::class.java,
        "Radio" to RadioActivity::class.java,
        "Freenet" to FreenetActivity::class.java,
        "Radica" to RadicaActivity::class.java,
        "Messages" to MessagesActivity::class.java,
        "Orto" to OrtoActivity::class.java,
        "Viso" to VisoActivity::class.java,
        "Web" to WebActivity::class.java,
        "Gallery" to GalleryActivity::class.java,
        "Insights" to InsightsActivity::class.java
    ).filter { BuildConfig.NOTIFICATIONS || (it.second != NotificationsActivity::class.java && it.second != ChatsActivity::class.java) }

    fun packages(): List<String> = all.map { "liliput." + it.first.lowercase() }

    fun infos(context: Context): List<AppInfo> = all.map { (label, cls) ->
        AppInfo(label, Intent(context, cls), "liliput." + label.lowercase())
    }
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

/** Notes: a list by first line; tap to edit, saved when you leave. */
class NotesActivity : LcdScreen() {
    override val screenTitle = "Notes"
    private var editing: Int? = null // index, or -1 for a new note
    private var editor: EditText? = null

    override fun build() {
        val notes = load("notes")
        val index = editing
        if (index == null) {
            add(Lcd.row(this, p, "+ New note", "") { editing = -1; render() })
            val box = Lcd.box(this, p, "${notes.length()} notes")
            for (i in notes.length() - 1 downTo 0) {
                val first = notes.getString(i).lineSequence().first().ifBlank { "(empty)" }.take(32)
                box.addView(Lcd.row(this, p, first, ">") { editing = i; render() })
            }
            add(box)
            editor = null
        } else {
            val field = Lcd.input(this, p, "Write a note…", multiline = true)
            if (index >= 0) field.setText(notes.getString(index))
            add(field.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = Lcd.dp(this@NotesActivity, 8) }
            })
            editor = field
            add(Lcd.keyRow(this, p, if (index >= 0) listOf("Done", "Delete") else listOf("Done")) { key ->
                if (key == "Delete") {
                    Lcd.confirm(this, "Delete this note?") {
                        notes.remove(index); save("notes", notes)
                        editor = null; editing = null; render()
                    }
                } else {
                    saveEditor(); editing = null; render()
                }
            })
        }
    }

    private fun saveEditor() {
        val field = editor ?: return
        val index = editing ?: return
        val notes = load("notes")
        val text = field.text.toString()
        when {
            text.isBlank() && index >= 0 -> notes.remove(index)
            text.isBlank() -> return
            index >= 0 -> notes.put(index, text)
            else -> { notes.put(text); editing = notes.length() - 1 }
        }
        save("notes", notes)
    }

    override fun onPause() {
        super.onPause()
        saveEditor()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing != null) { saveEditor(); editing = null; render() } else super.onBackPressed()
    }
}

/** Checklist: add things, tick them off. Long-press removes one. */
class ChecklistActivity : LcdScreen() {
    override val screenTitle = "Checklist"

    override fun build() {
        val items = load("checklist")
        val field = Lcd.input(this, p, "Add a thing")
        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Lcd.dp(this@ChecklistActivity, 8), 0, 0)
            addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Lcd.key(this@ChecklistActivity, p, "Add") {
                val text = field.text.toString().trim()
                if (text.isNotEmpty()) {
                    items.put(JSONObject().put("t", text).put("d", false))
                    save("checklist", items)
                    render()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = Lcd.dp(this@ChecklistActivity, 6) })
        }
        add(addRow)

        val box = Lcd.box(this, p, "To do")
        items.objects().forEachIndexed { i, item ->
            val done = item.getBoolean("d")
            box.addView(Lcd.row(this, p, (if (done) "[x] " else "[ ] ") + item.getString("t"), "") {
                item.put("d", !done); save("checklist", items); render()
            }.apply {
                setOnLongClickListener { items.remove(i); save("checklist", items); render(); true }
            })
        }
        add(box)
        val doneCount = items.objects().count { it.getBoolean("d") }
        if (doneCount > 0) {
            add(Lcd.row(this, p, "Clear done", "$doneCount >") {
                val left = JSONArray()
                items.objects().filter { !it.getBoolean("d") }.forEach { left.put(it) }
                save("checklist", left); render()
            })
        }
        add(Lcd.text(this, "Tap to tick, long-press to remove", 13f, p.dim))
    }
}

/** Habits: tick today for each habit, see the last 7 days. No streaks. */
class HabitsActivity : LcdScreen() {
    override val screenTitle = "Habits"

    override fun build() {
        val habits = load("habits")
        val days = (6 downTo 0).map { dayKey(it) }
        val box = Lcd.box(this, p, "Today      last 7 days")
        habits.objects().forEachIndexed { i, habit ->
            val done = habit.optJSONArray("days") ?: JSONArray().also { habit.put("days", it) }
            val set = (0 until done.length()).map { done.getString(it) }.toMutableSet()
            val today = days.last()
            val strip = days.joinToString("") { if (it in set) "#" else "." }
            box.addView(Lcd.row(this, p, (if (today in set) "[x] " else "[ ] ") + habit.getString("name"), strip) {
                if (!set.remove(today)) set.add(today)
                habit.put("days", JSONArray(set.sorted().takeLast(400)))
                save("habits", habits); render()
            }.apply {
                setOnLongClickListener {
                    Lcd.confirm(this@HabitsActivity, "Delete \"${habit.getString("name")}\"?") {
                        habits.remove(i); save("habits", habits); render()
                    }
                    true
                }
            })
        }
        add(box)
        if (habits.length() < 14) {
            val field = Lcd.input(this, p, "New habit (max 14)")
            add(field.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = Lcd.dp(this@HabitsActivity, 10) }
            })
            add(Lcd.keyRow(this, p, listOf("Add habit")) {
                val name = field.text.toString().trim()
                if (name.isNotEmpty()) {
                    habits.put(JSONObject().put("name", name).put("days", JSONArray()))
                    save("habits", habits); render()
                }
            })
        }
        add(Lcd.text(this, "Tap to tick today, long-press to delete", 13f, p.dim))
    }

    private fun dayKey(daysAgo: Int): String {
        val c = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -daysAgo) }
        return String.format(java.util.Locale.US, "%04d-%02d-%02d",
            c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH))
    }
}

/** Calculator: big keys, the last sum above the answer. */
class CalculatorActivity : LcdScreen() {
    override val screenTitle = "Calculator"
    override val scrolls = false
    private val calc = Calc()

    override fun build() {
        val history = Lcd.text(this, calc.history, 18f, p.dim)
        val display = Lcd.text(this, calc.display, 48f, p.fg)
        add(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            background = Lcd.border(this@CalculatorActivity, p)
            val pad = Lcd.dp(this@CalculatorActivity, 10)
            setPadding(pad, pad, pad, pad)
            addView(history)
            addView(display)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                .apply { topMargin = Lcd.dp(this@CalculatorActivity, 8); bottomMargin = Lcd.dp(this@CalculatorActivity, 4) }
        })
        listOf(
            listOf("C", "<", "%", "÷"),
            listOf("7", "8", "9", "×"),
            listOf("4", "5", "6", "-"),
            listOf("1", "2", "3", "+"),
            listOf("+/-", "0", ".", "=")
        ).forEach { keys ->
            add(Lcd.keyRow(this, p, keys, 28f) { key ->
                calc.press(key)
                history.setText(calc.history)
                display.setText(calc.display)
            })
        }
    }
}

/** Converter: pick a kind, tap the units to cycle them. */
class ConverterActivity : LcdScreen() {
    override val screenTitle = "Converter"
    private var category = 0
    private var from = 0
    private var to = 1
    private var input = "1"

    override fun build() {
        val (name, units) = Units.categories[category]
        val box = Lcd.box(this, p, "Convert")
        box.addView(Lcd.row(this, p, "Kind", "$name >") {
            category = (category + 1) % Units.categories.size; from = 0; to = 1; render()
        })
        box.addView(Lcd.row(this, p, "From", units[from].first + " >") { from = (from + 1) % units.size; render() })
        box.addView(Lcd.row(this, p, "To", units[to].first + " >") { to = (to + 1) % units.size; render() })
        add(box)

        val result = Lcd.text(this, "", 36f, p.fg)
        fun update(text: String) {
            input = text
            val v = text.replace(',', '.').toDoubleOrNull()
            result.setText(if (v == null) "--" else Calc.fmt(Units.convert(category, v, from, to)) + " " + units[to].first)
        }
        val field = Lcd.input(this, p, "Value").apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(input)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) = update(s.toString())
            })
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Lcd.dp(this@ConverterActivity, 10) }
        }
        add(field)
        add(Lcd.text(this, "=", 20f, p.dim).apply { setPadding(0, Lcd.dp(this@ConverterActivity, 8), 0, 0) })
        add(result)
        add(Lcd.row(this, p, "Swap units", "<>") { val t = from; from = to; to = t; render() })
        update(input)
    }
}

/** Timer: a countdown and a stopwatch on one screen. */
class TimerActivity : LcdScreen() {
    override val screenTitle = "Timer"
    private val handler = Handler(Looper.getMainLooper())
    private var countdownView: LcdTextView? = null
    private var stopwatchView: LcdTextView? = null

    // shortcut: countdown state lives in memory (lost if Android kills the app); the alarm itself is a system alarm and still rings.
    companion object {
        private var setMs = 5 * 60_000L
        private var endAt = 0L      // elapsedRealtime when the countdown ends; 0 = not running
        private var leftMs = 5 * 60_000L
        private var swStart = 0L    // elapsedRealtime when the stopwatch was started; 0 = stopped
        private var swAcc = 0L
    }

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 200)
        }
    }

    override fun build() {
        val cd = Lcd.box(this, p, "Countdown")
        countdownView = Lcd.text(this, "", 48f, p.fg).apply { centered = true }
        cd.addView(countdownView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        cd.addView(Lcd.keyRow(this, p, listOf("-1m", "+1m", "+5m")) { key ->
            if (endAt == 0L) {
                val delta = when (key) { "-1m" -> -60_000L; "+1m" -> 60_000L; else -> 300_000L }
                setMs = (setMs + delta).coerceIn(60_000L, 99 * 60_000L)
                leftMs = setMs
                tick()
            }
        })
        cd.addView(Lcd.keyRow(this, p, listOf(if (endAt != 0L) "Pause" else "Start", "Reset")) { key ->
            val now = SystemClock.elapsedRealtime()
            when {
                key == "Reset" -> { endAt = 0L; leftMs = setMs; TimerAlarm.cancel(this) }
                endAt != 0L -> { leftMs = (endAt - now).coerceAtLeast(0); endAt = 0L; TimerAlarm.cancel(this) }
                leftMs > 0 -> {
                    endAt = now + leftMs
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
                    }
                    TimerAlarm.schedule(this, System.currentTimeMillis() + leftMs)
                }
            }
            render()
        })
        add(cd)

        val sw = Lcd.box(this, p, "Stopwatch")
        stopwatchView = Lcd.text(this, "", 48f, p.fg).apply { centered = true }
        sw.addView(stopwatchView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sw.addView(Lcd.keyRow(this, p, listOf(if (swStart != 0L) "Stop" else "Start", "Reset")) { key ->
            val now = SystemClock.elapsedRealtime()
            when {
                key == "Reset" -> { swStart = 0L; swAcc = 0L }
                swStart != 0L -> { swAcc += now - swStart; swStart = 0L }
                else -> swStart = now
            }
            render()
        })
        add(sw)
        tick()
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (endAt != 0L && now >= endAt) {
            endAt = 0L
            leftMs = 0L
            Toast.makeText(this, "Time's up", Toast.LENGTH_LONG).show()
            render()
            return
        }
        val left = if (endAt != 0L) endAt - now else leftMs
        countdownView?.setText(clock((left + 999) / 1000 * 1000, false))
        stopwatchView?.setText(clock(swAcc + if (swStart != 0L) now - swStart else 0L, true))
    }

    private fun clock(ms: Long, tenths: Boolean): String {
        val s = ms / 1000
        val base = String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60)
        return if (tenths) base + "." + (ms % 1000) / 100 else base
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }
}

/** Days: how many days to a date, or since one. Yearly dates roll over. */
class DaysActivity : LcdScreen() {
    override val screenTitle = "Days"

    override fun build() {
        val entries = load("days")
        val today = DaysMath.today()
        val box = Lcd.box(this, p, "Days")
        entries.objects().forEachIndexed { i, e ->
            val date = DaysMath.parse(e.getString("date")) ?: return@forEachIndexed
            val n = DaysMath.daysFrom(today, date, e.optBoolean("yearly"))
            val text = when {
                n > 0 -> "$n days to ${e.getString("name")}"
                n < 0 -> "${-n} days since ${e.getString("name")}"
                else -> "Today: ${e.getString("name")}"
            }
            box.addView(Lcd.row(this, p, text, if (e.optBoolean("yearly")) "yearly" else "").apply {
                setOnLongClickListener {
                    Lcd.confirm(this@DaysActivity, "Delete \"${e.getString("name")}\"?") {
                        entries.remove(i); save("days", entries); render()
                    }
                    true
                }
            })
        }
        add(box)

        val form = Lcd.box(this, p, "Add")
        val name = Lcd.input(this, p, "Lisbon, Mom's birthday, I quit…")
        val date = Lcd.input(this, p, "yyyy-mm-dd").apply {
            inputType = android.text.InputType.TYPE_CLASS_DATETIME or android.text.InputType.TYPE_DATETIME_VARIATION_DATE
        }
        var yearly = false
        form.addView(name)
        form.addView(date, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Lcd.dp(this@DaysActivity, 6) })
        lateinit var yearlyRow: LinearLayout
        yearlyRow = Lcd.row(this, p, "[ ] Every year", "") {
            yearly = !yearly
            (yearlyRow.getChildAt(0) as LcdTextView).setText((if (yearly) "[x]" else "[ ]") + " Every year")
        }
        form.addView(yearlyRow)
        form.addView(Lcd.keyRow(this, p, listOf("Add")) {
            val n = name.text.toString().trim()
            val d = date.text.toString().trim()
            when {
                n.isEmpty() -> Toast.makeText(this, "Give it a name", Toast.LENGTH_SHORT).show()
                DaysMath.parse(d) == null -> Toast.makeText(this, "Date as yyyy-mm-dd", Toast.LENGTH_SHORT).show()
                else -> {
                    entries.put(JSONObject().put("name", n).put("date", d).put("yearly", yearly))
                    save("days", entries); render()
                }
            }
        })
        add(form)
        add(Lcd.text(this, "Long-press an entry to delete it", 13f, p.dim))
    }
}
