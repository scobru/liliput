package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.EditText
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** How this phone opens the Orto vault: its own preferences file, left out of every backup, like the Messages key. */
object OrtoKey {
    const val PREFS = "orto_key"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun id(c: Context): JSONObject? = prefs(c).getString("id", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
    fun save(c: Context, id: JSONObject?) = prefs(c).edit().clear().apply {
        if (id != null) putString("id", id.toString())
    }.commit()

    /** Keeps Orto aligned when the phone's Viso persona changes (unless Orto uses its own secret key). */
    fun syncFromVisoPersona(c: Context, engine: RpcCaller, who: JSONObject, done: () -> Unit = {}) {
        val current = id(c)
        if (current != null && current.has("secret")) { done(); return }
        val persona = who.optString("persona")
        if (current != null && current.optString("persona") == persona) { done(); return }
        if (who.has("rk") && who.has("sk") && persona.isNotEmpty()) {
            engine.call("ortoFromPersona", JSONArray().put(who.getString("sk"))) { r ->
                r.onSuccess { save(c, JSONObject(it)) }
                done()
            }
        } else {
            if (current != null && persona.isNotEmpty()) save(c, null)
            done()
        }
    }
    /** Orto's events and notes as last read; kept with the key, out of backups, cleared on disconnect. */
    fun events(c: Context): JSONArray = runCatching { JSONArray(prefs(c).getString("events", "[]")) }.getOrDefault(JSONArray())
    fun saveEvents(c: Context, list: JSONArray) = prefs(c).edit().putString("events", list.toString()).apply()
    fun notes(c: Context): JSONArray? = prefs(c).getString("notes", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
    fun saveNotes(c: Context, list: JSONArray) = prefs(c).edit().putString("notes", list.toString()).apply()
}

/** Shared Orto sync helpers (deleted-soul queue and sync card) for offline-capable mini apps. */
object OrtoSync {
    fun deletedSouls(c: Context, key: String): Set<String> {
        val raw = c.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString(key, "[]")
        val a = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until a.length()).map { a.getString(it) }.toSet()
    }

    fun addDeletedSoul(c: Context, key: String, soul: String?) {
        if (soul.isNullOrBlank()) return
        val next = (deletedSouls(c, key) + soul).toList()
        c.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).edit().putString(key, JSONArray(next).toString()).apply()
    }

    fun clearDeletedSouls(c: Context, key: String) {
        c.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).edit().remove(key).apply()
    }

    fun keepLocal(c: Context): Boolean =
        c.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getBoolean("orto_keep_local", false)

    fun setKeepLocal(c: Context, keep: Boolean) {
        c.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).edit().putBoolean("orto_keep_local", keep).apply()
    }

    fun buildBox(
        screen: LcdScreen,
        p: ThemeManager.Palette,
        busy: String?,
        error: String?,
        hint: String,
        showKeepLocalOption: Boolean = false,
        onSync: (JSONObject) -> Unit
    ): View {
        val box = Lcd.box(screen, p, "Orto")
        busy?.let { box.addView(Lcd.text(screen, it, 15f, p.dim)) }
        error?.let { box.addView(Lcd.wrapped(screen, it, p.dim)) }
        val id = OrtoKey.id(screen)
        if (id == null) {
            box.addView(Lcd.row(screen, p, screen.t("Connect your Orto account"), ">") {
                screen.startActivity(Intent(screen, OrtoActivity::class.java))
            })
        } else {
            box.addView(Lcd.row(screen, p, screen.t("Sync with Orto"), ">") { onSync(id) })
            if (showKeepLocalOption) {
                val keep = keepLocal(screen)
                val mark = if (keep) "[x] " else "[ ] "
                box.addView(Lcd.row(screen, p, mark + screen.t("Keep Liliput items (no deletes)"), "") {
                    setKeepLocal(screen, !keep)
                    screen.render()
                })
            }
            box.addView(Lcd.text(screen, hint, 13f, p.dim))
        }
        return box
    }
}

/**
 * Orto: the notes and calendar of an Orto account, read from and written to its encrypted vault on Freenet, so they
 * are the same here and in Orto. Text only.
 */
class OrtoActivity : LcdScreen() {
    override val screenTitle = "Orto"
    override val needsNode = true
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var tab = "Notes"
    private var notes: JSONArray? = null
    private var events: JSONArray? = null
    private var notesRefreshed = false
    private var eventsRefreshed = false
    private var hydrated = false
    private var editing: JSONObject? = null // the note or event open in the editor; no "soul" when new
    private val fields = HashMap<String, EditText>()
    private var showPast = false
    private var busy: String? = null
    private var error: String? = null

    override fun headerRight() = t(tab)

    override fun build() {
        val id = OrtoKey.id(this) ?: return setup()
        if (!hydrated) {
            hydrated = true
            notes = OrtoKey.notes(this)
            events = OrtoKey.events(this).takeIf { it.length() > 0 }
        }
        val open = editing
        if (open != null) {
            if (tab == "Notes") noteEditor(id, open) else eventEditor(id, open)
            status()
            return
        }
        add(Lcd.keyRow(this, p, listOf(t("Notes"), t("Calendar"), t("Refresh")), 15f) {
            when (it) {
                t("Refresh") -> reload(id)
                t("Notes") -> { tab = "Notes"; render() }
                else -> { tab = "Calendar"; render() }
            }
        })
        status()
        if (tab == "Notes") notesList(id) else calendarList(id)
        add(Lcd.row(this, p, t("Orto account"), ">") { accountMenu() })
    }

    private fun setup() {
        val box = Lcd.box(this, p, t("Connect Orto"))
        box.addView(Lcd.wrapped(this, t("Your Orto notes and calendar, the same here and in Orto. Liliput opens your Orto " +
            "vault on Freenet with the same identity as Orto: your Viso persona, or Orto's own Freenet key."), p.fg))
        val who = MessagesKey.who(this)
        val seed = who != null && who.has("rk") && who.has("persona") // a Viso persona whose key this phone holds
        val myPersonaLabel = if (seed) t("My Viso persona ({0})", RadicaMath.short(who!!.optString("persona"))) else ""
        val keys = (if (seed) listOf(myPersonaLabel) else emptyList()) + listOf(t("Sign in with Viso"), t("Orto key"))
        keys.forEach { k ->
            box.addView(Lcd.row(this, p, k, ">") {
                when (k) {
                    myPersonaLabel -> ask(t("Opening your Orto vault…"), "ortoFromPersona", JSONArray().put(who!!.getString("sk"))) { connect(JSONObject(it)) }
                    t("Sign in with Viso") -> {
                        error = null
                        VisoSignIn.start(this, engine, ORTO, { busy = it; render() }) { r -> r.onSuccess(::connect).onFailure(::fail) }
                    }
                    else -> pasteKey()
                }
            })
        }
        box.addView(Lcd.text(this, t("The key stays on this phone and is never in Liliput's backup."), 13f, p.dim))
        add(box)
        status()
    }

    private fun pasteKey() {
        val f = Lcd.input(this, p, t("64 hex characters"))
        AlertDialog.Builder(this).setTitle(t("Orto key"))
            .setMessage(t("In Orto on Freenet: Settings, Copy secret key. Anyone who has it can read and change your Orto data."))
            .setView(f)
            .setPositiveButton(t("Connect")) { _, _ ->
                val s = f.text.toString().trim().lowercase()
                if (!s.matches(Regex("[0-9a-f]{64}"))) toast(t("An Orto key is 64 hex characters")) else connect(JSONObject().put("secret", s))
            }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun connect(id: JSONObject) {
        OrtoKey.save(this, id)
        notes = null; events = null; notesRefreshed = false; eventsRefreshed = false; hydrated = false; error = null
        render()
    }

    private fun accountMenu() {
        val id = OrtoKey.id(this)
        val who = MessagesKey.who(this)
        val curPersona = id?.optString("persona").orEmpty()
        val activePersona = who?.optString("persona").orEmpty()
        val canSwitchToActive = who != null && who.has("rk") && activePersona.isNotEmpty() && activePersona != curPersona
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (canSwitchToActive) {
            items += t("Use active Viso persona ({0})", RadicaMath.short(activePersona)) to {
                ask(t("Opening your Orto vault…"), "ortoFromPersona", JSONArray().put(who!!.getString("sk"))) { connect(JSONObject(it)) }
            }
        }
        items += t("Disconnect Orto on this phone") to {
            Lcd.confirm(this, t("Disconnect? Your Orto data stays on Freenet; connect again to see it here.")) {
                OrtoKey.save(this, null); notes = null; events = null; notesRefreshed = false; eventsRefreshed = false; hydrated = false; render()
            }
        }
        val title = when {
            id == null -> t("Orto account")
            curPersona.isNotEmpty() -> t("Viso: {0}", RadicaMath.short(curPersona))
            else -> t("Orto's own key")
        }
        AlertDialog.Builder(this).setTitle(title)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    // ---- notes ----

    private fun notesList(id: JSONObject) {
        add(Lcd.row(this, p, t("+ New note"), "") { edit(JSONObject()) })
        val list = notes
        if ((list == null || !notesRefreshed) && busy == null && error == null) {
            root.post { if (busy == null && (notes == null || !notesRefreshed)) reload(id) } // not inside this render
        }
        if (list != null) {
            val shown = list.objects().filter { !it.optBoolean("trash") }
                .sortedWith(compareByDescending<JSONObject> { it.optBoolean("pinned") }.thenByDescending { it.optLong("timestamp") })
            val box = Lcd.box(this, p, t("{0} notes", shown.size))
            if (shown.isEmpty()) box.addView(Lcd.wrapped(this, t("No notes in Orto yet."), p.dim))
            shown.forEach { n ->
                val title = n.optString("title").ifBlank { n.optString("body").lineSequence().first() }.ifBlank { t("(empty)") }
                box.addView(Lcd.row(this, p, (if (n.optBoolean("pinned")) "* " else "") + title.take(30), ">") { edit(n) })
            }
            add(box)
            add(Lcd.row(this, p, t("Copy Liliput's notes to Orto"), ">") { copyLocalNotes(id) })
        }
    }

    private fun noteEditor(id: JSONObject, n: JSONObject) {
        val title = field("title", t("Title"), n.optString("title"))
        val body = field("body", t("Write a note…"), n.optString("body"), multiline = true)
        add(title); add(body)
        add(Lcd.keyRow(this, p, if (n.has("soul")) listOf(t("Save"), t("Delete"), t("Cancel")) else listOf(t("Save"), t("Cancel")), 15f) { k ->
            when (k) {
                t("Cancel") -> close()
                t("Delete") -> Lcd.confirm(this, t("Move this note to Orto's trash?")) { saveNote(id, n, n.optString("title"), n.optString("body"), trash = true) }
                else -> if (title.text.isBlank() && body.text.isBlank()) toast(t("Write something first"))
                    else saveNote(id, n, title.text.toString(), body.text.toString(), trash = false)
            }
        })
    }

    private fun saveNote(id: JSONObject, n: JSONObject, title: String, body: String, trash: Boolean) {
        val v = JSONObject(n.toString()) // keeps Orto's other fields (category, project, links)
            .put("title", title).put("body", body).put("trash", trash).put("timestamp", System.currentTimeMillis())
        if (!v.has("cat")) v.put("cat", "general")
        if (!v.has("pinned")) v.put("pinned", false)
        if (!v.has("projectId")) v.put("projectId", "")
        write(id, "vault", JSONArray().put(item(n, v)), if (trash) t("Moved to trash") else t("Saved in Orto"))
    }

    /** Copies Liliput's Notes that Orto does not already have (matched by title and body); the Liliput copies stay. */
    private fun copyLocalNotes(id: JSONObject) {
        if (busy != null) return toast(t("Reading Orto…"))
        val local = load("notes")
        if (local.length() == 0) return toast(t("Liliput's Notes is empty"))
        val localTexts = (0 until local.length()).map { local.getString(it) }
        val remote = (notes ?: JSONArray()).objects().filter { !it.optBoolean("trash") }
            .map { it.optString("title") to it.optString("body") }
        val toCopy = OrtoSyncMath.missingNotes(localTexts, remote)
        if (toCopy.isEmpty()) return toast(t("Already in sync"))
        AlertDialog.Builder(this)
            .setMessage(t("Copy {0} notes from Liliput's Notes into Orto?", toCopy.size))
            .setPositiveButton(t("Copy")) { _, _ ->
                val now = System.currentTimeMillis()
                val items = JSONArray()
                toCopy.forEachIndexed { i, (title, body) ->
                    items.put(JSONObject().put("value", JSONObject().put("title", title)
                        .put("body", body).put("cat", "general").put("pinned", false)
                        .put("trash", false).put("projectId", "").put("timestamp", now + i)))
                }
                write(id, "vault", items, t("Copied to Orto"))
            }
            .setNegativeButton(t("Cancel"), null)
            .show()
    }

    // ---- calendar ----

    private fun calendarList(id: JSONObject) {
        add(Lcd.row(this, p, t("+ New event"), "") { edit(JSONObject()) })
        val list = events
        if ((list == null || !eventsRefreshed) && busy == null && error == null) {
            root.post { if (busy == null && (events == null || !eventsRefreshed)) reload(id) } // not inside this render
        }
        if (list != null) {
            val from = OrtoMath.today()
            val shown = list.objects().filter { !it.optBoolean("trash") && (showPast || it.optLong("end", it.optLong("start")) >= from) }
                .sortedBy { it.optLong("start") }
            val box = Lcd.box(this, p, if (showPast) t("All events") else t("From today"))
            if (shown.isEmpty()) box.addView(Lcd.wrapped(this, t("Nothing on the calendar."), p.dim))
            shown.forEach { e ->
                box.addView(Lcd.text(this, OrtoMath.label(e.optLong("start"), e.optBoolean("allDay")), 13f, p.dim)
                    .apply { setPadding(0, Lcd.dp(this@OrtoActivity, 8), 0, 0) })
                box.addView(Lcd.row(this, p, e.optString("title").take(30), ">") { edit(e) })
            }
            add(box)
            add(Lcd.row(this, p, if (showPast) t("Hide past events") else t("Show past events"), "") { showPast = !showPast; render() })
        }
    }

    private fun eventEditor(id: JSONObject, e: JSONObject) {
        val start = e.optLong("start", OrtoMath.today())
        val title = field("title", t("Title"), e.optString("title"))
        val date = field("date", t("Date: yyyy-mm-dd"), OrtoMath.date(start))
        val time = field("time", t("Time: hh:mm (empty: all day)"), if (e.has("start") && !e.optBoolean("allDay")) OrtoMath.time(start) else "")
        val notesField = field("notes", t("Notes"), e.optString("notes"), multiline = true)
        listOf(title, date, time, notesField).forEach(::add)
        add(Lcd.keyRow(this, p, if (e.has("soul")) listOf(t("Save"), t("Delete"), t("Cancel")) else listOf(t("Save"), t("Cancel")), 15f) { k ->
            when (k) {
                t("Cancel") -> close()
                t("Delete") -> Lcd.confirm(this, t("Move this event to Orto's trash?")) {
                    write(id, "calendar", JSONArray().put(item(e, JSONObject(e.toString()).put("trash", true))), t("Moved to trash"))
                }
                else -> {
                    val s = OrtoMath.start(date.text.toString(), time.text.toString())
                    when {
                        title.text.isBlank() -> toast(t("Give the event a title"))
                        s == null -> toast(t("Date as 2026-12-31, time as 14:30"))
                        else -> {
                            val allDay = time.text.isBlank()
                            val length = if (e.has("start")) e.optLong("end", start) - start else if (allDay) 0L else 3_600_000L
                            val v = JSONObject(e.toString()).put("title", title.text.toString().trim()).put("start", s)
                                .put("end", s + maxOf(0L, length)).put("allDay", allDay).put("notes", notesField.text.toString()).put("trash", false)
                            write(id, "calendar", JSONArray().put(item(e, v)), t("Saved in Orto"))
                        }
                    }
                }
            }
        })
    }

    // ---- shared ----

    private fun field(key: String, hint: String, value: String, multiline: Boolean = false): EditText {
        val old = fields[key]?.text?.toString() // a redraw must not drop what is being typed
        return Lcd.input(this, p, hint, multiline).apply { setText(old ?: value) }.also { fields[key] = it }
    }

    private fun edit(record: JSONObject) { editing = record; fields.clear(); error = null; render() }
    private fun close() { editing = null; fields.clear(); render() }

    private fun item(old: JSONObject, value: JSONObject) = JSONObject().put("value", value).apply { old.optString("soul").takeIf { it.isNotEmpty() }?.let { put("soul", it) } }

    private fun reload(id: JSONObject) {
        val coll = if (tab == "Notes") "vault" else "calendar"
        if (coll == "vault") notesRefreshed = true else eventsRefreshed = true
        val label = if (notes == null && events == null) t("Opening your Orto vault… (the first time takes a few seconds)") else t("Reading Orto…")
        ask(label, "ortoList", JSONArray().put(id).put(coll)) {
            if (coll == "vault") notes = JSONArray(it).also { n -> OrtoKey.saveNotes(this, n) }
            else events = JSONArray(it).also { e -> OrtoKey.saveEvents(this, e) }
        }
    }

    private fun write(id: JSONObject, coll: String, items: JSONArray, done: String) =
        ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put(coll).put(items)) {
            toast(done)
            editing = null; fields.clear()
            if (coll == "vault") { notes = null; notesRefreshed = false } else { events = null; eventsRefreshed = false } // read again, with Orto's other changes
        }

    private fun status() {
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    /** One engine call with a status line; [ok] gets the JSON answer. */
    private fun ask(label: String, method: String, args: JSONArray, ok: (String) -> Unit) {
        busy = label; error = null; render()
        engine.call(method, args) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess(ok).onFailure(::fail)
            render()
        }
    }

    private fun fail(e: Throwable) {
        busy = null
        error = t("{0}. Is the Freenet node running? (Freenet app, Node)", e.message)
        render()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing != null) close() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    companion object {
        const val ORTO = "9eBjDkH6ZXA6ehUyWBBjT6Xg4tQE4ALZjSsgXERds4yZ" // Orto's web contract on Freenet
    }
}
