package com.vibe.retralauncher

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Secrets: the passwords, API keys and secure notes of the Orto account, read from and written to its encrypted vault on
 * Freenet or on an Orto server. Nothing is written to this phone: they are read again each time the app opens. It asks
 * for the phone's screen lock, and stays out of screenshots and the recent apps.
 */
class SecretsActivity : LcdScreen() {
    override val screenTitle = "Secrets"
    override val needsNode: Boolean get() = OrtoKey.id(this)?.has("server") == false
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var unlocked = false
    private var account: String? = null // the Orto identity [list] was read with
    private var list: List<JSONObject>? = null
    private var query = ""
    private var open: JSONObject? = null
    private var shown = false // the open secret's value is on screen
    private var editing: JSONObject? = null // no "soul" when new
    private var kind = "password"
    private val fields = HashMap<String, EditText>()
    private var busy: String? = null
    private var error: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 26) root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS // no "save password?"
        if (savedInstanceState == null && OrtoKey.id(this) != null) unlock()
    }

    /** Asks for the phone's PIN, pattern, password or fingerprint; a phone without a screen lock opens directly. */
    @Suppress("DEPRECATION")
    private fun unlock() {
        val ask = getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(t("Secrets"), t("Unlock your secrets"))
        if (ask == null) unlocked = true
        else startActivityForResult(ask, UNLOCK)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == UNLOCK && resultCode == RESULT_OK) unlocked = true // onResume draws next
    }

    override fun onStop() {
        super.onStop()
        unlocked = false; shown = false // what is being typed stays, behind the lock
    }

    override fun build() {
        val id = OrtoKey.id(this)
        if (id == null) {
            val box = Lcd.box(this, p, "Orto")
            box.addView(Lcd.wrapped(this, t("Your Orto passwords, API keys and secure notes, the same here and in Orto, on Freenet or on your Orto server."), p.fg))
            box.addView(Lcd.row(this, p, t("Connect your Orto account"), ">") { startActivity(Intent(this, OrtoActivity::class.java)) })
            return add(box)
        }
        if (!unlocked) return add(Lcd.keyRow(this, p, listOf(t("Unlock")), 15f) { unlock(); if (unlocked) render() })
        if (account != id.toString()) { // connected to another account meanwhile
            account = id.toString(); list = null; open = null; editing = null; fields.clear(); error = null
        }
        val e = editing
        val o = open
        when {
            e != null -> editor(id, e)
            o != null -> detail(id, o)
            else -> home(id)
        }
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    private fun home(id: JSONObject) {
        val all = list
        if (all == null && busy == null && error == null) root.post { if (list == null && busy == null) reload(id) } // not inside this render
        add(Lcd.keyRow(this, p, listOf(t("+ New secret"), t("Refresh")), 15f) { k ->
            if (k == t("Refresh")) reload(id) else edit(JSONObject())
        })
        if (all == null) return
        val box = Lcd.box(this, p, t("{0} secrets", all.size))
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            rows.removeAllViews()
            val found = all.filter { SecretMath.matches(query, listOf("name", "username", "url", "notes", "tags").map { k -> it.optString(k) }) }
            if (found.isEmpty()) rows.addView(Lcd.wrapped(this, if (all.isEmpty()) t("No secrets in Orto yet.") else t("No secrets match."), p.dim))
            found.forEach { s ->
                rows.addView(Lcd.row(this, p, s.optString("name").take(24), s.optString("username").take(16) + " >") { open = s; shown = false; render() })
            }
        }
        if (all.isNotEmpty()) box.addView(Lcd.input(this, p, t("Search")).apply {
            setText(query)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s.toString(); fill() }
            })
        })
        fill()
        box.addView(rows)
        add(box)
    }

    private fun detail(id: JSONObject, s: JSONObject) {
        val box = Lcd.box(this, p, s.optString("name"))
        listOf("username" to t("Username"), "url" to t("Address")).forEach { (key, label) ->
            val v = s.optString(key)
            if (v.isNotEmpty()) {
                box.addView(Lcd.row(this, p, label, t("Copy") + " >") { copy(v, secret = false) })
                box.addView(Lcd.wrapped(this, v, p.dim))
            }
        }
        val value = s.optString("secret")
        box.addView(Lcd.row(this, p, kindLabel(s.optString("kind")), ""))
        box.addView(Lcd.wrapped(this, if (shown) value else "••••••••", p.fg))
        box.addView(Lcd.keyRow(this, p, listOf(if (shown) t("Hide") else t("Show"), t("Copy")), 15f) { k ->
            if (k == t("Copy")) copy(value, secret = true) else { shown = !shown; render() }
        })
        val notes = s.optString("notes")
        if (notes.isNotEmpty()) {
            box.addView(Lcd.row(this, p, t("Notes"), ""))
            box.addView(Lcd.wrapped(this, notes, p.dim))
        }
        add(box)
        add(Lcd.keyRow(this, p, listOf(t("Edit"), t("Delete"), t("Back")), 15f) { k ->
            when (k) {
                t("Edit") -> edit(s)
                t("Delete") -> Lcd.confirm(this, t("Move this secret to Orto's trash?")) { write(id, s, JSONObject(s.toString()).put("trash", true), t("Moved to trash")) }
                else -> { open = null; render() }
            }
        })
    }

    private fun editor(id: JSONObject, s: JSONObject) {
        add(Lcd.row(this, p, t("Type"), kindLabel(kind) + " >") { kind = KINDS[(KINDS.indexOf(kind) + 1) % KINDS.size]; render() })
        val name = field("name", t("Name"), s.optString("name"))
        val user = field("username", t("Username"), s.optString("username"))
        val old = fields["secret"]?.text?.toString() ?: s.optString("secret")
        val long = kind == "note" || '\n' in old // a one-line field would drop the line breaks
        val secret = field("secret", kindLabel(kind), old, long)
        if (!long) secret.inputType = InputType.TYPE_CLASS_TEXT or
            if (shown) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
        secret.imeOptions = secret.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val url = field("url", t("Address"), s.optString("url"))
        val tags = field("tags", t("Tags (comma-separated)"), tagsOf(s))
        val notes = field("notes", t("Notes"), s.optString("notes"), multiline = true)
        listOf(name, user, secret).forEach(::add)
        if (!long) add(Lcd.keyRow(this, p, listOf(if (shown) t("Hide") else t("Show"), t("Generate")), 15f) { k ->
            if (k == t("Generate")) { secret.setText(SecretMath.generate()); shown = true } else shown = !shown
            render()
        })
        listOf(url, tags, notes).forEach(::add)
        add(Lcd.keyRow(this, p, listOf(t("Save"), t("Cancel")), 15f) { k ->
            if (k == t("Cancel")) close()
            else if (name.text.isBlank() || secret.text.isEmpty()) toast(t("Name and secret are required"))
            else {
                val v = JSONObject(s.toString()) // keeps fields Orto may add
                    .put("name", name.text.toString().trim()).put("kind", kind).put("username", user.text.toString().trim())
                    .put("secret", secret.text.toString()).put("url", url.text.toString().trim()).put("notes", notes.text.toString())
                    .put("tags", JSONArray(tags.text.split(",").map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() })).put("trash", false)
                if (!v.has("createdAt")) v.put("createdAt", System.currentTimeMillis())
                write(id, s, v, t("Saved in Orto"))
            }
        })
    }

    private fun tagsOf(s: JSONObject): String =
        s.optJSONArray("tags")?.let { a -> (0 until a.length()).joinToString(", ") { a.getString(it) } } ?: s.optString("tags")

    private fun kindLabel(k: String) = when (k) {
        "api" -> t("API key")
        "note" -> t("Secure note")
        else -> t("Password")
    }

    private fun field(key: String, hint: String, value: String, multiline: Boolean = false): EditText {
        val old = fields[key]?.text?.toString() // a redraw must not drop what is being typed
        return Lcd.input(this, p, hint, multiline).apply { if (multiline) minLines = 4; setText(old ?: value) }.also { fields[key] = it }
    }

    private fun edit(s: JSONObject) {
        editing = s; fields.clear(); shown = false; error = null
        kind = s.optString("kind").takeIf { it in KINDS } ?: "password"
        render()
    }

    private fun close() { editing = null; fields.clear(); shown = false; error = null; render() }

    private fun copy(value: String, secret: Boolean) {
        val clip = ClipData.newPlainText("Orto", value)
        // keeps the value out of the keyboard's and Android's clipboard preview (ClipDescription.EXTRA_IS_SENSITIVE, API 33)
        if (secret) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        toast(t("Copied"))
    }

    private fun reload(id: JSONObject) = ask(t("Reading Orto…"), "ortoList", JSONArray().put(id).put("secrets")) { raw ->
        val a = JSONArray(raw)
        list = (0 until a.length()).map { a.getJSONObject(it) }.filter { !it.optBoolean("trash") }.sortedBy { it.optString("name").lowercase() }
    }

    private fun write(id: JSONObject, old: JSONObject, value: JSONObject, done: String) {
        val item = JSONObject().put("value", value)
        old.optString("soul").takeIf { it.isNotEmpty() }?.let { item.put("soul", it) }
        ask(t("Saving in Orto…"), "ortoPut", JSONArray().put(id).put("secrets").put(JSONArray().put(item))) {
            toast(done)
            editing = null; open = null; fields.clear(); shown = false
            list = null // read again, with Orto's other changes
        }
    }

    private fun ask(label: String, method: String, args: JSONArray, ok: (String) -> Unit) {
        if (busy != null) return
        busy = label; error = null; render()
        val asked = account
        engine.call(method, args) { r ->
            if (isDestroyed) return@call
            busy = null
            if (asked == account) r.onSuccess(ok).onFailure { error = OrtoKey.failed(this, it.message) }
            render()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            !unlocked -> super.onBackPressed()
            editing != null -> close()
            open != null -> { open = null; shown = false; render() }
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    companion object {
        private const val UNLOCK = 1
        private val KINDS = listOf("password", "api", "note") // Orto's kinds
    }
}
