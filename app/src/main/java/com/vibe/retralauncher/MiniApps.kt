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
        "Calls" to CallsActivity::class.java,
        "Orto" to OrtoActivity::class.java,
        "Viso" to VisoActivity::class.java,
        "Web" to WebActivity::class.java,
        "Gallery" to GalleryActivity::class.java,
        "Insights" to InsightsActivity::class.java,
        "Liliput Run" to LiliputRunActivity::class.java,
        "Paint" to PaintActivity::class.java,
        "Melody" to MelodyActivity::class.java
    ).filter { BuildConfig.NOTIFICATIONS || (it.second != NotificationsActivity::class.java && it.second != ChatsActivity::class.java) }

    fun packages(): List<String> = all.map { "liliput." + it.first.lowercase() }

    fun infos(context: Context): List<AppInfo> = all.map { (label, cls) ->
        AppInfo(context.t(label), Intent(context, cls), "liliput." + label.lowercase())
    }
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

/** Notes: a list by first line; tap to edit, saved when you leave. */
class NotesActivity : LcdScreen() {
    override val screenTitle = "Notes"
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var editing: Int? = null // index, or -1 for a new note
    private var editor: EditText? = null
    private var busy: String? = null
    private var error: String? = null

    override fun build() {
        val notes = load("notes")
        val index = editing
        if (index == null) {
            add(Lcd.row(this, p, t("+ New note"), "") { editing = -1; render() })
            val box = Lcd.box(this, p, t("{0} notes", notes.length()))
            for (i in notes.length() - 1 downTo 0) {
                val first = notes.getString(i).lineSequence().first().ifBlank { t("(empty)") }.take(32)
                box.addView(Lcd.row(this, p, first, ">") { editing = i; render() })
            }
            add(box)
            add(OrtoSync.buildBox(this, p, busy, error, t("Sync copies notes each side lacks (matched by title and body).")) { sync(it) })
            editor = null
        } else {
            val field = Lcd.input(this, p, t("Write a note…"), multiline = true)
            if (index >= 0) field.setText(notes.getString(index))
            add(field.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = Lcd.dp(this@NotesActivity, 8) }
            })
            editor = field
            add(Lcd.keyRow(this, p, if (index >= 0) listOf(t("Done"), t("Delete")) else listOf(t("Done"))) { key ->
                if (key == t("Delete")) {
                    Lcd.confirm(this, t("Delete this note?")) {
                        notes.remove(index); save("notes", notes)
                        editor = null; editing = null; render()
                    }
                } else {
                    saveEditor(); editing = null; render()
                }
            })
        }
    }

    private fun sync(id: JSONObject) {
        if (busy != null) return
        ask(t("Reading Orto notes…"), "ortoList", JSONArray().put(id).put("vault")) { raw ->
            val remoteAll = JSONArray(raw).objects().filter { !it.optBoolean("trash") }
            val local = load("notes")
            val localTexts = (0 until local.length()).map { local.getString(it) }
            val remotePairs = remoteAll.map { it.optString("title") to it.optString("body") }
            val toOrto = OrtoSyncMath.missingNotes(localTexts, remotePairs)
            val seenLocal = localTexts.map(OrtoSyncMath::splitNote).map { (t, b) -> OrtoSyncMath.noteKey(t, b) }.toMutableSet()
            val toLocal = remoteAll.filter { seenLocal.add(OrtoSyncMath.noteKey(it.optString("title"), it.optString("body"))) }
            if (toOrto.isEmpty() && toLocal.isEmpty()) {
                Toast.makeText(this, t("Already in sync"), Toast.LENGTH_SHORT).show()
                return@ask
            }
            android.app.AlertDialog.Builder(this)
                .setMessage(t("Copy {0} notes to Orto and {1} notes to Liliput?", toOrto.size, toLocal.size))
                .setPositiveButton(t("Copy")) { _, _ ->
                    if (toLocal.isNotEmpty()) {
                        val cur = load("notes")
                        toLocal.forEach { n -> cur.put(OrtoSyncMath.joinNote(n.optString("title"), n.optString("body"))) }
                        save("notes", cur)
                    }
                    if (toOrto.isEmpty()) {
                        Toast.makeText(this, t("Copied {0} to Liliput", toLocal.size), Toast.LENGTH_SHORT).show()
                        render()
                        return@setPositiveButton
                    }
                    val now = System.currentTimeMillis()
                    val items = JSONArray()
                    toOrto.forEachIndexed { idx, (title, body) ->
                        items.put(JSONObject().put("value", JSONObject()
                            .put("title", title).put("body", body).put("cat", "general")
                            .put("pinned", false).put("trash", false).put("projectId", "")
                            .put("timestamp", now + idx)))
                    }
                    ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put("vault").put(items)) {
                        Toast.makeText(this, t("Synced: {0} to Orto, {1} to Liliput", items.length(), toLocal.size), Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(t("Cancel"), null)
                .show()
        }
    }

    private fun ask(label: String, method: String, args: JSONArray, ok: (String) -> Unit) {
        busy = label; error = null; render()
        engine.call(method, args) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess(ok).onFailure { error = t("{0}. Is the Freenet node running? (Freenet app, Node)", it.message) }
            render()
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

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing != null) { saveEditor(); editing = null; render() } else super.onBackPressed()
    }
}

/** Checklist: add things, tick them off. Long-press removes one. */
class ChecklistActivity : LcdScreen() {
    override val screenTitle = "Checklist"
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var busy: String? = null
    private var error: String? = null

    override fun build() {
        val items = load("checklist")
        val field = Lcd.input(this, p, t("Add a thing"))
        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Lcd.dp(this@ChecklistActivity, 8), 0, 0)
            addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Lcd.key(this@ChecklistActivity, p, t("Add")) {
                val text = field.text.toString().trim()
                if (text.isNotEmpty()) {
                    items.put(JSONObject().put("t", text).put("d", false).put("updatedAt", System.currentTimeMillis()))
                    save("checklist", items)
                    render()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = Lcd.dp(this@ChecklistActivity, 6) })
        }
        add(addRow)

        val box = Lcd.box(this, p, t("To do"))
        items.objects().forEachIndexed { i, item ->
            val done = item.getBoolean("d")
            box.addView(Lcd.row(this, p, (if (done) "[x] " else "[ ] ") + item.getString("t"), "") {
                item.put("d", !done).put("updatedAt", System.currentTimeMillis())
                save("checklist", items); render()
            }.apply {
                setOnLongClickListener {
                    OrtoSync.addDeletedSoul(this@ChecklistActivity, DELETED_KEY, item.optString("soul"))
                    items.remove(i); save("checklist", items); render(); true
                }
            })
        }
        add(box)
        val doneCount = items.objects().count { it.getBoolean("d") }
        if (doneCount > 0) {
            add(Lcd.row(this, p, t("Clear done"), "$doneCount >") {
                val left = JSONArray()
                items.objects().forEach {
                    if (it.getBoolean("d")) OrtoSync.addDeletedSoul(this, DELETED_KEY, it.optString("soul"))
                    else left.put(it)
                }
                save("checklist", left); render()
            })
        }
        add(Lcd.text(this, t("Tap to tick, long-press to remove"), 13f, p.dim))
        val keepLocal = OrtoSync.keepLocal(this)
        val hint = if (keepLocal) t("Syncs your checklist with Orto without deleting items from Liliput.")
        else t("Syncs your checklist with Orto tasks (newest change wins).")
        add(OrtoSync.buildBox(this, p, busy, error, hint, showKeepLocalOption = true) { sync(it) })
    }

    private fun sync(id: JSONObject) {
        if (busy != null) return
        val keepLocal = OrtoSync.keepLocal(this)
        ask(t("Reading Orto tasks…"), "ortoList", JSONArray().put(id).put("tasks")) { raw ->
            val rawBySoul = HashMap<String, JSONObject>()
            val remote = ArrayList<OrtoSyncMath.RemoteTask>()
            JSONArray(raw).objects().forEach { obj ->
                val soul = obj.optString("soul")
                val title = obj.optString("title")
                if (soul.isNotEmpty() && title.isNotEmpty()) {
                    rawBySoul[soul] = obj
                    remote += OrtoSyncMath.RemoteTask(soul, title, obj.optString("status", "todo"), obj.optBoolean("trash"), obj.optLong("updatedAt"))
                }
            }
            val local = load("checklist").objects().map {
                OrtoSyncMath.LocalCheckItem(it.getString("t"), it.getBoolean("d"), it.optString("soul").takeIf { s -> s.isNotEmpty() }, it.optLong("updatedAt"))
            }
            val deleted = OrtoSync.deletedSouls(this, DELETED_KEY)
            val res = OrtoSyncMath.mergeChecklist(local, remote, deleted, mirrorDeletes = !keepLocal)
            val nextArray = JSONArray()
            res.local.forEach { it ->
                nextArray.put(JSONObject().put("t", it.text).put("d", it.done).put("updatedAt", it.updatedAt)
                    .apply { it.soul?.let { s -> put("soul", s) } })
            }
            if (res.push.isEmpty()) {
                save("checklist", nextArray)
                if (!keepLocal) OrtoSync.clearDeletedSouls(this, DELETED_KEY)
                Toast.makeText(this, if (res.pulledCount == 0) t("Already in sync") else t("Synced: {0} from Orto", res.pulledCount), Toast.LENGTH_SHORT).show()
                return@ask
            }
            val now = System.currentTimeMillis()
            val pushItems = JSONArray()
            res.push.forEach { pItem ->
                val value = pItem.soul?.let { rawBySoul[it] }?.let { JSONObject(it.toString()) } ?: JSONObject()
                    .put("priority", "medium").put("desc", "").put("dueDate", JSONObject.NULL)
                    .put("tags", JSONArray()).put("assignee", "").put("projectId", "").put("links", JSONArray())
                    .put("createdAt", now)
                value.remove("soul"); value.remove("updatedAt")
                value.put("title", pItem.title)
                    .put("status", if (pItem.done) "done" else "todo")
                    .put("column", if (pItem.done) "done" else "todo")
                    .put("trash", pItem.trash)
                if (pItem.done) {
                    if (!value.has("completedAt") || value.isNull("completedAt")) value.put("completedAt", now)
                } else {
                    value.put("completedAt", JSONObject.NULL)
                }
                pushItems.put(JSONObject().put("value", value).apply { pItem.soul?.let { s -> put("soul", s) } })
            }
            ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put("tasks").put(pushItems)) { putRaw ->
                val souls = JSONArray(putRaw)
                res.push.forEachIndexed { idx, pItem ->
                    if (pItem.localIndex != null && idx < souls.length()) {
                        nextArray.getJSONObject(pItem.localIndex).put("soul", souls.getString(idx)).put("updatedAt", now)
                    }
                }
                save("checklist", nextArray)
                if (!keepLocal) OrtoSync.clearDeletedSouls(this, DELETED_KEY)
                Toast.makeText(this, t("Synced: {0} to Orto, {1} from Orto", res.push.size, res.pulledCount), Toast.LENGTH_SHORT).show()
            }
        }
    }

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

    companion object {
        private const val DELETED_KEY = "checklist_deleted_souls"
    }
}

/** Habits: tick today for each habit, see the last 7 days. No streaks. */
class HabitsActivity : LcdScreen() {
    override val screenTitle = "Habits"
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var busy: String? = null
    private var error: String? = null

    override fun build() {
        val habits = load("habits")
        val days = (6 downTo 0).map { dayKey(it) }
        val box = Lcd.box(this, p, t("Today      last 7 days"))
        habits.objects().forEachIndexed { i, habit ->
            val done = habit.optJSONArray("days") ?: JSONArray().also { habit.put("days", it) }
            val set = (0 until done.length()).map { done.getString(it) }.toMutableSet()
            val today = days.last()
            val strip = days.joinToString("") { if (it in set) "#" else "." }
            box.addView(Lcd.row(this, p, (if (today in set) "[x] " else "[ ] ") + habit.getString("name"), strip) {
                if (!set.remove(today)) set.add(today)
                habit.put("days", JSONArray(set.sorted().takeLast(400))).put("updatedAt", System.currentTimeMillis())
                save("habits", habits); render()
            }.apply {
                setOnLongClickListener {
                    Lcd.confirm(this@HabitsActivity, t("Delete \"{0}\"?", habit.getString("name"))) {
                        OrtoSync.addDeletedSoul(this@HabitsActivity, DELETED_KEY, habit.optString("soul"))
                        habits.remove(i); save("habits", habits); render()
                    }
                    true
                }
            })
        }
        add(box)
        if (habits.length() < 14) {
            val field = Lcd.input(this, p, t("New habit (max 14)"))
            add(field.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = Lcd.dp(this@HabitsActivity, 10) }
            })
            add(Lcd.keyRow(this, p, listOf(t("Add habit"))) {
                val name = field.text.toString().trim()
                if (name.isNotEmpty()) {
                    habits.put(JSONObject().put("name", name).put("days", JSONArray()).put("updatedAt", System.currentTimeMillis()))
                    save("habits", habits); render()
                }
            })
        }
        add(Lcd.text(this, t("Tap to tick today, long-press to delete"), 13f, p.dim))
        val keepLocal = OrtoSync.keepLocal(this)
        val hint = if (keepLocal) t("Syncs your habits with Orto without deleting items from Liliput.")
        else t("Syncs your habits and completed days with Orto.")
        add(OrtoSync.buildBox(this, p, busy, error, hint, showKeepLocalOption = true) { sync(it) })
    }

    private fun sync(id: JSONObject) {
        if (busy != null) return
        val keepLocal = OrtoSync.keepLocal(this)
        ask(t("Reading Orto habits…"), "ortoList", JSONArray().put(id).put("habits")) { raw ->
            val rawBySoul = HashMap<String, JSONObject>()
            val remote = ArrayList<OrtoSyncMath.RemoteHabit>()
            JSONArray(raw).objects().forEach { obj ->
                val soul = obj.optString("soul")
                val name = obj.optString("name")
                if (soul.isNotEmpty() && name.isNotEmpty()) {
                    rawBySoul[soul] = obj
                    val arr = obj.optJSONArray("days") ?: JSONArray()
                    val rDays = (0 until arr.length()).map { arr.getString(it) }
                    remote += OrtoSyncMath.RemoteHabit(soul, name, rDays, obj.optBoolean("trash"), obj.optLong("updatedAt"))
                }
            }
            val local = load("habits").objects().map { obj ->
                val arr = obj.optJSONArray("days") ?: JSONArray()
                val lDays = (0 until arr.length()).map { arr.getString(it) }
                OrtoSyncMath.LocalHabit(obj.getString("name"), lDays, obj.optString("soul").takeIf { s -> s.isNotEmpty() }, obj.optLong("updatedAt"))
            }
            val deleted = OrtoSync.deletedSouls(this, DELETED_KEY)
            val res = OrtoSyncMath.mergeHabits(local, remote, deleted, mirrorDeletes = !keepLocal)
            val nextArray = JSONArray()
            res.local.forEach { it ->
                nextArray.put(JSONObject().put("name", it.name).put("days", JSONArray(it.days)).put("updatedAt", it.updatedAt)
                    .apply { it.soul?.let { s -> put("soul", s) } })
            }
            if (res.push.isEmpty()) {
                save("habits", nextArray)
                if (!keepLocal) OrtoSync.clearDeletedSouls(this, DELETED_KEY)
                Toast.makeText(this, if (res.pulledCount == 0) t("Already in sync") else t("Synced: {0} from Orto", res.pulledCount), Toast.LENGTH_SHORT).show()
                return@ask
            }
            val now = System.currentTimeMillis()
            val pushItems = JSONArray()
            res.push.forEach { pItem ->
                val value = pItem.soul?.let { rawBySoul[it] }?.let { JSONObject(it.toString()) } ?: JSONObject().put("createdAt", now)
                value.remove("soul"); value.remove("updatedAt")
                value.put("name", pItem.name).put("days", JSONArray(pItem.days)).put("trash", pItem.trash)
                pushItems.put(JSONObject().put("value", value).apply { pItem.soul?.let { s -> put("soul", s) } })
            }
            ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put("habits").put(pushItems)) { putRaw ->
                val souls = JSONArray(putRaw)
                res.push.forEachIndexed { idx, pItem ->
                    if (pItem.localIndex != null && idx < souls.length()) {
                        nextArray.getJSONObject(pItem.localIndex).put("soul", souls.getString(idx)).put("updatedAt", now)
                    }
                }
                save("habits", nextArray)
                if (!keepLocal) OrtoSync.clearDeletedSouls(this, DELETED_KEY)
                Toast.makeText(this, t("Synced: {0} to Orto, {1} from Orto", res.push.size, res.pulledCount), Toast.LENGTH_SHORT).show()
            }
        }
    }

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

    private fun dayKey(daysAgo: Int): String {
        val c = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -daysAgo) }
        return String.format(java.util.Locale.US, "%04d-%02d-%02d",
            c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH))
    }

    companion object {
        private const val DELETED_KEY = "habits_deleted_souls"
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
        val box = Lcd.box(this, p, t("Convert"))
        box.addView(Lcd.row(this, p, t("Kind"), t(name) + " >") {
            category = (category + 1) % Units.categories.size; from = 0; to = 1; render()
        })
        box.addView(Lcd.row(this, p, t("From"), units[from].first + " >") { from = (from + 1) % units.size; render() })
        box.addView(Lcd.row(this, p, t("To"), units[to].first + " >") { to = (to + 1) % units.size; render() })
        add(box)

        val result = Lcd.text(this, "", 36f, p.fg)
        fun update(text: String) {
            input = text
            val v = text.replace(',', '.').toDoubleOrNull()
            result.setText(if (v == null) "--" else Calc.fmt(Units.convert(category, v, from, to)) + " " + units[to].first)
        }
        val field = Lcd.input(this, p, t("Value")).apply {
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
        add(Lcd.row(this, p, t("Swap units"), "<>") { val t = from; from = to; to = t; render() })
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
        val cd = Lcd.box(this, p, t("Countdown"))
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
        cd.addView(Lcd.keyRow(this, p, listOf(if (endAt != 0L) t("Pause") else t("Start"), t("Reset"))) { key ->
            val now = SystemClock.elapsedRealtime()
            when {
                key == t("Reset") -> { endAt = 0L; leftMs = setMs; TimerAlarm.cancel(this) }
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

        val sw = Lcd.box(this, p, t("Stopwatch"))
        stopwatchView = Lcd.text(this, "", 48f, p.fg).apply { centered = true }
        sw.addView(stopwatchView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sw.addView(Lcd.keyRow(this, p, listOf(if (swStart != 0L) t("Stop") else t("Start"), t("Reset"))) { key ->
            val now = SystemClock.elapsedRealtime()
            when {
                key == t("Reset") -> { swStart = 0L; swAcc = 0L }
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
            Toast.makeText(this, t("Time's up"), Toast.LENGTH_LONG).show()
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
        val box = Lcd.box(this, p, t("Days"))
        entries.objects().forEachIndexed { i, e ->
            val date = DaysMath.parse(e.getString("date")) ?: return@forEachIndexed
            val n = DaysMath.daysFrom(today, date, e.optBoolean("yearly"))
            val text = when {
                n > 0 -> t("{0} days to {1}", n, e.getString("name"))
                n < 0 -> t("{0} days since {1}", -n, e.getString("name"))
                else -> t("Today: {0}", e.getString("name"))
            }
            box.addView(Lcd.row(this, p, text, if (e.optBoolean("yearly")) t("yearly") else "").apply {
                setOnLongClickListener {
                    Lcd.confirm(this@DaysActivity, t("Delete \"{0}\"?", e.getString("name"))) {
                        entries.remove(i); save("days", entries); render()
                    }
                    true
                }
            })
        }
        add(box)

        val form = Lcd.box(this, p, t("Add"))
        val name = Lcd.input(this, p, t("Lisbon, Mom's birthday, I quit…"))
        val date = Lcd.input(this, p, t("yyyy-mm-dd")).apply {
            inputType = android.text.InputType.TYPE_CLASS_DATETIME or android.text.InputType.TYPE_DATETIME_VARIATION_DATE
        }
        var yearly = false
        form.addView(name)
        form.addView(date, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Lcd.dp(this@DaysActivity, 6) })
        lateinit var yearlyRow: LinearLayout
        yearlyRow = Lcd.row(this, p, "[ ] ${t("Every year")}", "") {
            yearly = !yearly
            (yearlyRow.getChildAt(0) as LcdTextView).setText((if (yearly) "[x]" else "[ ]") + " " + t("Every year"))
        }
        form.addView(yearlyRow)
        form.addView(Lcd.keyRow(this, p, listOf(t("Add"))) {
            val n = name.text.toString().trim()
            val d = date.text.toString().trim()
            when {
                n.isEmpty() -> Toast.makeText(this, t("Give it a name"), Toast.LENGTH_SHORT).show()
                DaysMath.parse(d) == null -> Toast.makeText(this, t("Date as yyyy-mm-dd"), Toast.LENGTH_SHORT).show()
                else -> {
                    entries.put(JSONObject().put("name", n).put("date", d).put("yearly", yearly))
                    save("days", entries); render()
                }
            }
        })
        add(form)
        add(Lcd.text(this, t("Long-press an entry to delete it"), 13f, p.dim))
    }
}
