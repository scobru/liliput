package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Where the Messages key (the Liliput "number") lives: its own preferences file, left out of every backup. */
object MessagesKey {
    const val PREFS = "liliput_key"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun secret(c: Context): String? = prefs(c).getString("secret", null)
    fun number(c: Context): String? = prefs(c).getString("public", null)
    fun save(c: Context, secret: String, public: String) = prefs(c).edit().putString("secret", secret).putString("public", public).commit()
}

/**
 * Messages: Radica's encrypted direct messages, with this phone's own key as its number. Liliput and Radica
 * Messenger users can write to each other. Text only; new messages arrive when the screen opens or on Refresh.
 */
class MessagesActivity : LcdScreen() {
    override val screenTitle = "Messages"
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

    override fun headerRight() = MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: ""

    override fun build() {
        val secret = MessagesKey.secret(this)
        when {
            secret == null -> setup()
            peer != null -> thread(secret, peer!!)
            else -> home(secret)
        }
    }

    private fun setup() {
        val box = Lcd.box(this, p, "Your number")
        box.addView(Lcd.wrapped(this, "Messages needs a number: a key made on this phone. People write to you with it, " +
            "on Liliput or on Radica. You can also use the key of a Radica identity you already have.", p.fg))
        box.addView(Lcd.keyRow(this, p, listOf("Create number", "Import key"), 15f) {
            if (it == "Import key") importKey() else {
                busy = "Making your number…"; render()
                engine.call("newSecret", JSONArray()) { r -> r.onSuccess { s -> adopt(JSONArray("[$s]").getString(0)) }.onFailure(::fail) }
            }
        })
        add(box)
        status()
    }

    private fun home(secret: String) {
        val me = MessagesKey.number(this)!!
        val mine = Lcd.box(this, p, "Your number")
        mine.addView(Lcd.wrapped(this, me, p.dim, 14f))
        mine.addView(Lcd.keyRow(this, p, listOf("Share", "Key"), 15f) {
            if (it == "Share") startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "My Liliput number (Radica key): $me"), "Share your number"))
            else keyMenu()
        })
        add(mine)

        val write = Lcd.box(this, p, "New message")
        val to = Lcd.input(this, p, "Their number or Radica link")
        write.addView(to)
        write.addView(Lcd.keyRow(this, p, listOf("Write"), 15f) {
            val k = RadicaMath.ownerKey(to.text.toString())
            if (k == null) toast("Paste a 64-character number") else open(secret, k)
        })
        add(write)

        val list = Lcd.box(this, p, "Conversations")
        val convs = conversations
        if (convs == null && busy == null && error == null) root.post { if (busy == null && conversations == null) refresh(secret) } // not inside this render
        if (convs != null) {
            if (convs.length() == 0) list.addView(Lcd.wrapped(this, "No conversations yet.", p.dim))
            for (i in 0 until convs.length()) {
                val c = convs.getJSONObject(i)
                val k = c.getString("peer")
                c.optString("name").takeIf { it.isNotBlank() }?.let { names[k] = it }
                list.addView(Lcd.row(this, p, nameOf(k).take(24), RadicaMath.date(c.optLong("ts")).take(10) + " >") { open(secret, k) })
            }
        }
        list.addView(Lcd.keyRow(this, p, listOf("Refresh"), 15f) { refresh(secret) })
        add(list)
        status()
    }

    private fun thread(secret: String, k: String) {
        field?.let { draft = it.text.toString() } // a redraw must not drop what is being typed
        val box = Lcd.box(this, p, nameOf(k))
        val msgs = threads[k]
        if (msgs == null && busy == null && error == null) root.post { if (busy == null && threads[k] == null) loadThread(secret, k) } // not inside this render
        if (msgs != null) {
            if (msgs.length() == 0) box.addView(Lcd.wrapped(this, "No messages yet. Say hello.", p.dim))
            for (i in maxOf(0, msgs.length() - 50) until msgs.length()) {
                val m = msgs.getJSONObject(i)
                val who = if (m.optBoolean("mine")) "me" else nameOf(k)
                box.addView(Lcd.text(this, "$who · ${RadicaMath.date(m.optLong("ts"))}", 12f, p.dim)
                    .apply { setPadding(0, Lcd.dp(this@MessagesActivity, 8), 0, 0) })
                box.addView(Lcd.wrapped(this, m.optString("text"), p.fg))
            }
        }
        add(box)
        val input = Lcd.input(this, p, "Message").apply { setText(draft) }
        field = input
        add(input)
        add(Lcd.keyRow(this, p, listOf("Send", "Refresh"), 15f) {
            draft = input.text.toString()
            if (it == "Refresh") loadThread(secret, k) else if (draft.isNotBlank() && busy == null) send(secret, k, draft)
        })
        status()
    }

    private fun status() {
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    private fun open(secret: String, k: String) {
        peer = k; draft = ""; field = null; error = null
        if (threads[k] == null) loadThread(secret, k) else render()
    }

    private fun refresh(secret: String) = ask("Reading your inbox…", "conversations", JSONArray().put(secret)) { conversations = JSONArray(it) }

    private fun loadThread(secret: String, k: String) = ask("Reading messages…", "messages", JSONArray().put(secret).put(k)) { threads[k] = JSONArray(it) }

    private fun send(secret: String, k: String, text: String) =
        ask("Sending… (a short proof of work first)", "send", JSONArray().put(secret).put(k).put(text)) {
            draft = ""
            field?.setText("")
            threads.getOrPut(k) { JSONArray() }.put(JSONObject(it))
            conversations = null // the list shows this conversation on the next look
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

    /** Takes [secret] as this phone's key, once the engine has worked out its number. */
    private fun adopt(secret: String) {
        busy = "Making your number…"; render()
        engine.call("publicOf", JSONArray().put(secret)) { r ->
            busy = null
            r.onSuccess {
                MessagesKey.save(this, secret, JSONArray("[$it]").getString(0))
                conversations = null; threads.clear(); peer = null
                render()
            }.onFailure(::fail)
        }
    }

    private fun keyMenu() {
        AlertDialog.Builder(this).setTitle("Your key")
            .setItems(arrayOf("Copy key (back it up)", "Import another key")) { _, which -> if (which == 0) exportKey() else importKey() }
            .show()
    }

    private fun exportKey() {
        AlertDialog.Builder(this).setTitle("Copy your key?")
            .setMessage("This key IS your number. Anyone who has it can read your messages and write as you. " +
                "Keep it somewhere safe (a password manager), never send it to anyone. It is not in Liliput's backup file.")
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Liliput key", MessagesKey.secret(this)))
                toast("Key copied. Paste it somewhere safe, then copy something else.")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun importKey() {
        val field = Lcd.input(this, p, "64 hex characters")
        val replacing = MessagesKey.secret(this) != null
        AlertDialog.Builder(this).setTitle("Import a key")
            .setMessage(if (replacing) "This replaces your current number on this phone. Copy the current key first if you want it back." else
                "A Liliput key, or the key of a Radica identity (Radica, Identity & keys).")
            .setView(field)
            .setPositiveButton("Import") { _, _ ->
                val s = field.text.toString().trim().lowercase()
                if (!s.matches(Regex("[0-9a-f]{64}"))) toast("A key is 64 hex characters") else adopt(s)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (peer != null) { peer = null; field = null; error = null; render() } else super.onBackPressed()
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.destroy()
        super.onDestroy()
    }
}
