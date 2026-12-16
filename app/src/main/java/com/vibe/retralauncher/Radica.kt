package com.vibe.retralauncher

import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Radica reader: a persona's profile and posts, and the people they follow, read from Freenet. Text only. */
class RadicaActivity : LcdScreen() {
    override val screenTitle = "Radica"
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

    override fun build() {
        val key = stack.lastOrNull() ?: return home()
        when {
            key in errors -> {
                add(wrapped(errors.getValue(key), p.dim))
                add(Lcd.keyRow(this, p, listOf("Retry", "Open Freenet"), 15f) {
                    if (it == "Retry") fetch(key) else startActivity(android.content.Intent(this, FreenetActivity::class.java))
                })
            }
            key in loading || !feeds.containsKey(key) -> add(Lcd.text(this, "Loading from Freenet…", 16f, p.dim))
            else -> feeds[key]?.let { persona(key, it) } ?: add(wrapped("${RadicaMath.short(key)} has not published on Freenet yet.", p.dim))
        }
    }

    private fun home() {
        val box = Lcd.box(this, p, "Open a persona")
        val field = Lcd.input(this, p, "@handle, Radica key or profile link")
        box.addView(field)
        box.addView(Lcd.keyRow(this, p, listOf("Open"), 15f) {
            val text = field.text.toString().trim()
            val key = RadicaMath.ownerKey(text)
            when {
                key != null -> open(key)
                text.isNotEmpty() -> resolve(text)
                else -> Toast.makeText(this, "Type an @handle or paste a Radica key", Toast.LENGTH_SHORT).show()
            }
        })
        add(box)
        val people = people()
        val list = Lcd.box(this, p, "People")
        if (people.length() == 0) list.addView(wrapped("Open a persona and press Save to keep them here.", p.dim))
        for (i in 0 until people.length()) {
            val o = people.getJSONObject(i)
            list.addView(Lcd.row(this, p, o.getString("name").take(26), ">") { open(o.getString("key")) })
        }
        add(list)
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
        head.addView(Lcd.keyRow(this, p, listOf(if (saved >= 0) "Forget" else "Save", "Reload", "Follows ${following.length()}"), 14f) {
            when {
                it == "Reload" -> fetch(key)
                it.startsWith("Follows") -> { showFollowing = !showFollowing; render() }
                saved >= 0 -> { people().apply { remove(saved) }.let(::savePeople); render() }
                else -> { savePeople(people().put(JSONObject().put("key", key).put("name", name))); render() }
            }
        })
        add(head)

        if (showFollowing) {
            val box = Lcd.box(this, p, "Follows")
            for (i in 0 until following.length()) {
                val k = following.getString(i)
                val n = feeds[k]?.optJSONObject("profile")?.optString("display_name")?.takeIf { it.isNotBlank() } ?: RadicaMath.short(k)
                box.addView(Lcd.row(this, p, n.take(26), ">") { open(k) })
            }
            add(box)
        }

        val posts = feed.optJSONObject("posts") ?: JSONObject()
        val sorted = posts.keys().asSequence().mapNotNull { posts.optJSONObject(it) }.sortedByDescending { it.optLong("timestamp") }.toList()
        val box = Lcd.box(this, p, "${sorted.size} posts")
        for (post in sorted) {
            val meta = listOf(RadicaMath.date(post.optLong("timestamp")), post.optString("category"), post.optString("location"))
                .filter { it.isNotBlank() }.joinToString(" · ")
            box.addView(Lcd.text(this, meta, 13f, p.dim).apply { setPadding(0, Lcd.dp(this@RadicaActivity, 8), 0, 0) })
            val text = when {
                post.optBoolean("is_nsfw") -> "(sensitive post, hidden)"
                post.optString("caption").isBlank() -> "(media only)"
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
        Toast.makeText(this, "Looking up $handle…", Toast.LENGTH_SHORT).show()
        engine.call("resolveHandle", JSONArray().put(handle)) { r ->
            if (isDestroyed) return@call
            r.onSuccess {
                val key = JSONArray("[$it]").optString(0)
                if (key.length == 64) open(key) else Toast.makeText(this, "No one has $handle on Radica", Toast.LENGTH_LONG).show()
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
                .onFailure { errors[key] = "Could not read the feed: ${it.message}. Is the Freenet node running?" }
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
