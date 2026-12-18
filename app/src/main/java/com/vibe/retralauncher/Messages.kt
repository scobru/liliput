package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where the Messages key (the Liliput "number") lives: its own preferences file, left out of every backup.
 * A key made here is just "secret". A Viso persona adds "read" (Radica's app key, for the encryption), "persona"
 * (the number, when it is not the secret's own public key) and "cert" (Viso's signature linking the two).
 */
object MessagesKey {
    const val PREFS = "liliput_key"
    private val FIELDS = listOf("sk" to "secret", "rk" to "read", "persona" to "persona")

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun secret(c: Context): String? = prefs(c).getString("secret", null)
    fun number(c: Context): String? = prefs(c).getString("public", null)

    /** The identity as the engine takes it: {sk, rk?, persona?, cert?}. */
    fun who(c: Context): JSONObject? {
        val p = prefs(c)
        if (p.getString("secret", null) == null) return null
        val o = JSONObject()
        FIELDS.forEach { (k, pref) -> p.getString(pref, null)?.let { o.put(k, it) } }
        p.getString("cert", null)?.let { o.put("cert", JSONObject(it)) }
        return o
    }

    fun save(c: Context, who: JSONObject, number: String): Boolean {
        val e = prefs(c).edit().clear().putString("public", number)
        FIELDS.forEach { (k, pref) -> who.optString(k).takeIf { it.isNotEmpty() }?.let { e.putString(pref, it) } }
        who.optJSONObject("cert")?.let { e.putString("cert", it.toString()) }
        return e.commit()
    }

    /** What "Copy key" hands out: the bare secret for a key made here, the whole identity for a Viso persona. */
    fun export(c: Context): String? = who(c)?.let { if (it.length() == 1) it.getString("sk") else it.toString() }
}

/**
 * Messages: Radica's encrypted direct messages, with this phone's own key as its number. Liliput and Radica
 * Messenger users can write to each other. Text only; new messages arrive when the screen opens or on Refresh.
 */
class MessagesActivity : LcdScreen() {
    private companion object { const val MIC = 7 }

    override val screenTitle = "Messages"
    override val needsNode = true
    private val engineLazy = lazy { LiliputEngine(this) }
    private val engine by engineLazy
    private var peer: String? = null // open conversation
    private var conversations: JSONArray? = null
    private val threads = HashMap<String, JSONArray>()
    private val names = HashMap<String, String>()
    private var busy: String? = null
    private var error: String? = null
    private var draft = ""
    private var field: android.widget.EditText? = null
    // calls (engine calls.js over RtcService), while this screen is open
    private val tick = android.os.Handler(android.os.Looper.getMainLooper())
    private val callPoll = object : Runnable {
        override fun run() { pollCall(); tick.postDelayed(this, 1000) }
    }
    private var calls = false
    private var call = JSONObject().put("state", "idle")
    private var callShown = ""
    private var afterMic: (() -> Unit)? = null
    private var ringtone: android.media.Ringtone? = null

    override fun headerRight() = MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: ""

    private var shown: String? = null // number the lists belong to

    override fun build() {
        val who = MessagesKey.who(this)
        val me = MessagesKey.number(this)
        if (me != shown) { shown = me; conversations = null; threads.clear(); peer = null } // changed in Identity
        if (who != null) callBox()
        when {
            who == null -> setup()
            peer != null -> thread(who, peer!!)
            else -> home(who)
        }
    }

    private fun setup() {
        val box = Lcd.box(this, p, "Your number")
        box.addView(Lcd.wrapped(this, "Messages needs a number: your identity on Freenet. Make one, import a key or use your " +
            "Viso persona in Settings, Identity.", p.fg))
        box.addView(Lcd.keyRow(this, p, listOf("Identity"), 15f) { startActivity(Intent(this, IdentityActivity::class.java)) })
        add(box)
    }

    private fun home(who: JSONObject) {
        val me = MessagesKey.number(this)!!
        val mine = Lcd.box(this, p, "Your number")
        mine.addView(Lcd.wrapped(this, me, p.dim, 14f))
        mine.addView(Lcd.keyRow(this, p, listOf("Share", "Identity"), 15f) {
            if (it == "Share") startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "My Liliput number (Radica key): $me"), "Share your number"))
            else startActivity(Intent(this, IdentityActivity::class.java))
        })
        add(mine)

        val write = Lcd.box(this, p, "New message")
        val to = Lcd.input(this, p, "Their number or Radica link")
        write.addView(to)
        write.addView(Lcd.keyRow(this, p, listOf("Write"), 15f) {
            val k = RadicaMath.ownerKey(to.text.toString())
            if (k == null) toast("Paste a 64-character number") else open(who, k)
        })
        add(write)

        val list = Lcd.box(this, p, "Conversations")
        val convs = conversations
        if (convs == null && busy == null && error == null) root.post { if (busy == null && conversations == null) refresh(who) } // not inside this render
        if (convs != null) {
            if (convs.length() == 0) list.addView(Lcd.wrapped(this, "No conversations yet.", p.dim))
            for (i in 0 until convs.length()) {
                val c = convs.getJSONObject(i)
                val k = c.getString("peer")
                c.optString("name").takeIf { it.isNotBlank() }?.let { names[k] = it }
                list.addView(Lcd.row(this, p, nameOf(k).take(24), RadicaMath.date(c.optLong("ts")).take(10) + " >") { open(who, k) })
            }
        }
        list.addView(Lcd.keyRow(this, p, listOf("Refresh"), 15f) { refresh(who) })
        add(list)

        status()
    }

    private fun thread(who: JSONObject, k: String) {
        field?.let { draft = it.text.toString() } // a redraw must not drop what is being typed
        val box = Lcd.box(this, p, nameOf(k))
        val msgs = threads[k]
        if (msgs == null && busy == null && error == null) root.post { if (busy == null && threads[k] == null) loadThread(who, k) } // not inside this render
        if (msgs != null) {
            if (msgs.length() == 0) box.addView(Lcd.wrapped(this, "No messages yet. Say hello.", p.dim))
            for (i in maxOf(0, msgs.length() - 50) until msgs.length()) {
                val m = msgs.getJSONObject(i)
                val from = if (m.optBoolean("mine")) "me" else nameOf(k)
                val edited = if (m.optBoolean("edited")) " · edited" else ""
                // The text is selectable, so its long press copies; the line above it opens the message's actions.
                box.addView(Lcd.text(this, "$from · ${RadicaMath.date(m.optLong("ts"))}$edited  ⋯", 12f, p.dim).apply {
                    setPadding(0, Lcd.dp(this@MessagesActivity, 8), 0, 0)
                    setOnClickListener { messageMenu(who, k, m) }
                })
                box.addView(Lcd.wrapped(this, m.optString("text"), p.fg))
            }
        }
        add(box)
        val input = Lcd.input(this, p, "Message").apply { setText(draft) }
        field = input
        add(input)
        if (calls) add(Lcd.keyRow(this, p, listOf("Call", "Video"), 15f) {
            val media = if (it == "Video") "video" else "audio"
            withPermissions(media) { engine.call("callStart", JSONArray().put(k).put(media)) { r -> r.onFailure { e -> toast("Call failed: ${e.message}") } } }
        })
        add(Lcd.keyRow(this, p, listOf("Send", "Refresh", "More"), 15f) {
            draft = input.text.toString()
            when (it) {
                "Refresh" -> loadThread(who, k)
                "More" -> conversationMenu(who, k)
                else -> if (draft.isNotBlank() && busy == null) send(who, k, draft)
            }
        })
        status()
    }

    override fun onResume() {
        super.onResume()
        startCalls()
    }

    /** Calls are on while this screen lives: the call node runs and the engine listens to the inbox. */
    private fun startCalls() {
        if (calls || !RtcService.available(this)) return
        val who = MessagesKey.who(this) ?: return
        calls = true
        RtcService.start(this)
        engine.call("callWatch", JSONArray().put(who).put(RtcService.URL).put(RtcService.token(this))) {}
        tick.post(callPoll)
        render()
    }

    private fun pollCall() = engine.call("callState", JSONArray()) { r ->
        if (isDestroyed) return@call
        val s = r.getOrNull()?.let { JSONObject(it) } ?: return@call
        val state = s.optString("state")
        if (state == "ended") toast(endedText(s.optString("peer"), s.optString("reason")))
        ring(state == "incoming")
        val key = state + s.optString("peer")
        if (key != callShown) {
            callShown = key
            call = if (state == "ended") JSONObject().put("state", "idle") else s
            render()
        }
    }

    private fun callBox() {
        val state = call.optString("state")
        if (state !in listOf("ringing", "incoming", "connecting", "connected")) return
        val name = nameOf(call.optString("peer"))
        val video = call.optString("media") == "video"
        val box = Lcd.box(this, p, if (video) "Video call" else "Call")
        box.addView(Lcd.wrapped(this, when (state) {
            "ringing" -> "Calling $name…"
            "incoming" -> "$name is calling" + if (video) " (video)" else ""
            "connecting" -> "Connecting to $name…"
            else -> "In a call with $name. Leaving Messages ends it."
        }, p.fg))
        if (video && state != "incoming") {
            // the engine's page draws the call (their video, ours in a corner): shown here while the call lasts
            val picture = engine.view
            (picture.parent as? android.view.ViewGroup)?.removeView(picture)
            box.addView(picture, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                resources.displayMetrics.heightPixels * 11 / 20).apply { topMargin = Lcd.dp(this@MessagesActivity, 6) })
        }
        val keys = when {
            state != "incoming" -> listOf("Hang up")
            video -> listOf("Video", "Voice", "Decline")
            else -> listOf("Answer", "Decline")
        }
        box.addView(Lcd.keyRow(this, p, keys, 15f) { key ->
            if (key == "Decline" || key == "Hang up") return@keyRow engine.call("callHangup", JSONArray()) {}
            val media = if (key == "Video") "video" else "audio"
            withPermissions(media) { engine.call("callAnswer", JSONArray().put(media)) { r -> r.onFailure { e -> toast("Call failed: ${e.message}") } } }
        })
        add(box)
    }

    private fun endedText(peer: String, reason: String): String {
        val name = nameOf(peer)
        return when (reason) {
            "declined" -> "$name declined"
            "busy" -> "$name is in another call"
            "timeout" -> "No answer"
            "unsupported" -> "$name cannot take this call (in Radica: Settings, calls over libp2p)"
            "failed" -> "The call could not connect"
            "answered elsewhere" -> "Answered on another device"
            else -> "Call ended"
        }
    }

    private fun ring(on: Boolean) {
        if (on && ringtone == null) ringtone = android.media.RingtoneManager.getRingtone(this,
            android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE))?.apply { play() }
        if (!on) { ringtone?.stop(); ringtone = null }
    }

    /** The microphone, and the camera for a video call, then [go]. */
    private fun withPermissions(media: String, go: () -> Unit) {
        val needed = listOfNotNull(android.Manifest.permission.RECORD_AUDIO, if (media == "video") android.Manifest.permission.CAMERA else null)
            .filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) return go()
        afterMic = go
        requestPermissions(needed.toTypedArray(), MIC)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != MIC) return
        val go = afterMic
        afterMic = null
        if (grantResults.isNotEmpty() && grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) go?.invoke()
        else toast("Calls need the microphone (and the camera for video)")
    }

    private fun status() {
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    private fun open(who: JSONObject, k: String) {
        peer = k; draft = ""; field = null; error = null
        if (threads[k] == null) loadThread(who, k) else render()
    }

    private fun refresh(who: JSONObject) = ask("Reading your inbox…", "conversations", JSONArray().put(who)) { conversations = JSONArray(it) }

    private fun loadThread(who: JSONObject, k: String) = ask("Reading messages…", "messages", JSONArray().put(who).put(k)) { threads[k] = JSONArray(it) }

    private fun send(who: JSONObject, k: String, text: String) =
        ask("Sending… (a short proof of work first)", "send", JSONArray().put(who).put(k).put(text)) {
            draft = ""
            field?.setText("")
            threads.getOrPut(k) { JSONArray() }.put(JSONObject(it))
            conversations = null // the list shows this conversation on the next look
        }

    private fun messageMenu(who: JSONObject, k: String, m: JSONObject) {
        val id = m.getString("id")
        val mine = m.optBoolean("mine")
        val items = if (mine) arrayOf("Edit", "Delete for both") else arrayOf("Delete for me")
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (items[which]) {
                "Edit" -> {
                    val f = Lcd.input(this, p, "Message").apply { setText(m.optString("text")) }
                    AlertDialog.Builder(this).setTitle("Edit message").setView(f)
                        .setPositiveButton("Save") { _, _ ->
                            val t = f.text.toString()
                            if (t.isNotBlank()) change("Saving the edit…", "edit", JSONArray().put(who).put(k).put(id).put(t), k)
                        }
                        .setNegativeButton("Cancel", null).show()
                }
                else -> change("Deleting…", "remove", JSONArray().put(who).put(k).put(id), k)
            }
        }.show()
    }

    private fun conversationMenu(who: JSONObject, k: String) {
        val items = arrayOf("Clear messages", "Remove conversation")
        AlertDialog.Builder(this).setItems(items) { _, which ->
            val remove = which == 1
            AlertDialog.Builder(this)
                .setMessage(if (remove) "Take this conversation off your list? It comes back if ${nameOf(k)} writes again." else
                    "Hide every message so far, on this number. ${nameOf(k)} still has them.")
                .setPositiveButton(items[which]) { _, _ ->
                    change("Updating…", if (remove) "forget" else "clear", JSONArray().put(who).put(k), k)
                    if (remove) { peer = null; field = null }
                }
                .setNegativeButton("Cancel", null).show()
        }.show()
    }

    /** A change to a conversation: once written, the thread and the list are read again. */
    private fun change(label: String, method: String, args: JSONArray, k: String) = ask(label, method, args) {
        threads.remove(k); conversations = null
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
        error = "${e.message}. Is the Freenet node running? (Freenet app, Node)"
        render()
    }

    private fun nameOf(k: String) = names[k] ?: savedRadicaName(k) ?: RadicaMath.short(k)

    private fun savedRadicaName(k: String): String? {
        val a = runCatching { JSONArray(getSharedPreferences("radica", MODE_PRIVATE).getString("people", "[]")) }.getOrNull() ?: return null
        return (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("key") == k }?.optString("name")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (peer != null) { peer = null; field = null; error = null; render() } else super.onBackPressed()
    }

    override fun onDestroy() {
        tick.removeCallbacks(callPoll)
        ring(false)
        // shortcut: a call ends with this screen, and the hang up may not reach the other side (their node sees the
        // channel close); a call that outlives Messages needs a call screen of its own (next step: incoming in background)
        if (calls) { engine.call("callUnwatch", JSONArray()) {}; RtcService.stop(this) }
        if (engineLazy.isInitialized()) engine.destroy()
        super.onDestroy()
    }
}
