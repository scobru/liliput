package com.vibe.retralauncher

import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
        val who = MessagesKey.who(this)
        when {
            who == null -> setup()
            peer != null -> thread(who, peer!!)
            else -> home(who)
        }
    }

    private fun setup() {
        val box = Lcd.box(this, p, "Your number")
        box.addView(Lcd.wrapped(this, "Messages needs a number: a key made on this phone. People write to you with it, " +
            "on Liliput or on Radica. You can also use a Radica identity you already have: its key, or your Viso persona.", p.fg))
        box.addView(Lcd.keyRow(this, p, listOf("Create", "Import key", "Viso"), 15f) {
            when (it) {
                "Import key" -> importKey()
                "Viso" -> visoMenu()
                else -> {
                    busy = "Making your number…"; render()
                    engine.call("newSecret", JSONArray()) { r -> r.onSuccess { s -> adopt(JSONArray("[$s]").getString(0)) }.onFailure(::fail) }
                }
            }
        })
        add(box)
        status()
    }

    private fun home(who: JSONObject) {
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

        val saved = Lcd.box(this, p, "Backup on Freenet")
        saved.addView(Lcd.wrapped(this, "Liliput's settings and data (as in Settings, Export data), encrypted with your key " +
            "and kept on Freenet. Restore them on any phone that has this number. The key itself is never in it.", p.dim, 14f))
        saved.addView(Lcd.keyRow(this, p, listOf("Save", "Restore"), 15f) { if (it == "Save") saveBackup(who) else loadBackup(who) })
        add(saved)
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

    private fun saveBackup(who: JSONObject) {
        busy = "Saving on Freenet…"; error = null; render()
        Net.async({ Backup.toJson(this) }) { r ->
            r.onSuccess { json ->
                ask("Saving on Freenet… (encrypting, then writing)", "saveBackup", JSONArray().put(who).put(json)) { toast("Backup saved on Freenet") }
            }.onFailure(::fail)
        }
    }

    private fun loadBackup(who: JSONObject) = ask("Looking for your backup…", "loadBackup", JSONArray().put(who)) { s ->
        val found = JSONArray("[$s]").optJSONObject(0)
        if (found == null) toast("No backup on Freenet for this number yet") else AlertDialog.Builder(this)
            .setMessage("Replace Liliput's settings and data with the backup from ${RadicaMath.date(found.optLong("ts"))}?")
            .setPositiveButton("Restore") { _, _ ->
                Net.async({ Backup.fromJson(this, found.getString("json")) }) { r ->
                    toast(if (r.isSuccess) "Restored" else "Restore failed: ${r.exceptionOrNull()?.message}")
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun visoMenu() {
        AlertDialog.Builder(this).setTitle("Your Viso persona")
            .setItems(arrayOf("Sign in with Viso", "Import Viso seed")) { _, which -> if (which == 0) visoSignIn() else visoSeed() }
            .show()
    }

    /** Viso's seed makes every persona: Liliput keeps only the chosen persona's keys, never the seed. */
    private fun visoSeed() {
        val seed = Lcd.input(this, p, "Seed: 64 hex characters")
        val index = Lcd.input(this, p, "Persona number (0 is the first)").apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("0")
        }
        val form = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; addView(seed); addView(index)
        }
        AlertDialog.Builder(this).setTitle("Import Viso seed")
            .setMessage("The seed (Viso, Settings, Back up) can make all your personas: anyone who sees it IS you. " +
                "Liliput keeps only this persona's keys and forgets the seed. Prefer Sign in with Viso when Viso runs on this node.")
            .setView(form)
            .setPositiveButton("Import") { _, _ ->
                val n = index.text.toString().toIntOrNull() ?: 0
                busy = "Reading your persona…"; render()
                engine.call("fromVisoSeed", JSONArray().put(seed.text.toString()).put(n)) { r ->
                    seed.setText("")
                    r.onSuccess { s -> keep(JSONObject(s)) }.onFailure(::fail)
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Opens Viso on the node; it sends the user back to Radica's address with the persona and Radica's key. */
    private fun visoSignIn() {
        val node = getSharedPreferences("freenet", MODE_PRIVATE).getString("node", FreenetMath.DEFAULT_NODE)
        busy = "Opening Viso…"; error = null; render()
        engine.call("visoStart", JSONArray().put(node).put(VISO)) { r ->
            busy = null; render()
            r.onSuccess { s -> showViso(JSONObject(s)) }.onFailure(::fail)
        }
    }

    private fun showViso(start: JSONObject) {
        val back = start.getString("returnUrl")
        val pending = start.getJSONObject("pending")
        val dialog = Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar)
        val web = WebView(this)
        var caught = false
        fun catch(url: String): Boolean {
            if (caught || !url.startsWith(back) || !url.contains("viso=")) return false
            caught = true
            dialog.dismiss()
            busy = "Checking Viso's answer…"; render()
            engine.call("visoFinish", JSONArray().put(url).put(pending)) { r -> r.onSuccess { s -> keep(JSONObject(s)) }.onFailure(::fail) }
            return true
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = catch(request.url.toString())
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { if (catch(url)) view.stopLoading() }
        }
        dialog.setContentView(web)
        dialog.setOnDismissListener { web.destroy() }
        web.loadUrl(start.getString("url"))
        dialog.show()
    }

    /** Keeps an identity from Viso: the persona is the number. */
    private fun keep(who: JSONObject) {
        busy = null
        MessagesKey.save(this, who, who.getString("persona"))
        conversations = null; threads.clear(); peer = null
        render()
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
                MessagesKey.save(this, JSONObject().put("sk", secret), JSONArray("[$it]").getString(0))
                conversations = null; threads.clear(); peer = null
                render()
            }.onFailure(::fail)
        }
    }

    private fun keyMenu() {
        AlertDialog.Builder(this).setTitle("Your key")
            .setItems(arrayOf("Copy key (back it up)", "Import another key", "Use a Viso persona")) { _, which ->
                when (which) { 0 -> exportKey(); 1 -> importKey(); else -> visoMenu() }
            }
            .show()
    }

    private fun exportKey() {
        AlertDialog.Builder(this).setTitle("Copy your key?")
            .setMessage("This key IS your number. Anyone who has it can read your messages, your Freenet backup, and write as you. " +
                "Keep it somewhere safe (a password manager), never send it to anyone. It is not in Liliput's backup file.")
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Liliput key", MessagesKey.export(this)))
                toast("Key copied. Paste it somewhere safe, then copy something else.")
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun importKey() {
        val field = Lcd.input(this, p, "64 hex characters, or a copied Viso identity")
        val replacing = MessagesKey.secret(this) != null
        AlertDialog.Builder(this).setTitle("Import a key")
            .setMessage(if (replacing) "This replaces your current number on this phone. Copy the current key first if you want it back." else
                "A Liliput key, or the key of a Radica identity (Radica, Identity & keys).")
            .setView(field)
            .setPositiveButton("Import") { _, _ ->
                val s = field.text.toString().trim()
                val hex = Regex("[0-9a-f]{64}")
                val who = if (s.startsWith("{")) runCatching { JSONObject(s) }.getOrNull() else null
                when {
                    s.lowercase().matches(hex) -> adopt(s.lowercase())
                    who != null && who.optString("sk").matches(hex) && who.optString("persona").matches(hex) -> keep(who)
                    else -> toast("A key is 64 hex characters")
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (peer != null) { peer = null; field = null; error = null; render() } else super.onBackPressed()
    }

    companion object {
        const val VISO = "GzHy3jnEtj26EoGqMsBpoawcY378hK9kp91rTcNYiAac"
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.destroy()
        super.onDestroy()
    }
}
