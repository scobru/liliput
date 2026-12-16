package com.vibe.retralauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs engine/radica.js (bundled as assets/radica-engine.js) in a WebView that is never shown. Its base URL is the
 * Freenet node, so the engine's WebSocket to the node is same-origin, and the screen itself stays native.
 */
class RadicaEngine(private val activity: Activity, node: String) {
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashMap<Int, (Result<String>) -> Unit>()
    private val queued = mutableListOf<String>()
    private var nextId = 0
    private var ready = false

    private inner class Bridge {
        @JavascriptInterface
        fun done(id: Int, json: String, err: String) = main.post {
            pending.remove(id)?.invoke(if (err.isEmpty()) Result.success(json) else Result.failure(Exception(err)))
        }
    }

    // The only page this WebView loads is the one below: it exposes the bridge to our own script and nothing else.
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private val web = WebView(activity).apply {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        addJavascriptInterface(Bridge(), "LiliputBridge")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (request.url.path == ENGINE_PATH)
                    WebResourceResponse("application/javascript", "utf-8", activity.assets.open("radica-engine.js"))
                else null

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                queued.forEach { view.evaluateJavascript(it, null) }
                queued.clear()
            }
        }
        loadDataWithBaseURL("http://$node/", "<!doctype html><script src=\"$ENGINE_PATH\"></script>", "text/html", "utf-8", null)
    }

    /** The feed JSON of [owner] ("null" when never published), on the main thread. */
    fun feed(owner: String, done: (Result<String>) -> Unit) {
        val id = ++nextId
        pending[id] = done
        val js = "LiliputEngine.feed($id, ${JSONObject.quote(owner)})"
        if (ready) web.evaluateJavascript(js, null) else queued += js
    }

    fun destroy() {
        pending.clear()
        web.destroy()
    }

    companion object {
        private const val ENGINE_PATH = "/liliput-engine/radica.js"
    }
}

/** Radica reader: a persona's profile and posts, and the people they follow, read from Freenet. Text only. */
class RadicaActivity : LcdScreen() {
    override val screenTitle = "Radica"
    private val prefs by lazy { getSharedPreferences("radica", MODE_PRIVATE) }
    private val engineLazy = lazy {
        RadicaEngine(this, getSharedPreferences("freenet", MODE_PRIVATE).getString("node", FreenetMath.DEFAULT_NODE)!!)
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
        val field = Lcd.input(this, p, "Radica key or profile link")
        box.addView(field)
        box.addView(Lcd.keyRow(this, p, listOf("Open"), 15f) {
            val key = RadicaMath.ownerKey(field.text.toString())
            if (key == null) Toast.makeText(this, "Paste a 64-character Radica key", Toast.LENGTH_SHORT).show() else open(key)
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

    private fun fetch(key: String) {
        loading += key
        errors.remove(key)
        engine.feed(key) { r ->
            loading -= key
            if (isDestroyed) return@feed
            r.onSuccess { feeds[key] = if (it == "null") null else JSONObject(it) }
                .onFailure { errors[key] = "Could not read the feed: ${it.message}. Is the Freenet node running?" }
            if (stack.lastOrNull() == key) render()
        }
        if (stack.lastOrNull() == key) render()
    }

    /** Multi-line text in the LCD font (LcdTextView is one line only). */
    private fun wrapped(value: String, color: Int) = TextView(this).apply {
        text = value
        typeface = LcdTextView.font(this@RadicaActivity)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTextColor(color)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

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
