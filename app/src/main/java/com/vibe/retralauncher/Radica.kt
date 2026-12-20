package com.vibe.retralauncher

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local persistent cache for Radica's global feed, persona feeds, and resolved @handles.
 * Stored in no-backup storage so it survives closing the app without bloating Liliput backups.
 */
object RadicaCache {
    private var mem: JSONObject? = null
    private fun file(c: Context) = File(c.noBackupFilesDir, "radica_cache.json")

    @Synchronized private fun root(c: Context): JSONObject {
        mem?.let { return it }
        val loaded = runCatching { JSONObject(file(c).readText()) }.getOrDefault(JSONObject())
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

/**
 * Radica: the global feed, personas' profiles and posts and the people they follow, read from Freenet; posting
 * thoughts with the Messages number. Text only, backed by a persistent local cache for instant opening.
 */
class RadicaActivity : LcdScreen() {
    override val screenTitle = "Radica"
    override val needsNode = false
    private val prefs by lazy { getSharedPreferences("radica", MODE_PRIVATE) }
    private val engineLazy = lazy {
        LiliputEngine.acquire(this)
    }
    private val engine by engineLazy
    private val stack = mutableListOf<String>() // personas opened, the one shown last
    private val feeds = HashMap<String, JSONObject?>() // null: never published
    private val feedAt = HashMap<String, Long>()
    private val errors = HashMap<String, String>()
    private val loading = HashSet<String>()
    private var showFollowing = false
    private var global: JSONArray? = null // newest posts of people seen on Radica
    private var globalAt: Long = 0L
    private var globalLoading = false
    private var globalNote: String? = null // loading or error line for the global feed
    private var nodeOnline: Boolean? = null
    private var posting = false
    private var draft: android.widget.EditText? = null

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

    override fun build() {
        nodeBanner()
        val key = stack.lastOrNull() ?: return home()
        when {
            feeds.containsKey(key) -> feeds[key]?.let { persona(key, it) } ?: add(wrapped(t("{0} has not published on Freenet yet.", RadicaMath.short(key)), p.dim))
            key in errors -> {
                add(wrapped(errors.getValue(key), p.dim))
                add(Lcd.keyRow(this, p, listOf(t("Retry"), t("Open Freenet")), 15f) {
                    if (it == t("Retry")) fetch(key, force = true) else startActivity(android.content.Intent(this, FreenetActivity::class.java))
                })
            }
            key in loading || !feeds.containsKey(key) -> add(Lcd.text(this, t("Loading from Freenet…"), 16f, p.dim))
        }
    }

    private fun home() {
        postBox()
        val box = Lcd.box(this, p, t("Open a persona"))
        val field = Lcd.input(this, p, t("@handle, Radica key or profile link"))
        box.addView(field)
        box.addView(Lcd.keyRow(this, p, listOf(t("Open")), 15f) {
            val text = field.text.toString().trim()
            val key = RadicaMath.ownerKey(text)
            when {
                key != null -> open(key)
                text.isNotEmpty() -> resolve(text)
                else -> Toast.makeText(this, t("Type an @handle or paste a Radica key"), Toast.LENGTH_SHORT).show()
            }
        })
        add(box)
        val people = people()
        val list = Lcd.box(this, p, t("People"))
        if (people.length() == 0) list.addView(wrapped(t("Open a persona and press Save to keep them here."), p.dim))
        for (i in 0 until people.length()) {
            val o = people.getJSONObject(i)
            list.addView(Lcd.row(this, p, o.getString("name").take(26), ">") { open(o.getString("key")) })
        }
        add(list)
        globalBox()
        add(Lcd.row(this, p, t("Download Radica (APK)"), ">") { NativeApps.open(this, NativeApps.RADICA_APK) })
    }

    private fun postBox() {
        val box = Lcd.box(this, p, t("Post"))
        val who = MessagesKey.who(this)
        if (who == null) {
            box.addView(wrapped(t("To post, make your number in Messages: it is your Radica identity too."), p.dim))
            box.addView(Lcd.keyRow(this, p, listOf(t("Open Messages")), 15f) { startActivity(android.content.Intent(this, MessagesActivity::class.java)) })
        } else {
            val old = draft?.text?.toString().orEmpty() // a redraw must not drop what is being typed
            val field = Lcd.input(this, p, t("What are you thinking?")).apply { setText(old) }
            draft = field
            box.addView(field)
            box.addView(Lcd.keyRow(this, p, listOf(if (posting) t("Posting…") else t("Post")), 15f) {
                val text = field.text.toString()
                if (!posting && text.isNotBlank()) publish(who, text)
            })
        }
        add(box)
    }

    private fun publish(who: JSONObject, text: String) {
        posting = true; render()
        engine.call("publish", JSONArray().put(who).put(text)) { r ->
            posting = false
            if (isDestroyed) return@call
            r.onSuccess {
                draft?.setText("")
                val post = JSONObject(it)
                MessagesKey.number(this)?.let { me ->
                    feeds.remove(me)
                    feedAt.remove(me)
                    RadicaCache.invalidateFeed(this, me)
                }
                val updated = (global ?: JSONArray()).let { g ->
                    JSONArray().put(JSONObject().put("id", post.getString("id")).put("author", post.getString("author"))
                        .put("caption", post.getString("caption")).put("timestamp", post.getLong("timestamp"))).also { n ->
                        for (i in 0 until g.length()) n.put(g.get(i))
                    }
                }
                global = updated
                globalAt = System.currentTimeMillis()
                RadicaCache.saveGlobal(this, updated, globalAt)
                Toast.makeText(this, t("Posted on Radica"), Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(this, t("Could not post: {0}", it.message), Toast.LENGTH_LONG).show() }
            render()
        }
    }

    private fun globalBox() {
        val box = Lcd.box(this, p, t("Global"))
        val posts = global
        val needsRefresh = (posts == null || RadicaCacheMath.isStale(globalAt, System.currentTimeMillis())) &&
            !globalLoading && globalNote == null && nodeOnline != false
        if (needsRefresh) root.post { if (!globalLoading && nodeOnline != false) loadGlobal() } // not inside this render
        globalNote?.let { box.addView(wrapped(it, p.dim, 14f)) }
        if (posts != null) {
            if (posts.length() == 0) box.addView(wrapped(t("No posts found yet."), p.dim))
            for (i in 0 until posts.length()) {
                val post = posts.getJSONObject(i)
                val author = post.getString("author")
                val name = post.optString("name").takeIf { it.isNotBlank() } ?: RadicaMath.short(author)
                val comments = post.optInt("comments").takeIf { it > 0 }?.let { t(" · {0} comments", it) } ?: ""
                box.addView(Lcd.text(this, "${name.take(24)} · ${RadicaMath.date(post.optLong("timestamp"))}$comments  >", 13f, p.dim).apply {
                    setPadding(0, Lcd.dp(this@RadicaActivity, 8), 0, 0)
                    setOnClickListener { open(author) }
                })
                box.addView(wrapped(post.optString("caption"), p.fg))
            }
        }
        box.addView(Lcd.keyRow(this, p, listOf(t("Refresh")), 15f) { loadGlobal() })
        add(box)
    }

    private fun loadGlobal() {
        if (globalLoading) return
        globalLoading = true
        globalNote = if (global != null) t("Updating…") else t("Reading who is on Radica, then their posts…")
        render()
        val extra = JSONArray()
        MessagesKey.number(this)?.let { extra.put(it) }
        val people = people()
        for (i in 0 until people.length()) extra.put(people.getJSONObject(i).getString("key"))
        engine.call("globalFeed", JSONArray().put(extra)) { r ->
            globalLoading = false
            if (isDestroyed) return@call
            r.onSuccess {
                val arr = JSONArray(it)
                val now = System.currentTimeMillis()
                global = arr
                globalAt = now
                globalNote = null
                RadicaCache.saveGlobal(this, arr, now)
            }.onFailure {
                globalNote = t("Could not read the global feed: {0}. Is the Freenet node running?", it.message)
            }
            if (stack.isEmpty()) render()
        }
    }

    private fun persona(key: String, feed: JSONObject) {
        val profile = feed.optJSONObject("profile")
        val name = profile?.optString("display_name")?.takeIf { it.isNotBlank() } ?: RadicaMath.short(key)
        val saved = savedIndex(key)
        if (saved >= 0) rename(saved, name)
        val following = feed.optJSONArray("following") ?: JSONArray()

        val head = Lcd.box(this, p, RadicaMath.short(key))
        head.addView(Lcd.text(this, name.take(28), 20f, p.fg))
        profile?.optString("bio")?.takeIf { it.isNotBlank() }?.let { head.addView(wrapped(it, p.fg)) }
        if (key in loading) head.addView(Lcd.text(this, t("Updating…"), 13f, p.dim))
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
        add(head)

        if (showFollowing) {
            val box = Lcd.box(this, p, t("Follows"))
            for (i in 0 until following.length()) {
                val k = following.getString(i)
                val n = feeds[k]?.optJSONObject("profile")?.optString("display_name")?.takeIf { it.isNotBlank() } ?: RadicaMath.short(k)
                box.addView(Lcd.row(this, p, n.take(26), ">") { open(k) })
            }
            add(box)
        }

        val posts = feed.optJSONObject("posts") ?: JSONObject()
        val sorted = posts.keys().asSequence().mapNotNull { posts.optJSONObject(it) }.sortedByDescending { it.optLong("timestamp") }.toList()
        val box = Lcd.box(this, p, t("{0} posts", sorted.size))
        for (post in sorted) {
            val meta = listOf(RadicaMath.date(post.optLong("timestamp")), post.optString("category"), post.optString("location"))
                .filter { it.isNotBlank() }.joinToString(" · ")
            box.addView(Lcd.text(this, meta, 13f, p.dim).apply { setPadding(0, Lcd.dp(this@RadicaActivity, 8), 0, 0) })
            val text = when {
                post.optBoolean("is_nsfw") -> t("(sensitive post, hidden)")
                post.optString("caption").isBlank() -> t("(media only)")
                else -> post.optString("caption")
            }
            box.addView(wrapped(text, p.fg))
        }
        add(box)
    }

    private fun open(key: String) {
        stack += key
        showFollowing = false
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
            hasFeed && stale && key !in loading && nodeOnline != false -> { render(); fetch(key, force = true) }
            else -> render()
        }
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

    private fun fetch(key: String, force: Boolean = false) {
        loading += key
        errors.remove(key)
        engine.call("feed", JSONArray().put(key).put(force)) { r ->
            loading -= key
            if (isDestroyed) return@call
            r.onSuccess {
                val parsed = if (it == "null") null else JSONObject(it)
                val now = System.currentTimeMillis()
                feeds[key] = parsed
                feedAt[key] = now
                RadicaCache.saveFeed(this, key, parsed, now)
            }.onFailure { errors[key] = t("Could not read the feed: {0}. Is the Freenet node running?", it.message) }
            if (stack.lastOrNull() == key) render()
        }
        if (stack.lastOrNull() == key) render()
    }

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
        if (stack.isNotEmpty()) { stack.removeAt(stack.size - 1); showFollowing = false; render() } else super.onBackPressed()
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }
}
