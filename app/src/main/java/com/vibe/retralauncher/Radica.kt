package com.vibe.retralauncher

import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Radica: the global feed, personas' profiles and posts and the people they follow, read from Freenet; posting
 * thoughts with the Messages number. Text only.
 */
class RadicaActivity : LcdScreen() {
    override val screenTitle = "Radica"
    override val needsNode = true
    private val prefs by lazy { getSharedPreferences("radica", MODE_PRIVATE) }
    private val engineLazy = lazy {
        LiliputEngine(this)
    }
    private val engine by engineLazy
    private val stack = mutableListOf<String>() // personas opened, the one shown last
    private val feeds = HashMap<String, JSONObject?>() // null: never published
    private val errors = HashMap<String, String>()
    private val loading = HashSet<String>()
    private var showFollowing = false
    private var global: JSONArray? = null // newest posts of people seen on Radica
    private var globalNote: String? = null // loading or error line for the global feed
    private var posting = false
    private var draft: android.widget.EditText? = null

    override fun build() {
        val key = stack.lastOrNull() ?: return home()
        when {
            key in errors -> {
                add(wrapped(errors.getValue(key), p.dim))
                add(Lcd.keyRow(this, p, listOf(t("Retry"), t("Open Freenet")), 15f) {
                    if (it == t("Retry")) fetch(key) else startActivity(android.content.Intent(this, FreenetActivity::class.java))
                })
            }
            key in loading || !feeds.containsKey(key) -> add(Lcd.text(this, t("Loading from Freenet…"), 16f, p.dim))
            else -> feeds[key]?.let { persona(key, it) } ?: add(wrapped(t("{0} has not published on Freenet yet.", RadicaMath.short(key)), p.dim))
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
                MessagesKey.number(this)?.let { me -> feeds.remove(me) } // read again when opened
                global = (global ?: JSONArray()).let { g ->
                    JSONArray().put(JSONObject().put("id", post.getString("id")).put("author", post.getString("author"))
                        .put("caption", post.getString("caption")).put("timestamp", post.getLong("timestamp"))).also { n ->
                        for (i in 0 until g.length()) n.put(g.get(i))
                    }
                }
                Toast.makeText(this, t("Posted on Radica"), Toast.LENGTH_SHORT).show()
            }.onFailure { Toast.makeText(this, t("Could not post: {0}", it.message), Toast.LENGTH_LONG).show() }
            render()
        }
    }

    private fun globalBox() {
        val box = Lcd.box(this, p, t("Global"))
        val posts = global
        if (posts == null && globalNote == null) root.post { if (global == null && globalNote == null) loadGlobal() } // not inside this render
        globalNote?.let { box.addView(wrapped(it, p.dim)) }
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
        globalNote = t("Reading who is on Radica, then their posts…"); render()
        val extra = JSONArray()
        MessagesKey.number(this)?.let { extra.put(it) }
        val people = people()
        for (i in 0 until people.length()) extra.put(people.getJSONObject(i).getString("key"))
        engine.call("globalFeed", JSONArray().put(extra)) { r ->
            if (isDestroyed) return@call
            r.onSuccess { global = JSONArray(it); globalNote = null }
                .onFailure { globalNote = t("Could not read the global feed: {0}. Is the Freenet node running?", it.message) }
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
        val reloadLbl = t("Reload")
        val followsLbl = t("Follows {0}", following.length())
        head.addView(Lcd.keyRow(this, p, listOf(if (saved >= 0) t("Forget") else t("Save"), reloadLbl, followsLbl), 14f) {
            when (it) {
                reloadLbl -> fetch(key)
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
        if (feeds.containsKey(key) || key in loading) render() else fetch(key)
    }

    /** Looks an @handle up in Radica's shared handles log, then opens its owner. */
    private fun resolve(handle: String) {
        Toast.makeText(this, t("Looking up {0}…", handle), Toast.LENGTH_SHORT).show()
        engine.call("resolveHandle", JSONArray().put(handle)) { r ->
            if (isDestroyed) return@call
            r.onSuccess {
                val key = JSONArray("[$it]").optString(0)
                if (key.length == 64) open(key) else Toast.makeText(this, t("No one has {0} on Radica", handle), Toast.LENGTH_LONG).show()
            }.onFailure { Toast.makeText(this, "${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun fetch(key: String) {
        loading += key
        errors.remove(key)
        engine.call("feed", JSONArray().put(key)) { r ->
            loading -= key
            if (isDestroyed) return@call
            r.onSuccess { feeds[key] = if (it == "null") null else JSONObject(it) }
                .onFailure { errors[key] = t("Could not read the feed: {0}. Is the Freenet node running?", it.message) }
            if (stack.lastOrNull() == key) render()
        }
        if (stack.lastOrNull() == key) render()
    }

    private fun wrapped(value: String, color: Int) = Lcd.wrapped(this, value, color)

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
        if (engineLazy.isInitialized()) engine.destroy()
        super.onDestroy()
    }
}
