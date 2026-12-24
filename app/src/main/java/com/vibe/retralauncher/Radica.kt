package com.vibe.retralauncher

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local persistent cache for Radica's global feed, persona feeds, and resolved @handles.
 * Stored in no-backup storage so it survives closing the app without bloating Liliput backups.
 */
object RadicaCache {
    private const val VERSION = 2
    private var mem: JSONObject? = null
    private fun file(c: Context) = File(c.noBackupFilesDir, "radica_cache.json")

    @Synchronized private fun root(c: Context): JSONObject {
        mem?.let { return it }
        // what an older Liliput saved is not in today's format (cards.js): start again
        val loaded = runCatching { JSONObject(file(c).readText()) }.getOrNull()?.takeIf { it.optInt("v") == VERSION } ?: JSONObject().put("v", VERSION)
        mem = loaded
        return loaded
    }

    @Synchronized private fun persist(c: Context, obj: JSONObject) {
        mem = obj
        val f = file(c)
        val tmp = File(f.path + ".tmp")
        runCatching {
            tmp.writeText(obj.toString())
            if (!tmp.renameTo(f)) f.writeText(obj.toString())
        }
    }

    @Synchronized fun loadGlobal(c: Context): Pair<JSONArray?, Long> {
        val r = root(c)
        val arr = r.optJSONArray("global") ?: return null to 0L
        return JSONArray(arr.toString()) to r.optLong("globalAt", 0L)
    }

    @Synchronized fun saveGlobal(c: Context, posts: JSONArray, now: Long = System.currentTimeMillis()) {
        val r = root(c)
        val trimmed = JSONArray()
        for (i in 0 until minOf(posts.length(), RadicaCacheMath.MAX_GLOBAL_POSTS)) {
            trimmed.put(posts.get(i))
        }
        r.put("global", trimmed).put("globalAt", now)
        persist(c, r)
    }

    /** Returns Triple(hasEntry, feedOrNull, savedAt). */
    @Synchronized fun loadFeed(c: Context, key: String): Triple<Boolean, JSONObject?, Long> {
        val entry = root(c).optJSONObject("feeds")?.optJSONObject(key) ?: return Triple(false, null, 0L)
        val at = entry.optLong("at", 0L)
        if (entry.optBoolean("nullFeed")) return Triple(true, null, at)
        val feed = entry.optJSONObject("feed") ?: return Triple(false, null, 0L)
        return Triple(true, JSONObject(feed.toString()), at)
    }

    @Synchronized fun saveFeed(c: Context, key: String, feed: JSONObject?, now: Long = System.currentTimeMillis()) {
        val r = root(c)
        val feeds = r.optJSONObject("feeds") ?: JSONObject().also { r.put("feeds", it) }
        val entry = JSONObject().put("at", now)
        if (feed == null) entry.put("nullFeed", true) else entry.put("nullFeed", false).put("feed", feed)
        feeds.put(key, entry)
        if (feeds.length() > RadicaCacheMath.MAX_CACHED_FEEDS) {
            val times = HashMap<String, Long>(feeds.length())
            val it = feeds.keys()
            while (it.hasNext()) {
                val k = it.next()
                times[k] = feeds.optJSONObject(k)?.optLong("at", 0L) ?: 0L
            }
            RadicaCacheMath.pruneFeedKeys(times).forEach { feeds.remove(it) }
        }
        persist(c, r)
    }

    @Synchronized fun invalidateFeed(c: Context, key: String) {
        val r = root(c)
        if (r.optJSONObject("feeds")?.remove(key) != null) persist(c, r)
    }

    @Synchronized fun loadHandle(c: Context, handle: String): Pair<String?, Long> {
        val norm = handle.trim().removePrefix("@").lowercase()
        val entry = root(c).optJSONObject("handles")?.optJSONObject(norm) ?: return null to 0L
        val key = entry.optString("key").takeIf { it.length == 64 } ?: return null to 0L
        return key to entry.optLong("at", 0L)
    }

    @Synchronized fun saveHandle(c: Context, handle: String, key: String, now: Long = System.currentTimeMillis()) {
        val norm = handle.trim().removePrefix("@").lowercase()
        if (norm.isEmpty() || key.length != 64) return
        val r = root(c)
        val handles = r.optJSONObject("handles") ?: JSONObject().also { r.put("handles", it) }
        handles.put(norm, JSONObject().put("key", key).put("at", now))
        persist(c, r)
    }
}

/** Pictures of Radica posts, by the name engine/cards.js gives them: in memory, then in the phone's cache folder, then from Freenet. */
object RadicaMedia {
    private const val MAX_FILES = 200
    private val memory = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val disk = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun cached(ref: String): Bitmap? = memory.get(ref)

    private fun file(c: Context, ref: String) = File(File(c.cacheDir, "radica").apply { mkdirs() }, RadicaMath.fileName(ref))

    /** The picture kept on this phone, or null. [done] runs on the main thread. */
    fun load(c: Context, ref: String, done: (Bitmap?) -> Unit) = work(ref, done) {
        file(c, ref).takeIf { it.exists() }?.let { it.setLastModified(System.currentTimeMillis()); decode(c, it.readBytes()) }
    }

    /** Keeps and decodes what Freenet answered. */
    fun keep(c: Context, ref: String, base64: String, done: (Bitmap?) -> Unit) = work(ref, done) {
        val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
        decode(c, bytes)?.also {
            runCatching {
                file(c, ref).writeBytes(bytes)
                file(c, ref).parentFile?.listFiles()?.sortedByDescending { f -> f.lastModified() }?.drop(MAX_FILES)?.forEach { f -> f.delete() }
            }
        }
    }

    private fun work(ref: String, done: (Bitmap?) -> Unit, get: () -> Bitmap?) {
        disk.execute {
            val b = try { get() } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }
            main.post { b?.let { memory.put(ref, it) }; done(b) }
        }
    }

    private fun decode(c: Context, bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = RadicaMath.sample(o.outWidth, o.outHeight, c.resources.displayMetrics.widthPixels)
        })
    }
}

/**
 * Radica: the global feed, personas with their posts and the people they follow, a post with its comments, read from
 * Freenet; thoughts, likes and comments with the Messages number. A local cache opens it at once.
 */
class RadicaActivity : LcdScreen() {
    override val screenTitle = "Radica"
    override val needsNode = false
    private val prefs by lazy { getSharedPreferences("radica", MODE_PRIVATE) }
    private val engineLazy = lazy {
        LiliputEngine.acquire(this)
    }
    private val engine by engineLazy
    private val stack = mutableListOf<String>() // what is open over the feed, shown last: a persona's key, or a post ("<author>/<id>")
    private val marks = mutableListOf<Pair<Int, Int>>() // scroll and posts shown under each of them, for Back
    private var shown = PAGE // posts drawn so far in the list on screen
    private val feeds = HashMap<String, JSONObject?>() // null: never published
    private val feedAt = HashMap<String, Long>()
    private val threads = HashMap<String, JSONObject?>() // open posts with their comments; null: the post is gone
    private val errors = HashMap<String, String>()
    private val loading = HashSet<String>()
    private var showFollowing = false
    private var panel: String? = null // "write" or "people", open over the feed
    private var global: JSONArray? = null // newest posts of people seen on Radica
    private var globalAt: Long = 0L
    private var globalLoading = false
    private var globalNote: String? = null // loading or error line for the global feed
    private var nodeOnline: Boolean? = null
    private var sending = false // a post or a comment
    private var draft: android.widget.EditText? = null
    private var draftFor = "" // the post being commented on, empty for a new post
    private val liking = HashSet<String>()
    private val revealed = HashSet<String>() // sensitive posts opened with a tap
    private val slots = HashMap<String, MutableList<LinearLayout>>() // places on screen waiting for a picture
    private val asked = HashSet<String>() // pictures being fetched
    private val queue = ArrayDeque<String>()
    private var fetching = 0
    private val failed = HashSet<String>()
    private val appNames by lazy { // contract key -> dApp name, for links
        runCatching {
            val a = JSONObject(assets.open("apps.json").bufferedReader().use { it.readText() }).getJSONArray("apps")
            a.objects().filter { it.has("key") }.associate { it.optString("key") to it.optString("name") }
        }.getOrDefault(emptyMap())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (cachedGlobal, cachedAt) = RadicaCache.loadGlobal(this)
        global = cachedGlobal
        globalAt = cachedAt
    }

    override fun onResume() {
        if (FreenetNode.recentlyUp()) {
            nodeOnline = true
        } else {
            FreenetNode.probe(this) { up ->
                if (isDestroyed) return@probe
                val wasOffline = nodeOnline == false
                nodeOnline = up
                if (up && (wasOffline || stack.isEmpty() && (global == null || RadicaCacheMath.isStale(globalAt, System.currentTimeMillis())))) {
                    autoRefreshCurrent()
                }
                render()
            }
        }
        super.onResume()
    }

    private fun autoRefreshCurrent() {
        val key = stack.lastOrNull()
        if (key == null) {
            if (!globalLoading && (global == null || RadicaCacheMath.isStale(globalAt, System.currentTimeMillis()))) {
                loadGlobal()
            }
        } else if ('/' in key) {
            if (key !in loading && threads[key] == null) fetch(key, force = true)
        } else if (key !in loading && (!feeds.containsKey(key) || RadicaCacheMath.isStale(feedAt[key] ?: 0L, System.currentTimeMillis()))) {
            fetch(key, force = true)
        }
    }

    private fun nodeBanner() {
        if (nodeOnline != false) return
        val own = NodeService.available(this)
        val box = Lcd.box(this, p, t("Freenet node"))
        box.addView(Lcd.wrapped(this, t("{0} runs on Freenet, and the Freenet node ({1}) is ", t(screenTitle), FreenetNode.address(this)) +
            (if (NodeService.running) t("still starting. Wait a moment, then Retry.") else t("not running. ") +
                if (own) t("Start Liliput's node, then Retry.") else t("Start the node on your other computer, then Retry.")), p.dim, 14f))
        box.addView(Lcd.keyRow(this, p, if (own && !NodeService.running) listOf(t("Start node"), t("Retry")) else listOf(t("Retry")), 15f) { k ->
            if (k == t("Start node")) NodeService.start(this)
            nodeOnline = null
            FreenetNode.probe(this) { up ->
                if (!isDestroyed) {
                    nodeOnline = up
                    if (up) autoRefreshCurrent()
                    render()
                }
            }
            render()
        })
        add(box)
    }

    override fun headerRight() = if (globalLoading || stack.lastOrNull() in loading) t("Updating…") else ""

    override fun build() {
        slots.clear()
        nodeBanner()
        val key = stack.lastOrNull() ?: return home()
        if ('/' in key) return thread(key)
        when {
            feeds.containsKey(key) -> feeds[key]?.let { persona(key, it) } ?: add(wrapped(t("{0} has not published on Freenet yet.", RadicaMath.short(key)), p.dim))
            key in errors -> failure(key)
            else -> add(Lcd.text(this, t("Loading from Freenet…"), 16f, p.dim))
        }
    }

    private fun failure(key: String) {
        add(wrapped(errors.getValue(key), p.dim))
        add(Lcd.keyRow(this, p, listOf(t("Retry"), t("Open Freenet")), 15f) {
            if (it == t("Retry")) fetch(key, force = true) else startActivity(Intent(this, FreenetActivity::class.java))
        })
    }

    private fun home() {
        val write = t("Write"); val people = t("People")
        add(Lcd.keyRow(this, p, listOf(write, people, t("Refresh")), 15f) {
            when (it) {
                write -> { panel = if (panel == "write") null else "write"; render(); if (panel == "write") draft?.requestFocus() }
                people -> { panel = if (panel == "people") null else "people"; render() }
                else -> loadGlobal()
            }
        })
        when (panel) {
            "write" -> add(Lcd.box(this, p, null).apply { composer(this, "", t("What are you thinking?"), t("Post")) })
            "people" -> peoplePanel()
        }
        val posts = global
        val needsRefresh = (posts == null || RadicaCacheMath.isStale(globalAt, System.currentTimeMillis())) &&
            !globalLoading && globalNote == null && nodeOnline != false
        if (needsRefresh) root.post { if (!globalLoading && nodeOnline != false) loadGlobal() } // not inside this render
        globalNote?.let { add(wrapped(it, p.dim, 14f).apply { setPadding(0, dp(12), 0, 0) }) }
        if (posts != null) postList(posts, t("No posts found yet."))
    }

    private fun peoplePanel() {
        val box = Lcd.box(this, p, null)
        val people = people()
        for (o in people.objects()) box.addView(Lcd.row(this, p, o.getString("name").take(26), ">") { open(o.getString("key")) })
        val field = Lcd.input(this, p, t("@handle, Radica key or profile link"))
        box.addView(field)
        box.addView(Lcd.keyRow(this, p, listOf(t("Open")), 15f) {
            val text = field.text.toString().trim()
            val key = RadicaMath.ownerKey(text)
            when {
                key != null -> open(key)
                text.isNotEmpty() -> resolve(text)
                else -> toast(t("Type an @handle or paste a Radica key"))
            }
        })
        box.addView(Lcd.row(this, p, t("Download Radica (APK)"), ">") { NativeApps.open(this, NativeApps.RADICA_APK) })
        add(box)
    }

    /** Where a post (no [target]) or a comment on [target] is written; what is being typed survives a redraw. */
    private fun composer(box: LinearLayout, target: String, hint: String, send: String) {
        val who = MessagesKey.who(this)
        if (who == null) {
            box.addView(wrapped(t("To post, make your number in Messages: it is your Radica identity too."), p.dim))
            box.addView(Lcd.keyRow(this, p, listOf(t("Open Messages")), 15f) { startActivity(Intent(this, MessagesActivity::class.java)) })
            return
        }
        val old = draft?.text?.toString().orEmpty().takeIf { draftFor == target }.orEmpty()
        val field = Lcd.input(this, p, hint, multiline = true).apply { minLines = 2; setText(old); setSelection(old.length) }
        draft = field
        draftFor = target
        box.addView(field)
        box.addView(Lcd.keyRow(this, p, listOf(if (sending) t("Sending…") else send), 15f) {
            val text = field.text.toString()
            if (!sending && text.isNotBlank()) { if (target.isEmpty()) publish(who, text) else comment(who, target, text) }
        })
    }

    private fun publish(who: JSONObject, text: String) {
        sending = true; render()
        engine.call("publish", JSONArray().put(who).put(text)) { r ->
            sending = false
            if (isDestroyed) return@call
            r.onSuccess {
                draft?.setText("")
                panel = null
                MessagesKey.number(this)?.let { me ->
                    feeds.remove(me)
                    feedAt.remove(me)
                    RadicaCache.invalidateFeed(this, me)
                }
                val updated = JSONArray().put(JSONObject(it)).also { n -> global?.objects()?.forEach(n::put) }
                global = updated
                globalAt = System.currentTimeMillis()
                RadicaCache.saveGlobal(this, updated, globalAt)
                toast(t("Posted on Radica"))
            }.onFailure { toast(t("Could not post: {0}", it.message)) }
            render()
        }
    }

    private fun comment(who: JSONObject, target: String, text: String) {
        sending = true; render()
        val (author, id) = target.split("/", limit = 2)
        engine.call("comment", JSONArray().put(who).put(author).put(id).put(text)) { r ->
            sending = false
            if (isDestroyed) return@call
            r.onSuccess {
                if (draftFor == target) draft?.setText("")
                threads[target]?.getJSONArray("comments")?.put(JSONObject(it))
                eachCard(target) { c -> c.put("comments", c.optInt("comments") + 1) }
                saveCards(author)
            }.onFailure { toast(t("Could not post: {0}", it.message)) }
            render()
        }
    }

    /** The heart changes at once, and goes back if Freenet does not take the like. */
    private fun like(card: JSONObject) {
        val who = MessagesKey.who(this) ?: return toast(t("To post, make your number in Messages: it is your Radica identity too."))
        val author = card.getString("author"); val id = card.getString("id"); val target = "$author/$id"
        if (!liking.add(target)) return
        val on = !card.optBoolean("liked"); val before = card.optInt("likes")
        fun show(liked: Boolean, likes: Int) { eachCard(target) { it.put("liked", liked).put("likes", likes) }; render() }
        show(on, maxOf(0, before + if (on) 1 else -1))
        engine.call("like", JSONArray().put(who).put(author).put(id).put(on)) { r ->
            liking -= target
            if (isDestroyed) return@call
            r.onSuccess {
                val now = JSONObject(it)
                show(now.optBoolean("liked"), now.optInt("likes"))
                saveCards(author)
            }.onFailure {
                show(!on, before)
                toast(t("Could not like: {0}", it.message))
            }
        }
    }

    /** Every copy of a post on this screen's lists. */
    private fun eachCard(target: String, change: (JSONObject) -> Unit) {
        val author = target.substringBefore('/')
        val all = global?.objects().orEmpty() + feeds[author]?.optJSONArray("posts")?.objects().orEmpty() + listOfNotNull(threads[target]?.optJSONObject("post"))
        all.filter { "${it.optString("author")}/${it.optString("id")}" == target }.forEach(change)
    }

    private fun saveCards(author: String) {
        global?.let { RadicaCache.saveGlobal(this, it, globalAt) }
        feeds[author]?.let { RadicaCache.saveFeed(this, author, it, feedAt[author] ?: 0L) }
    }

    private fun loadGlobal() {
        if (globalLoading) return
        globalLoading = true
        globalNote = if (global != null) null else t("Reading who is on Radica, then their posts…")
        render()
        val extra = JSONArray()
        val me = MessagesKey.number(this)
        me?.let { extra.put(it) }
        people().objects().forEach { extra.put(it.getString("key")) }
        engine.call("globalFeed", JSONArray().put(extra).put(me.orEmpty())) { r ->
            globalLoading = false
            if (isDestroyed) return@call
            r.onSuccess {
                val arr = JSONArray(it)
                val now = System.currentTimeMillis()
                global = arr
                globalAt = now
                globalNote = null
                failed.clear()
                RadicaCache.saveGlobal(this, arr, now)
            }.onFailure {
                globalNote = t("Could not read the global feed: {0}. Is the Freenet node running?", it.message)
            }
            if (stack.isEmpty()) render()
        }
    }

    private fun persona(key: String, feed: JSONObject) {
        val name = feed.optString("name").ifBlank { RadicaMath.short(key) }
        val saved = savedIndex(key)
        if (saved >= 0) rename(saved, name)
        val following = feed.optJSONArray("following") ?: JSONArray()

        val head = Lcd.box(this, p, RadicaMath.short(key))
        head.addView(Lcd.text(this, name.take(28), 20f, p.fg))
        feed.optString("bio").takeIf { it.isNotBlank() }?.let { head.addView(wrapped(it, p.fg, 15f)) }
        errors[key]?.let { head.addView(wrapped(it, p.dim, 13f)) }
        val reloadLbl = t("Reload")
        val followsLbl = t("Follows {0}", following.length())
        head.addView(Lcd.keyRow(this, p, listOf(if (saved >= 0) t("Forget") else t("Save"), reloadLbl, followsLbl), 14f) {
            when (it) {
                reloadLbl -> fetch(key, force = true)
                followsLbl -> { showFollowing = !showFollowing; render() }
                else -> if (saved >= 0) { people().apply { remove(saved) }.let(::savePeople); render() }
                else { savePeople(people().put(JSONObject().put("key", key).put("name", name))); render() }
            }
        })
        if (showFollowing) following.objects().forEach { f ->
            head.addView(Lcd.row(this, p, f.optString("name").take(26), ">") { open(f.getString("key")) })
        }
        add(head)
        postList(feed.optJSONArray("posts") ?: JSONArray(), t("No posts found yet."))
    }

    private fun postList(posts: JSONArray, none: String) {
        if (posts.length() == 0) return add(wrapped(none, p.dim).apply { setPadding(0, dp(12), 0, 0) })
        for (i in 0 until minOf(shown, posts.length())) add(postCard(posts.getJSONObject(i), full = false))
        if (posts.length() > shown) add(Lcd.keyRow(this, p, listOf(t("More")), 15f) { shown += PAGE; render() })
    }

    /** One post with all its text and pictures, then its comments. */
    private fun thread(target: String) {
        val open = threads[target]
        val card = open?.optJSONObject("post") ?: known(target)
        when {
            threads.containsKey(target) && open == null -> return add(wrapped(t("This post is no longer on Radica."), p.dim))
            card != null -> add(postCard(card, full = true))
            target !in errors -> return add(Lcd.text(this, t("Loading from Freenet…"), 16f, p.dim))
        }
        if (target in errors) failure(target)
        if (card == null) return
        val box = Lcd.box(this, p, null)
        composer(box, target, t("Write a comment"), t("Comment"))
        add(box)
        for (c in open?.optJSONArray("comments")?.objects().orEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), 0) }
            row.addView(byline(c))
            row.addView(richText(c.optJSONArray("text") ?: JSONArray(), 15f, full = true))
            c.optJSONArray("media")?.objects()?.forEach { row.addView(picture(it, full = true, video = null)) }
            add(row)
        }
    }

    /** The post as the lists already have it, while its comments load. */
    private fun known(target: String): JSONObject? { var hit: JSONObject? = null; eachCard(target) { hit = it }; return hit }

    private fun byline(c: JSONObject) = Lcd.row(this, p, "", ago(c.optLong("ts"))) { open(c.getString("author")) }.apply {
        setPadding(0, 0, 0, dp(4))
        (getChildAt(0) as LcdTextView).apply { setText(c.optString("name").take(24)); setSizeSp(15f); setFont(LcdTextView.interMedium(context)) }
        (getChildAt(1) as LcdTextView).setSizeSp(13f)
    }

    /** A post: who and when, the words (cut in a list), the pictures, likes and comments. A tap opens it whole. */
    private fun postCard(card: JSONObject, full: Boolean): View {
        val target = "${card.getString("author")}/${card.getString("id")}"
        val box = Lcd.box(this, p, null)
        box.setPadding(dp(16), dp(12), dp(16), dp(6))
        if (!full) box.setOnClickListener { open(target) }
        box.addView(byline(card))
        card.optString("date").takeIf { it.isNotEmpty() }?.let { box.addView(Lcd.text(this, t("Event: {0}", it), 14f, p.dim)) }
        if (card.optBoolean("nsfw") && target !in revealed) {
            box.addView(wrapped(t("Sensitive post, tap to show"), p.dim, 15f).apply {
                setTextIsSelectable(false)
                setPadding(0, dp(8), 0, dp(8))
                setOnClickListener { revealed += target; render() }
            })
        } else {
            val text = card.optJSONArray("text") ?: JSONArray()
            if (text.length() > 0) box.addView(richText(text, 16f, full).apply { if (!full) setOnClickListener { open(target) } })
            val media = card.optJSONArray("media")?.objects().orEmpty()
            val video = card.optString("video").takeIf { it.isNotEmpty() }
            (if (full) media else media.take(1)).forEach { m -> box.addView(picture(m, full, video) { if (!full) open(target) }) }
            if (!full && media.size > 1) box.addView(Lcd.text(this, t("+{0} pictures", media.size - 1), 13f, p.dim))
            card.optString("article").takeIf { it.isNotEmpty() }?.let { a -> box.addView(Lcd.row(this, p, t("Read the article"), ">") { onNode("Radica", a) }) }
        }
        val liked = card.optBoolean("liked")
        val foot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        foot.addView(count(if (liked) "heart_on" else "heart", card.optInt("likes"), if (liked) t("Unlike") else t("Like")) { like(card) })
        foot.addView(count("message", card.optInt("comments"), t("Comments")) { if (!full) open(target) else draft?.requestFocus() })
        box.addView(foot)
        return box
    }

    private fun count(glyph: String, n: Int, label: String, onTap: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(44); minimumWidth = dp(64)
        contentDescription = "$label, $n"
        addView(GlyphView(context).apply { set(Glyphs.of(glyph), if (glyph == "heart_on") p.accentText else p.dim) }, LinearLayout.LayoutParams(dp(18), dp(18)))
        if (n > 0) addView(Lcd.text(context, "$n", 14f, p.dim).apply {
            setPadding(dp(6), 0, 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        setOnClickListener { Sounds.key(context); onTap() }
    }

    /** The pieces engine/cards.js cut a text into: words, and links or people that open on a tap. */
    private fun richText(pieces: JSONArray, sp: Float, full: Boolean): TextView {
        val s = SpannableStringBuilder()
        for (i in 0 until pieces.length()) {
            val o = pieces.optJSONObject(i)
            if (o == null) { s.append(pieces.optString(i)); continue }
            val label = appNames[o.optString("app")]?.let { "$it ↗" }
                ?: if (o.has("by")) "↪ " + t("post by {0}", o.optString("by")) else o.optString("t")
            s.append(label, object : ClickableSpan() {
                override fun onClick(v: View) = follow(o)
                override fun updateDrawState(ds: TextPaint) { ds.color = p.accentText; ds.isUnderlineText = true }
            }, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return wrapped("", p.fg, sp).apply {
            setTextIsSelectable(full)
            text = s
            setPadding(0, dp(2), 0, dp(6))
            if (!full) { maxLines = LINES; ellipsize = TextUtils.TruncateAt.END }
            // LinkMovementMethod would scroll a cut text and take the taps that open the post
            @Suppress("ClickableViewAccessibility")
            setOnTouchListener { v, e ->
                val link = spanAt(v as TextView, e)
                if (link != null && e.action == MotionEvent.ACTION_UP) link.onClick(v)
                link != null
            }
        }
    }

    private fun spanAt(v: TextView, e: MotionEvent): ClickableSpan? {
        val l = v.layout ?: return null
        val x = e.x - v.totalPaddingLeft + v.scrollX; val y = e.y - v.totalPaddingTop + v.scrollY
        if (y < 0 || y > l.height) return null
        val line = l.getLineForVertical(y.toInt())
        if (x < l.getLineLeft(line) || x > l.getLineRight(line)) return null
        val at = l.getOffsetForHorizontal(line, x)
        return (v.text as? Spanned)?.getSpans(at, at, ClickableSpan::class.java)?.firstOrNull()
    }

    private fun follow(o: JSONObject) {
        val url = o.optString("u")
        when {
            o.has("p") -> open(o.getString("p"))
            o.has("post") -> open(o.getString("post"))
            url.startsWith("/") -> onNode(appNames[o.optString("app")] ?: "Freenet", url)
            else -> NativeApps.open(this, url)
        }
    }

    /** A page of the Freenet node, inside Liliput. */
    private fun onNode(name: String, path: String) = startActivity(WebApps.intent(this, name, "http://${FreenetNode.address(this)}$path"))

    /** A picture's place: the picture when it is here, else a line while it loads or to try again. [video]: where its video plays. */
    private fun picture(m: JSONObject, full: Boolean, video: String?, onTap: () -> Unit = {}): View {
        val slot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(4)); tag = full }
        val ref = m.optString("r")
        val isVideo = m.optBoolean("v") && video != null
        if (ref.isNotEmpty()) fill(slot, ref, if (isVideo) ({ onNode("Radica", video!!) }) else onTap)
        if (!isVideo) return slot
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(slot)
            addView(Lcd.row(context, p, "▶ " + t("Watch the video"), ">") { onNode("Radica", video!!) })
        }
    }

    private fun fill(slot: LinearLayout, ref: String, onTap: () -> Unit) {
        slot.setOnClickListener { if (ref in failed) { failed -= ref; render() } else onTap() }
        slots.getOrPut(ref) { mutableListOf() } += slot
        if (!show(slot, ref) && ref !in failed && asked.add(ref)) RadicaMedia.load(this, ref) { b ->
            if (isDestroyed) return@load
            if (b != null) arrived(ref, true) else { queue += ref; nextPicture() }
        }
    }

    private fun show(slot: LinearLayout, ref: String): Boolean {
        val b = RadicaMedia.cached(ref)
        slot.removeAllViews()
        if (b == null) {
            slot.addView(Lcd.text(this, if (ref in failed) t("Picture not found, tap to retry") else t("Loading picture…"), 13f, p.dim))
            return false
        }
        slot.addView(ImageView(this).apply {
            setImageBitmap(b)
            adjustViewBounds = true
            if (slot.tag != true) maxHeight = dp(320)
            contentDescription = t("Picture")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return true
    }

    /** Pictures are asked of the node a few at a time. */
    private fun nextPicture() {
        while (fetching < 3 && queue.isNotEmpty()) {
            val ref = queue.removeFirst()
            fetching++
            engine.call("media", JSONArray().put(ref)) { r ->
                fetching--
                if (isDestroyed) return@call
                r.onSuccess { RadicaMedia.keep(this, ref, it.trim('"')) { b -> if (!isDestroyed) arrived(ref, b != null) } }
                    .onFailure { arrived(ref, false) }
                nextPicture()
            }
        }
    }

    private fun arrived(ref: String, ok: Boolean) {
        asked -= ref
        if (ok) failed -= ref else failed += ref
        slots[ref]?.forEach { show(it, ref) }
    }

    private fun open(key: String) {
        if (stack.lastOrNull() == key) return
        marks += scroller.scrollY to shown
        stack += key
        shown = PAGE
        showFollowing = false
        if ('/' in key) { fetch(key, force = true); scroller.scrollTo(0, 0); return }
        if (!feeds.containsKey(key)) {
            val (hasEntry, cachedFeed, savedAt) = RadicaCache.loadFeed(this, key)
            if (hasEntry) {
                feeds[key] = cachedFeed
                feedAt[key] = savedAt
            }
        }
        val hasFeed = feeds.containsKey(key)
        val stale = RadicaCacheMath.isStale(feedAt[key] ?: 0L, System.currentTimeMillis())
        when {
            !hasFeed && key !in loading -> fetch(key, force = false)
            hasFeed && stale && key !in loading && nodeOnline != false -> fetch(key, force = true)
            else -> render()
        }
        scroller.scrollTo(0, 0)
    }

    /** Looks an @handle up in Radica's shared handles log (using short-TTL cache), then opens its owner. */
    private fun resolve(handle: String) {
        val (cachedKey, savedAt) = RadicaCache.loadHandle(this, handle)
        if (cachedKey != null && !RadicaCacheMath.isStale(savedAt, System.currentTimeMillis(), RadicaCacheMath.HANDLE_TTL_MS)) {
            open(cachedKey)
            return
        }
        Toast.makeText(this, t("Looking up {0}…", handle), Toast.LENGTH_SHORT).show()
        engine.call("resolveHandle", JSONArray().put(handle)) { r ->
            if (isDestroyed) return@call
            r.onSuccess {
                val key = JSONArray("[$it]").optString(0)
                if (key.length == 64) {
                    RadicaCache.saveHandle(this, handle, key)
                    open(key)
                } else Toast.makeText(this, t("No one has {0} on Radica", handle), Toast.LENGTH_LONG).show()
            }.onFailure { Toast.makeText(this, "${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    /** Reads a persona, or a post with its comments, from Freenet. */
    private fun fetch(key: String, force: Boolean = false) {
        if (key in loading) return render()
        loading += key
        errors.remove(key)
        val me = MessagesKey.number(this).orEmpty()
        val isPost = '/' in key
        val args = if (isPost) JSONArray().put(key.substringBefore('/')).put(key.substringAfter('/')).put(me) else JSONArray().put(key).put(force).put(me)
        engine.call(if (isPost) "post" else "persona", args) { r ->
            loading -= key
            if (isDestroyed) return@call
            r.onSuccess {
                val parsed = if (it == "null") null else JSONObject(it)
                if (isPost) threads[key] = parsed else {
                    val now = System.currentTimeMillis()
                    feeds[key] = parsed
                    feedAt[key] = now
                    RadicaCache.saveFeed(this, key, parsed, now)
                }
            }.onFailure { errors[key] = t("Could not read the feed: {0}. Is the Freenet node running?", it.message) }
            if (stack.lastOrNull() == key) render()
        }
        if (stack.lastOrNull() == key) render()
    }

    private val scroller get() = root.parent as ScrollView
    private fun dp(n: Int) = Lcd.dp(this, n)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun ago(ts: Long) = RadicaMath.ago(ts, System.currentTimeMillis(), t("now"), t("d"))
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    private fun wrapped(value: String, color: Int, sp: Float = 17f) = Lcd.wrapped(this, value, color, sp)

    private fun people(): JSONArray = runCatching { JSONArray(prefs.getString("people", "[]")) }.getOrDefault(JSONArray())
    private fun savePeople(a: JSONArray) = prefs.edit().putString("people", a.toString()).apply()
    private fun savedIndex(key: String): Int {
        val a = people()
        return (0 until a.length()).firstOrNull { a.getJSONObject(it).getString("key") == key } ?: -1
    }
    private fun rename(i: Int, name: String) {
        val a = people()
        if (a.getJSONObject(i).getString("name") != name) { a.getJSONObject(i).put("name", name); savePeople(a) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (stack.isEmpty()) return super.onBackPressed()
        stack.removeAt(stack.size - 1)
        val (y, count) = marks.removeAt(marks.size - 1)
        shown = count
        showFollowing = false
        render()
        root.post { scroller.scrollTo(0, y) }
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    private companion object {
        const val PAGE = 15 // posts drawn at a time
        const val LINES = 8 // of a post in a list
    }
}
