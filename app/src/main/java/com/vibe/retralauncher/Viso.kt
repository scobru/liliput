package com.vibe.retralauncher

import android.app.Activity
import android.content.Intent
import android.app.Dialog
import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * "Sign in with Viso": opens Viso on the Freenet node in a full-screen WebView; Viso sends the user back to the app's
 * address with the persona, its signature and the app key it derives (key=v1), which the engine checks and opens.
 */
object VisoSignIn {
    const val VISO = "GzHy3jnEtj26EoGqMsBpoawcY378hK9kp91rTcNYiAac"

    /** [appKey]: the app's web contract key (Orto), or null for Radica. [status] shows progress; null clears it. */
    fun start(a: Activity, engine: RpcCaller, appKey: String?, status: (String?) -> Unit, done: (Result<JSONObject>) -> Unit) {
        val node = a.getSharedPreferences("freenet", Activity.MODE_PRIVATE).getString("node", FreenetMath.DEFAULT_NODE)
        status(a.t("Opening Viso…"))
        val args = JSONArray().put(node).put(VISO).apply { if (appKey != null) put(appKey) }
        engine.call("visoStart", args) { r ->
            status(null)
            r.onSuccess { s -> show(a, engine, JSONObject(s), status, done) }.onFailure { done(Result.failure(it)) }
        }
    }

    private fun show(a: Activity, engine: RpcCaller, start: JSONObject, status: (String?) -> Unit, done: (Result<JSONObject>) -> Unit) {
        val back = start.getString("returnUrl")
        val pending = start.getJSONObject("pending")
        val dialog = Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar)
        val web = WebView(a)
        var caught = false
        fun catch(url: String): Boolean {
            if (caught || !url.startsWith(back) || !url.contains("viso=")) return false
            caught = true
            dialog.dismiss()
            status(a.t("Checking Viso's answer…"))
            engine.call("visoFinish", JSONArray().put(url).put(pending)) { r ->
                status(null)
                done(r.map { JSONObject(it) })
            }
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
}

/**
 * Viso on this phone: a Viso seed kept encrypted with a key in Android's Keystore (it never leaves this phone: not in
 * Liliput's backup file nor in Android's backups) and the personas made from it, each named here.
 */
object VisoVault {
    const val PREFS = "viso_vault"
    private const val ALIAS = "liliput_viso_seed"

    private fun prefs(c: android.content.Context) = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? javax.crypto.SecretKey)?.let { return it }
        val g = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(android.security.keystore.KeyGenParameterSpec.Builder(ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return g.generateKey()
    }

    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    private fun unb64(s: String) = android.util.Base64.decode(s, android.util.Base64.NO_WRAP)

    fun hasSeed(c: android.content.Context) = prefs(c).contains("seed")

    /** Keeps [seedHex] (checked by the caller) encrypted, and starts the persona list over. */
    fun saveSeed(c: android.content.Context, seedHex: String) {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, key()) }
        val ct = cipher.doFinal(seedHex.toByteArray())
        prefs(c).edit().clear().putString("seed", b64(cipher.iv) + ":" + b64(ct)).commit()
    }

    fun seed(c: android.content.Context): String? = prefs(c).getString("seed", null)?.let { s ->
        runCatching {
            val (iv, ct) = s.split(":").map(::unb64)
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct))
        }.getOrNull()
    }

    fun forget(c: android.content.Context) = prefs(c).edit().clear().commit()

    fun newSeed(): String = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Personas made here, as {index, name, pk}. */
    fun personas(c: android.content.Context): List<JSONObject> = runCatching {
        val a = JSONArray(prefs(c).getString("personas", "[]")); (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList())

    fun savePersonas(c: android.content.Context, list: List<JSONObject>) =
        prefs(c).edit().putString("personas", JSONArray(list).toString()).commit()
}

/** Viso mini app: make or import a Viso seed, keep personas, choose the one Liliput uses (Messages, Radica, Orto). */
class VisoActivity : LcdScreen() {
    override val screenTitle = "Viso"
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var busy: String? = null
    private var error: String? = null

    override fun build() {
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
        if (!VisoVault.hasSeed(this)) return setup()
        val active = MessagesKey.number(this)
        val box = Lcd.box(this, p, t("Personas"))
        VisoVault.personas(this).sortedBy { it.optInt("index") }.forEach { o ->
            val on = o.optString("pk") == active
            box.addView(Lcd.row(this, p, (if (on) "* " else "") + o.optString("name").take(20), RadicaMath.short(o.optString("pk")) + " >") {
                personaMenu(o, on)
            })
        }
        box.addView(Lcd.row(this, p, t("+ New persona"), "") { askName(t("Persona {0}", VisoMath.nextIndex(VisoVault.personas(this).map { it.optInt("index") }) + 1)) { addPersona(it) } })
        box.addView(Lcd.text(this, t("* is the persona Liliput uses: your number in Messages and Radica, and for Orto."), 13f, p.dim))
        add(box)

        val seed = Lcd.box(this, p, t("Seed"))
        seed.addView(Lcd.row(this, p, t("Copy seed (back it up)"), ">") { copySeed() })
        seed.addView(Lcd.row(this, p, t("Forget the seed on this phone"), ">") {
            Lcd.confirm(this, t("Forget the seed? Without a copy of it your personas are gone. The persona in use keeps working.")) {
                VisoVault.forget(this); render()
            }
        })
        seed.addView(Lcd.text(this, t("The seed makes every persona. It is encrypted on this phone and never in a backup."), 13f, p.dim))
        add(seed)
    }

    private fun setup() {
        val activeWho = MessagesKey.who(this)
        val activePersona = activeWho?.optString("persona").orEmpty()
        if (activePersona.isNotEmpty()) {
            val kind = if (activeWho!!.has("cert")) t("Viso persona (signed in with Viso)") else t("Viso persona (from its seed)")
            val cur = Lcd.box(this, p, t("Identity"))
            cur.addView(Lcd.row(this, p, "* ${RadicaMath.short(activePersona)}", ">") {
                startActivity(Intent(this, IdentityActivity::class.java))
            })
            cur.addView(Lcd.text(this, kind, 13f, p.dim))
            add(cur)
        }
        val box = Lcd.box(this, p, t("Your Viso"))
        box.addView(Lcd.wrapped(this, t("Viso keeps one secret, the seed, and makes from it as many personas as you want: " +
            "separate identities for Radica, Messages, Orto and the Freenet apps. Make a new seed here, or import the one " +
            "of the Viso account you already have (Viso, Settings, Back up)."), p.fg))
        box.addView(Lcd.keyRow(this, p, listOf(t("New seed"), t("Import key")), 15f) { k ->
            if (k == t("New seed")) start(VisoVault.newSeed()) else importSeed()
        })
        add(box)
    }

    private fun importSeed() {
        val f = Lcd.input(this, p, t("Seed: 64 hex characters"))
        android.app.AlertDialog.Builder(this).setTitle(t("Import your Viso key"))
            .setMessage(t("The seed of your Viso account. Anyone who sees it IS you: type it only on your own phone."))
            .setView(f)
            .setPositiveButton(t("Import")) { _, _ ->
                val s = f.text.toString().trim().lowercase()
                f.setText("")
                if (!VisoMath.validSeed(s)) toast(t("A Viso seed is 64 hex characters")) else start(s)
            }
            .setNegativeButton(t("Cancel"), null).show()
    }

    /** Keeps the seed, makes its first persona (index 0) and links it to Identity and Orto. */
    private fun start(seed: String) {
        VisoVault.saveSeed(this, seed)
        derive(seed, 0) { who ->
            val name = t("Persona 1")
            val persona = who.getString("persona")
            val list = listOf(JSONObject().put("index", 0).put("name", name).put("pk", persona))
            VisoVault.savePersonas(this, list)
            val current = MessagesKey.number(this)
            when {
                current == null || current == persona -> activate(who, name)
                else -> confirmUse(name) { activate(who, name) }
            }
        }
    }

    private fun addPersona(name: String) {
        val seed = VisoVault.seed(this) ?: return toast(t("Could not open the seed"))
        val list = VisoVault.personas(this)
        val i = VisoMath.nextIndex(list.map { it.optInt("index") })
        derive(seed, i) { who -> save(list + JSONObject().put("index", i).put("name", name).put("pk", who.getString("persona"))) }
    }

    private fun save(list: List<JSONObject>) { VisoVault.savePersonas(this, list); render() }

    private fun personaMenu(o: JSONObject, on: Boolean) {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (!on) items += t("Use this persona") to { use(o) }
        items += t("Rename") to { askName(o.optString("name")) { n -> save(VisoVault.personas(this).map { if (it.optInt("index") == o.optInt("index")) JSONObject(it.toString()).put("name", n) else it }) } }
        items += t("Share its number") to {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, t("My Liliput number (Radica key): {0}", o.optString("pk"))), t("Share the number")))
        }
        items += t("Remove from the list") to { save(VisoVault.personas(this).filter { it.optInt("index") != o.optInt("index") }) }
        android.app.AlertDialog.Builder(this).setTitle(o.optString("name"))
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    /** Makes the persona Liliput's number and keeps Orto aligned with it. */
    private fun use(o: JSONObject) {
        val seed = VisoVault.seed(this) ?: return toast(t("Could not open the seed"))
        val name = o.optString("name")
        val go = { derive(seed, o.optInt("index")) { who -> activate(who, name) } }
        if (MessagesKey.number(this) == null) go() else confirmUse(name, go)
    }

    private fun activate(who: JSONObject, name: String) {
        MessagesKey.save(this, who, who.getString("persona"))
        OrtoKey.syncFromVisoPersona(this, engine, who) {
            if (!isDestroyed) {
                toast(t("{0} is now your number", name))
                render()
            }
        }
    }

    private fun confirmUse(name: String, go: () -> Unit) {
        android.app.AlertDialog.Builder(this)
            .setMessage(t("Use {0} as your number? Messages, Radica and the Freenet backup switch to it; " +
                "copy the current key first (Identity) if it is not one of these personas.", name))
            .setPositiveButton(t("Use this persona")) { _, _ -> go() }
            .setNegativeButton(t("Cancel")) { _, _ -> render() }
            .show()
    }

    private fun derive(seed: String, index: Int, ok: (JSONObject) -> Unit) {
        busy = t("Making the persona…"); error = null; render()
        engine.call("fromVisoSeed", JSONArray().put(seed).put(index)) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess { ok(JSONObject(it)) }.onFailure { error = it.message; render() }
        }
    }

    private fun askName(value: String, done: (String) -> Unit) {
        val f = Lcd.input(this, p, t("Name")).apply { setText(value) }
        android.app.AlertDialog.Builder(this).setTitle(t("Persona name")).setView(f)
            .setPositiveButton(t("OK")) { _, _ -> done(f.text.toString().trim().ifEmpty { value }.take(30)) }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun copySeed() {
        android.app.AlertDialog.Builder(this).setTitle(t("Copy the seed?"))
            .setMessage(t("The seed makes all your personas: anyone who has it IS you, everywhere. Keep it in a password manager, " +
                "never send it to anyone."))
            .setPositiveButton(t("Copy")) { _, _ ->
                val seed = VisoVault.seed(this) ?: return@setPositiveButton toast(t("Could not open the seed"))
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Viso seed", seed))
                toast(t("Seed copied. Paste it somewhere safe, then copy something else."))
            }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }
}
