package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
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
        if (current != null && (current.has("secret") || current.has("server"))) { done(); return }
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
    /** Which phone event is which Orto event; tied to this account, so kept (and cleared) with its key. */
    fun calendarLinks(c: Context): List<CalLink> = runCatching {
        val a = JSONArray(prefs(c).getString("calendar_links", "[]"))
        (0 until a.length()).map { a.getJSONArray(it) }.map { CalLink(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getLong(5)) }
    }.getOrDefault(emptyList())
    fun saveCalendarLinks(c: Context, links: List<CalLink>) = prefs(c).edit().putString("calendar_links",
        JSONArray(links.map { JSONArray(listOf(it.phone, it.soul, it.phonePrint, it.ortoPrint, it.day, it.cal)) }).toString()).apply()
    /** Which phone contact is which Orto contact, kept like [calendarLinks]. */
    fun contactLinks(c: Context): List<ContactLink> = runCatching {
        fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }
        val a = JSONArray(prefs(c).getString("contact_links", "[]"))
        (0 until a.length()).map { a.getJSONArray(it) }.map {
            ContactLink(it.getLong(0), it.getString(1), it.getString(2),
                ContactCard(it.getString(3), strings(it.getJSONArray(4)), strings(it.getJSONArray(5)), it.getString(6), it.getString(7)))
        }
    }.getOrDefault(emptyList())
    fun saveContactLinks(c: Context, links: List<ContactLink>) = prefs(c).edit().putString("contact_links", JSONArray(links.map {
        JSONArray().put(it.raw).put(it.account).put(it.soul).put(it.base.name).put(JSONArray(it.base.phones)).put(JSONArray(it.base.emails)).put(it.base.org).put(it.base.notes)
    }).toString()).apply()
    fun notes(c: Context): JSONArray? = prefs(c).getString("notes", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
    fun saveNotes(c: Context, list: JSONArray) = prefs(c).edit().putString("notes", list.toString()).apply()
    fun posts(c: Context): JSONArray? = prefs(c).getString("posts", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
    fun savePosts(c: Context, list: JSONArray) = prefs(c).edit().putString("posts", list.toString()).apply()
    /** An Orto call failed: what to check, for a Freenet vault or an Orto server. */
    fun failed(c: Context, message: String?) = if (id(c)?.has("server") == true) c.t("{0}. Is the Orto server reachable?", message)
        else c.t("{0}. Is the Freenet node running? (Freenet app, Node)", message)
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
 * Orto: the notes, calendar and public blog of an Orto account, read from and written to its vaults on Freenet or
 * on an Orto server (the user picks), so they are the same here and in Orto. Photos, videos and
 * other files go both ways: picked here and uploaded, or saved from Orto on the phone.
 */
class OrtoActivity : LcdScreen() {
    override val screenTitle = "Orto"
    // Freenet accounts need the node; an Orto server, or the setup screen (which offers one), does not
    override val needsNode: Boolean get() = OrtoKey.id(this)?.has("server") == false
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var tab = "Notes"
    private var notes: JSONArray? = null
    private var events: JSONArray? = null
    private var posts: JSONArray? = null
    private var media: JSONArray? = null // Orto's index of uploaded files (names, sizes), not the files
    private var mediaRefreshed = false
    private var mediaShown = 30
    private var upload: Upload? = null
    private var saving: Saving? = null
    private var transferLine: LcdTextView? = null
    private var notesRefreshed = false
    private var eventsRefreshed = false
    private var postsRefreshed = false
    private var blogKey: String? = null
    private var blogUrl: String? = null // an Orto server's public blog page
    private var readingBlog: JSONObject? = null
    private var readingPost: JSONObject? = null
    private var hydrated = false
    private var editing: JSONObject? = null // the note, event or post open in the editor; no "soul" when new
    private val fields = HashMap<String, EditText>()
    private var showPast = false
    private var serverForm = false // setup: the Orto server sign-in form is open
    private var busy: String? = null
    private var error: String? = null

    override fun headerRight() = t(tab)

    override fun build() {
        val id = OrtoKey.id(this) ?: return setup()
        if (!hydrated) {
            hydrated = true
            notes = OrtoKey.notes(this)
            events = OrtoKey.events(this).takeIf { it.length() > 0 }
            posts = OrtoKey.posts(this)
        }
        if (upload != null || saving != null) return transferScreen()
        val open = editing
        if (open != null) {
            when (tab) {
                "Notes" -> noteEditor(id, open)
                "Calendar" -> eventEditor(id, open)
                else -> postEditor(id, open)
            }
            status()
            return
        }
        add(Lcd.keyRow(this, p, listOf(t("Notes"), t("Calendar"), t("Blog")), 14f) {
            when (it) {
                t("Notes") -> { tab = "Notes"; render() }
                t("Calendar") -> { tab = "Calendar"; render() }
                else -> { tab = "Blog"; render() }
            }
        })
        add(Lcd.keyRow(this, p, listOf(t("Photos"), t("Files"), t("Refresh")), 14f) {
            when (it) {
                t("Photos") -> { tab = "Photos"; mediaShown = 30; render() }
                t("Files") -> { tab = "Files"; mediaShown = 30; render() }
                else -> if (tab == "Blog" && readingBlog != null) openBlog(readingBlog!!.optString("key")) else reload(id)
            }
        })
        status()
        when (tab) {
            "Notes" -> notesList(id)
            "Calendar" -> calendarList(id)
            "Photos", "Files" -> mediaList(id)
            else -> {
                val rp = readingPost
                val rb = readingBlog
                when {
                    rp != null -> postReader(rp)
                    rb != null -> blogReader(rb)
                    else -> blogHome(id)
                }
            }
        }
        add(Lcd.row(this, p, t("Sync phone contacts"), ">") { startActivity(Intent(this, ContactsActivity::class.java)) })
        add(Lcd.row(this, p, t("Orto account"), ">") { accountMenu() })
    }

    private fun setup() {
        if (serverForm) return serverSetup()
        val box = Lcd.box(this, p, t("Connect Orto"))
        box.addView(Lcd.wrapped(this, t("Your Orto notes and calendar, the same here and in Orto. Liliput opens your Orto " +
            "vault on Freenet with the same identity as Orto (your Viso persona, or Orto's own Freenet key), or signs in " +
            "to your Orto server with its username and password."), p.fg))
        val who = MessagesKey.who(this)
        val seed = who != null && who.has("rk") && who.has("persona") // a Viso persona whose key this phone holds
        val myPersonaLabel = if (seed) t("My Viso persona ({0})", RadicaMath.short(who!!.optString("persona"))) else ""
        val keys = (if (seed) listOf(myPersonaLabel) else emptyList()) + listOf(t("Sign in with Viso"), t("Orto key"), t("Orto server"))
        keys.forEach { k ->
            box.addView(Lcd.row(this, p, k, ">") {
                when (k) {
                    myPersonaLabel -> ask(t("Opening your Orto vault…"), "ortoFromPersona", JSONArray().put(who!!.getString("sk"))) { connect(JSONObject(it)) }
                    t("Sign in with Viso") -> {
                        error = null
                        VisoSignIn.start(this, engine, ORTO, { busy = it; render() }) { r -> r.onSuccess(::connect).onFailure(::fail) }
                    }
                    t("Orto server") -> { serverForm = true; fields.clear(); error = null; render() }
                    else -> pasteKey()
                }
            })
        }
        box.addView(Lcd.text(this, t("The key stays on this phone and is never in Liliput's backup."), 13f, p.dim))
        add(box)
        status()
    }

    /** Sign-in to an Orto server (Orto's server.js): no Freenet node needed. The password itself is never saved. */
    private fun serverSetup() {
        val box = Lcd.box(this, p, t("Orto server"))
        box.addView(Lcd.wrapped(this, t("The address of your Orto server and your Orto username and password. Liliput " +
            "keeps the encryption key and the login secret on this phone, never the password."), p.fg))
        add(box)
        val server = field("server", t("Server, e.g. orto.example.com"), "https://orto.scobrudot.dev")
            .apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        val user = field("user", t("Username"), "")
        val pass = field("pass", t("Password"), "").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val otp = field("otp", t("Two-factor code (if you set it up)"), "").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        listOf(server, user, pass, otp).forEach(::add)
        add(Lcd.keyRow(this, p, listOf(t("Sign in"), t("Cancel")), 15f) { k ->
            if (k == t("Cancel")) { serverForm = false; fields.clear(); error = null; render() }
            else if (server.text.isBlank() || user.text.isBlank() || pass.text.isEmpty()) toast(t("Server, username and password"))
            else ask(t("Signing in to Orto… (takes a few seconds)"), "ortoServerLogin", JSONArray().put(server.text.toString().trim())
                .put(user.text.toString().trim()).put(pass.text.toString()).put(otp.text.toString().trim())) {
                serverForm = false; fields.clear(); connect(JSONObject(it))
            }
        })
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
        notes = null; events = null; posts = null; media = null
        notesRefreshed = false; eventsRefreshed = false; postsRefreshed = false; mediaRefreshed = false
        blogKey = null; blogUrl = null; readingBlog = null; readingPost = null
        hydrated = false; error = null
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
            Lcd.confirm(this, t("Disconnect? Your Orto data stays in Orto; connect again to see it here.")) {
                OrtoKey.save(this, null)
                notes = null; events = null; posts = null; media = null
                notesRefreshed = false; eventsRefreshed = false; postsRefreshed = false; mediaRefreshed = false
                blogKey = null; blogUrl = null; readingBlog = null; readingPost = null
                hydrated = false; render()
            }
        }
        val title = when {
            id == null -> t("Orto account")
            id.has("server") -> t("Orto server: {0}", id.optString("name"))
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

    // ---- blog ----

    private fun blogHome(id: JSONObject) {
        if (blogKey == null) {
            engine.call("ortoBlogInfo", JSONArray().put(id)) { r ->
                r.onSuccess {
                    if (!isDestroyed) {
                        blogKey = JSONObject(it).optString("key")
                        blogUrl = JSONObject(it).optString("url").ifEmpty { null }
                        render()
                    }
                }
            }
        }
        val list = posts
        if ((list == null || !postsRefreshed) && busy == null && error == null) {
            root.post { if (busy == null && (posts == null || !postsRefreshed)) reload(id) }
        }
        add(Lcd.row(this, p, t("+ New post"), "") { edit(JSONObject()) })
        if (list != null) {
            val box = Lcd.box(this, p, t("{0} posts", list.length()))
            if (list.length() == 0) box.addView(Lcd.wrapped(this, t("No posts yet."), p.dim))
            list.objects().forEach { post ->
                val title = post.optString("title").ifBlank { t("(no title)") }.take(26)
                val date = OrtoMath.date(post.optLong("createdAt", post.optLong("updatedAt")))
                box.addView(Lcd.row(this, p, title, "$date >") { edit(post) })
            }
            add(box)
        }
        blogKey?.takeIf { it.isNotEmpty() }?.let { bk ->
            add(Lcd.row(this, p, t("Share blog key"), bk.take(10) + "… >") {
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Orto blog key", bk))
                toast(t("Blog key copied"))
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, bk), t("Share blog key")))
            })
        }

        blogUrl?.let { url ->
            add(Lcd.row(this, p, t("Share blog link"), ">") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, url), t("Share blog link")))
            })
        }

        val readBox = Lcd.box(this, p, t("Read a blog"))
        val keyInput = field("blog_key", t("Blog key or #blog= link"), "")
        readBox.addView(keyInput)
        readBox.addView(Lcd.keyRow(this, p, listOf(t("Open blog")), 15f) {
            val q = keyInput.text.toString().trim()
            if (q.isEmpty()) toast(t("Paste an Orto blog key")) else openBlog(q)
        })
        val saved = load("orto_blogs")
        if (saved.length() > 0) {
            saved.objects().forEachIndexed { i, b ->
                val k = b.optString("key")
                val lbl = b.optString("label").ifBlank { k.take(12) + "…" }
                readBox.addView(Lcd.row(this, p, lbl.take(24), k.take(8) + "… >") { openBlog(k) }.apply {
                    setOnLongClickListener {
                        Lcd.confirm(this@OrtoActivity, t("Remove {0}?", lbl)) {
                            saved.remove(i); save("orto_blogs", saved); render()
                        }
                        true
                    }
                })
            }
            readBox.addView(Lcd.text(this, t("Long-press a blog to remove it"), 13f, p.dim))
        }
        add(readBox)
    }

    private fun openBlog(keyOrLink: String) {
        ask(t("Reading blog…"), "ortoReadBlog", JSONArray().put(keyOrLink)) { raw ->
            readingBlog = JSONObject(raw)
            readingPost = null
            fields.remove("blog_key")
        }
    }

    private fun blogReader(blog: JSONObject) {
        val bk = blog.optString("key")
        val list = blog.optJSONArray("posts") ?: JSONArray()
        val saved = load("orto_blogs")
        val savedIdx = (0 until saved.length()).firstOrNull { saved.getJSONObject(it).optString("key") == bk }
        add(Lcd.keyRow(this, p, listOf(t("Back"), if (savedIdx == null) t("Follow") else t("Unfollow")), 15f) { k ->
            if (k == t("Back")) { readingBlog = null; readingPost = null; render() }
            else if (savedIdx == null) {
                val alias = list.objects().firstOrNull()?.optString("authorAlias").orEmpty()
                    .takeIf { it.isNotBlank() && !it.startsWith("fn_") } ?: (bk.take(10) + "…")
                saved.put(JSONObject().put("key", bk).put("label", alias))
                save("orto_blogs", saved); toast(t("Saved")); render()
            } else {
                saved.remove(savedIdx); save("orto_blogs", saved); toast(t("Removed")); render()
            }
        })
        val box = Lcd.box(this, p, bk.take(16) + "…")
        if (list.length() == 0) {
            box.addView(Lcd.wrapped(this, t("No posts found yet."), p.dim))
        } else {
            list.objects().forEach { post ->
                val title = post.optString("title").ifBlank { t("(no title)") }.take(26)
                val date = OrtoMath.date(post.optLong("createdAt", post.optLong("updatedAt")))
                box.addView(Lcd.row(this, p, title, "$date >") { readingPost = post; render() })
            }
        }
        add(box)
    }

    private fun postReader(post: JSONObject) {
        add(Lcd.keyRow(this, p, listOf(t("Back")), 15f) { readingPost = null; render() })
        val box = Lcd.box(this, p, post.optString("title").ifBlank { t("(no title)") })
        val date = OrtoMath.label(post.optLong("createdAt", post.optLong("updatedAt")), false)
        val tags = post.optString("tags")
        box.addView(Lcd.text(this, if (tags.isBlank()) date else "$date · $tags", 13f, p.dim))
        box.addView(Lcd.wrapped(this, post.optString("content"), p.fg).apply {
            setPadding(0, Lcd.dp(this@OrtoActivity, 8), 0, 0)
        })
        add(box)
    }

    private fun postEditor(id: JSONObject, post: JSONObject) {
        val title = field("title", t("Title"), post.optString("title"))
        val tags = field("tags", t("Tags (comma-separated)"), post.optString("tags"))
        val body = field("content", t("Write a post…"), post.optString("content"), multiline = true)
        add(title)
        add(tags.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Lcd.dp(this@OrtoActivity, 6) }
        })
        add(body.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Lcd.dp(this@OrtoActivity, 6) }
        })
        val keys = if (post.has("soul")) listOf(t("Publish"), t("Delete"), t("Cancel")) else listOf(t("Publish"), t("Cancel"))
        add(Lcd.keyRow(this, p, keys, 15f) { k ->
            when (k) {
                t("Cancel") -> close()
                t("Delete") -> Lcd.confirm(this, t("Delete this post?")) {
                    val payload = JSONObject().put("soul", post.getString("soul")).put("deleted", true)
                    ask(t("Deleting…"), "ortoPutPost", JSONArray().put(id).put(payload)) {
                        toast(t("Deleted"))
                        editing = null; fields.clear(); posts = null; postsRefreshed = false
                    }
                }
                else -> {
                    val ttl = title.text.toString().trim()
                    val cnt = body.text.toString().trim()
                    if (ttl.isEmpty() && cnt.isEmpty()) toast(t("Write something first"))
                    else {
                        val payload = JSONObject()
                            .put("title", ttl)
                            .put("content", cnt)
                            .put("tags", tags.text.toString().trim())
                            .put("deleted", false)
                        if (post.has("soul")) payload.put("soul", post.getString("soul"))
                        if (post.has("createdAt")) payload.put("createdAt", post.getLong("createdAt"))
                        ask(t("Publishing…"), "ortoPutPost", JSONArray().put(id).put(payload)) {
                            toast(t("Published"))
                            editing = null; fields.clear(); posts = null; postsRefreshed = false
                        }
                    }
                }
            }
        })
    }

    // ---- photos, videos and files ----

    /** The files picked for upload, sent one at a time. */
    private class Upload(val id: JSONObject, val uris: List<Uri>) {
        var at = 0
        var sent = 0
        var already = 0
        var stopped = false
        val failed = mutableListOf<String>()
    }

    private fun mediaList(id: JSONObject) {
        val photos = tab == "Photos"
        add(Lcd.row(this, p, if (photos) t("+ Upload photos and videos") else t("+ Upload files"), "") { pickMedia(photos) })
        add(Lcd.wrapped(this, if (photos) t("Encrypted on the phone, then sent to your Orto: photos show in its Photos, videos in its Media.")
            else t("Encrypted on the phone, then sent to your Orto's Files. Photos and videos are listed here too, as in Orto."), p.dim, 13f))
        val list = media
        if ((list == null || !mediaRefreshed) && busy == null && error == null) {
            root.post { if (busy == null && (media == null || !mediaRefreshed)) reload(id) } // not inside this render
        }
        if (list != null) {
            val shown = list.objects().filter { it.has("id") && (!photos || typeOf(it).matches(Regex("(image|video)/.*"))) }.sortedByDescending { it.optLong("addedAt") }
            val box = Lcd.box(this, p, if (photos) t("{0} photos and videos in Orto", shown.size) else t("{0} files in Orto", shown.size))
            if (shown.isNotEmpty()) box.addView(Lcd.text(this, t("Tap one to save it on the phone and open it"), 13f, p.dim))
            shown.take(mediaShown).forEach { f ->
                val row = Lcd.row(this, p, f.optString("name").take(24), android.text.format.Formatter.formatShortFileSize(this, f.optLong("size"))) { openMedia(id, f) }
                thumb(f)?.let { b ->
                    row.addView(android.widget.ImageView(this).apply { setImageBitmap(b); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }, 0,
                        LinearLayout.LayoutParams(Lcd.dp(this@OrtoActivity, 56), Lcd.dp(this@OrtoActivity, 56)).apply { marginEnd = Lcd.dp(this@OrtoActivity, 10) })
                }
                box.addView(row)
            }
            if (shown.size > mediaShown) box.addView(Lcd.row(this, p, t("Show more"), ">") { mediaShown += 30; render() })
            add(box)
        }
    }

    /** Android's own picker: Liliput sees only what is picked, so it needs no permission. */
    @Suppress("DEPRECATION")
    private fun pickMedia(photos: Boolean) {
        val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        if (photos) pick.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
        runCatching { startActivityForResult(pick, PICK_MEDIA) }.onFailure { toast(t("No app to pick files with")) }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_MEDIA || resultCode != RESULT_OK) return
        val clip = data?.clipData
        val uris = if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } else listOfNotNull(data?.data)
        val id = OrtoKey.id(this) ?: return
        if (uris.isEmpty() || upload != null) return
        if (tab != "Files") tab = "Photos"; error = null // the screen may have been recreated behind the picker
        val u = Upload(id, uris)
        upload = u
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        say(t("Reading Orto…"))
        engine.call("ortoList", JSONArray().put(id).put("files")) { r -> // what is there already is not sent twice
            if (isDestroyed) return@call
            r.onSuccess { media = JSONArray(it); mediaRefreshed = true; nextUpload(u) }
                .onFailure { u.failed += OrtoKey.failed(this, it.message); endUpload(u) }
        }
    }

    private fun nextUpload(u: Upload) {
        if (u.stopped || u.at >= u.uris.size) return endUpload(u)
        val uri = u.uris[u.at]
        say(t("Preparing {0} of {1}…", u.at + 1, u.uris.size))
        Thread { // a photo kept in the cloud is downloaded here
            val file = runCatching { describe(uri) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                val f = file.getOrNull()
                when {
                    u.stopped -> endUpload(u)
                    f == null -> { u.failed += t("Cannot read file {0}", u.at + 1); u.at++; nextUpload(u) }
                    media!!.objects().any { it.optString("name") == f.getString("name") && it.optLong("size") == f.getLong("size") } -> {
                        u.already++; u.at++; nextUpload(u)
                    }
                    else -> send(u, uri, f)
                }
            }
        }.start()
    }

    private fun send(u: Upload, uri: Uri, f: JSONObject) {
        val path = LiliputEngine.shareFile(uri)
        val at = u.at
        val name = f.getString("name")
        fun progress(done: Double) = say(t("{0} of {1}: {2}, {3}%", at + 1, u.uris.size, name.take(24), (done * 100).toInt()))
        progress(0.0)
        pollProgress({ upload === u && u.at == at }, { if (!u.stopped) progress(it) })
        engine.call("ortoUpload", JSONArray().put(u.id).put(f.put("url", path))) { r ->
            LiliputEngine.unshareFile(path)
            if (isDestroyed) return@call
            u.at++
            r.onSuccess { media!!.put(JSONObject(it)); u.sent++; nextUpload(u) }.onFailure { e ->
                val big = Regex("Too big: (\\d+) MB.*").matchEntire(e.message.orEmpty())
                when {
                    u.stopped -> endUpload(u)
                    big != null -> { u.failed += t("{0} is too big: {1} MB at most", name, big.groupValues[1]); nextUpload(u) }
                    // the server or the node: the other files would fail too
                    else -> { u.failed += name + ": " + OrtoKey.failed(this, e.message); endUpload(u) }
                }
            }
        }
    }

    private fun pollProgress(active: () -> Boolean, show: (Double) -> Unit) {
        root.postDelayed({
            if (!isDestroyed && active()) engine.call("ortoTransferProgress", JSONArray()) { r ->
                if (!isDestroyed && active()) {
                    r.onSuccess { show(it.toDoubleOrNull() ?: 0.0) }
                    pollProgress(active, show)
                }
            }
        }, 1000)
    }

    private fun stopTransfer() {
        upload?.stopped = true
        saving?.stopped = true
        say(t("Stopping…"))
        engine.call("ortoTransferStop", JSONArray()) {}
    }

    /** A file of Orto being written on the phone: hidden there until it is whole. */
    private class Saving(val uri: Uri, val path: String) { var stopped = false }

    private fun discard(s: Saving) {
        LiliputEngine.closeOutput(s.path)
        runCatching { contentResolver.delete(s.uri, null, null) }
    }

    private fun thumb(f: JSONObject): android.graphics.Bitmap? = f.optString("thumb").takeIf { it.startsWith("data:image/") }?.let {
        runCatching {
            val b = android.util.Base64.decode(it.substringAfter(','), android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.size)
        }.getOrNull()
    }

    /** The file's type; Orto leaves it out when the browser did not know it. */
    private fun typeOf(f: JSONObject) = f.optString("type").ifEmpty {
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.optString("name").substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
    }

    /** Opens a file of Orto, from the phone if it was saved before, or saves it first. */
    private fun openMedia(id: JSONObject, f: JSONObject) {
        // shortcut: Android 10 and later, where saving in the gallery and in Downloads needs no permission; ask for storage access to go lower
        if (android.os.Build.VERSION.SDK_INT < 29) return toast(t("Saving on the phone needs Android 10 or later"))
        val (place, folder) = when (typeOf(f).substringBefore('/')) {
            "image" -> android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/Orto"
            "video" -> android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/Orto"
            else -> android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI to "Download/Orto"
        }
        val name = f.optString("name")
        val size = f.optLong("size")
        val saved = runCatching { // Liliput sees only the files it saved itself
            contentResolver.query(place, arrayOf("_id"), "_display_name = ? AND _size = ?", arrayOf(name, size.toString()), null)
                ?.use { if (it.moveToFirst()) android.content.ContentUris.withAppendedId(place, it.getLong(0)) else null }
        }.getOrNull()
        if (saved != null) return view(saved, typeOf(f))
        AlertDialog.Builder(this).setTitle(name)
            .setMessage(t("Save it on the phone, in {0}? {1}", folder, android.text.format.Formatter.formatShortFileSize(this, size)))
            .setPositiveButton(t("Save")) { _, _ -> saveMedia(id, f, place, folder) }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun saveMedia(id: JSONObject, f: JSONObject, place: Uri, folder: String) {
        if (busy != null) return toast(t("Reading Orto…"))
        val name = f.optString("name")
        val s = runCatching {
            val uri = contentResolver.insert(place, android.content.ContentValues().apply {
                put("_display_name", name); put("mime_type", typeOf(f)); put("relative_path", folder); put("is_pending", 1)
            })!!
            runCatching { Saving(uri, LiliputEngine.openOutput(contentResolver.openOutputStream(uri)!!)) }
                .onFailure { contentResolver.delete(uri, null, null) }.getOrThrow()
        }.getOrElse { error = t("Cannot save {0} on the phone", name); return render() }
        saving = s; error = null
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fun progress(done: Double) = say("${name.take(24)}, ${(done * 100).toInt()}%")
        progress(0.0)
        pollProgress({ saving === s }, { if (!s.stopped) progress(it) })
        // the thumbnail is not needed to download, and is most of the entry
        engine.call("ortoDownload", JSONArray().put(id).put(JSONObject(f.toString()).apply { remove("thumb") }).put(s.path)) { r ->
            if (isDestroyed) return@call
            saving = null; busy = null
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val whole = r.isSuccess && LiliputEngine.closeOutput(s.path) &&
                runCatching { contentResolver.update(s.uri, android.content.ContentValues().apply { put("is_pending", 0) }, null, null) == 1 }.getOrDefault(false)
            if (whole) { toast(t("Saved in {0}", folder)); view(s.uri, typeOf(f)) }
            else {
                discard(s)
                if (!s.stopped) error = r.exceptionOrNull()?.let { name + ": " + OrtoKey.failed(this, it.message) } ?: t("Cannot save {0} on the phone", name)
            }
            render()
        }
    }

    private fun view(uri: Uri, type: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { toast(t("No app can open this kind of file")) }
    }

    private fun endUpload(u: Upload) {
        upload = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        busy = null
        error = u.failed.takeIf { it.isNotEmpty() }?.joinToString("\n")
        toast(t("{0} of {1} uploaded", u.sent, u.uris.size) + if (u.already > 0) ", " + t("{0} already in Orto", u.already) else "")
        render()
    }

    private fun transferScreen() {
        transferLine = Lcd.text(this, busy.orEmpty(), 15f, p.dim).also(::add)
        add(Lcd.wrapped(this, t("Keep this screen open until it is done."), p.fg))
        add(Lcd.keyRow(this, p, listOf(t("Stop")), 15f) { stopTransfer() })
    }

    /** The transfer's status line, changed in place: a redraw every second would swallow taps on Stop. */
    private fun say(s: String) {
        val line = transferLine
        busy = s
        if (line?.parent === root) line.setText(s) else render()
    }

    /** What Orto's index keeps of a file: name, type, exact size and, for a photo, Orto's 256 px thumbnail. Reads the file: not on the main thread. */
    private fun describe(uri: Uri): JSONObject {
        val type = contentResolver.getType(uri).orEmpty()
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: (uri.lastPathSegment.orEmpty().substringAfterLast('/') + "." + (android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "bin"))
        val size = contentResolver.openAssetFileDescriptor(uri, "r")!!.use { it.length }.takeIf { it >= 0 }
            ?: contentResolver.openInputStream(uri)!!.use { s ->
                val buf = ByteArray(1 shl 16)
                generateSequence { s.read(buf).takeIf { it >= 0 } }.sumOf { it.toLong() }
            }
        // shortcut: no thumbnail before Android 10, Orto shows an icon in its place; decode it by hand if someone needs it
        val thumb = if (type.startsWith("image/") && android.os.Build.VERSION.SDK_INT >= 29) runCatching {
            val b = contentResolver.loadThumbnail(uri, android.util.Size(256, 256), null)
            val k = minOf(1f, 256f / maxOf(b.width, b.height))
            val small = android.graphics.Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
            val out = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, out)
            "data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }.getOrNull() else null
        return JSONObject().put("name", name).put("type", type).put("size", size).put("thumb", thumb)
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
        if (tab == "Blog") {
            postsRefreshed = true
            val label = if (posts == null) t("Opening your Orto blog…") else t("Reading Orto…")
            ask(label, "ortoListPosts", JSONArray().put(id)) {
                posts = JSONArray(it).also { pList -> OrtoKey.savePosts(this, pList) }
            }
            return
        }
        val coll = when (tab) { "Notes" -> "vault"; "Photos", "Files" -> "files"; else -> "calendar" }
        when (coll) { "vault" -> notesRefreshed = true; "files" -> mediaRefreshed = true; else -> eventsRefreshed = true }
        val label = if (notes == null && events == null && media == null) t("Opening your Orto vault… (the first time takes a few seconds)") else t("Reading Orto…")
        ask(label, "ortoList", JSONArray().put(id).put(coll)) {
            when (coll) {
                "vault" -> notes = JSONArray(it).also { n -> OrtoKey.saveNotes(this, n) }
                "files" -> media = JSONArray(it)
                else -> events = JSONArray(it).also { e -> OrtoKey.saveEvents(this, e) }
            }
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
        error = if (serverForm) e.message else OrtoKey.failed(this, e.message)
        render()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            upload != null || saving != null -> AlertDialog.Builder(this).setMessage(t("Stop the transfer?"))
                .setPositiveButton(t("Stop")) { _, _ -> stopTransfer() }
                .setNegativeButton(t("Cancel"), null).show()
            editing != null -> close()
            tab == "Blog" && readingPost != null -> { readingPost = null; render() }
            tab == "Blog" && readingBlog != null -> { readingBlog = null; render() }
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (upload != null || saving != null) {
            upload?.stopped = true
            engine.call("ortoTransferStop", JSONArray()) {}
            saving?.let(::discard)
        }
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    companion object {
        private const val PICK_MEDIA = 1
        const val ORTO = "9eBjDkH6ZXA6ehUyWBBjT6Xg4tQE4ALZjSsgXERds4yZ" // Orto's web contract on Freenet
    }
}
