package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Identity (Settings): this phone's Freenet identity in one place. The number (an Ed25519 key or a Viso persona) that
 * Messages, Radica posts and the Freenet backup use; the backup itself; and the Orto connection.
 */
class IdentityActivity : LcdScreen() {
    override val screenTitle = "Identity"
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var busy: String? = null
    private var error: String? = null

    override fun headerRight() = MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: ""

    override fun build() {
        val who = MessagesKey.who(this)
        val box = Lcd.box(this, p, t("Your number"))
        if (who == null) {
            box.addView(Lcd.wrapped(this, t("Your number is your identity on Freenet: people write to you with it (Messages, " +
                "Radica Messenger), your Radica posts carry it, and it encrypts your Freenet backup. Make one on this phone, " +
                "import a key, or use your Viso persona."), p.fg))
            box.addView(Lcd.keyRow(this, p, listOf(t("Create"), t("Import key"), t("Viso")), 15f) {
                when (it) {
                    t("Import key") -> importKey()
                    t("Viso") -> visoMenu()
                    else -> {
                        busy = t("Making your number…"); render()
                        engine.call("newSecret", JSONArray()) { r -> r.onSuccess { s -> adopt(JSONArray("[$s]").getString(0)) }.onFailure(::fail) }
                    }
                }
            })
        } else {
            val me = MessagesKey.number(this)!!
            box.addView(Lcd.wrapped(this, me, p.dim, 14f))
            val kind = when {
                who.has("cert") -> t("Viso persona (signed in with Viso)")
                who.has("rk") -> t("Viso persona (from its seed)")
                else -> t("key made or imported on this phone")
            }
            box.addView(Lcd.text(this, kind, 13f, p.dim))
            box.addView(Lcd.row(this, p, t("Share my number"), ">") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, t("My Liliput number (Radica key): {0}", me)), t("Share your number")))
            })
            box.addView(Lcd.row(this, p, t("Copy key (back it up)"), ">") { exportKey() })
            box.addView(Lcd.row(this, p, t("Import another key"), ">") { importKey() })
            box.addView(Lcd.row(this, p, t("Use a Viso persona"), ">") { visoMenu() })
        }
        add(box)
        status()

        if (who == null && VisoVault.hasSeed(this)) {
            val savedPersonas = VisoVault.personas(this).sortedBy { it.optInt("index") }
            val visoBox = Lcd.box(this, p, "Viso")
            savedPersonas.forEach { o ->
                visoBox.addView(Lcd.row(this, p, o.optString("name").take(20), RadicaMath.short(o.optString("pk")) + " >") {
                    useLocalVisoPersona(o)
                })
            }
            visoBox.addView(Lcd.row(this, p, t("Open Viso"), ">") { startActivity(Intent(this, VisoActivity::class.java)) })
            add(visoBox)
        }

        if (who != null) {
            val saved = Lcd.box(this, p, t("Backup on Freenet"))
            saved.addView(Lcd.wrapped(this, t("Liliput's settings and data (as in Settings, Export data), encrypted with your key " +
                "and kept on Freenet. Restore them on any phone that has this number. The keys are never in it."), p.dim, 14f))
            saved.addView(Lcd.keyRow(this, p, listOf(t("Save"), t("Restore")), 15f) { if (it == t("Save")) saveBackup(who) else loadBackup(who) })
            val last = WeeklyBackup.last(this)
            if (last == 0L) saved.addView(Lcd.wrapped(this, t("After the first Save on this phone, Liliput saves again every week."), p.dim, 13f))
            else {
                val weekly = WeeklyBackup.on(this)
                saved.addView(Lcd.row(this, p, t("Save every week"), if (weekly) t("ON") else t("OFF")) { WeeklyBackup.setOn(this, !weekly); render() })
                saved.addView(Lcd.text(this, t("Last saved: {0}", RadicaMath.date(last)), 13f, p.dim))
            }
            add(saved)
        }

        val orto = Lcd.box(this, p, "Orto")
        val id = OrtoKey.id(this)
        orto.addView(Lcd.text(this, when {
            id == null -> t("Not connected")
            id.has("secret") -> t("Connected with Orto's own key")
            else -> t("Connected with Viso ({0})", RadicaMath.short(id.optString("persona")))
        }, 15f, p.fg))
        orto.addView(Lcd.row(this, p, if (id == null) t("Connect Orto") else t("Open Orto"), ">") { startActivity(Intent(this, OrtoActivity::class.java)) })
        if (id != null) orto.addView(Lcd.row(this, p, t("Disconnect Orto"), ">") {
            Lcd.confirm(this, t("Disconnect Orto on this phone? Your Orto data stays on Freenet.")) { OrtoKey.save(this, null); render() }
        })
        add(orto)
        add(Lcd.text(this, t("Keys stay on this phone: never in Liliput's backup file or in Android's backups."), 13f, p.dim))
    }

    private fun status() {
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    private fun visoMenu() {
        val hasSeed = VisoVault.hasSeed(this)
        val items = mutableListOf<Pair<String, () -> Unit>>(
            t("Viso on this phone (seed and personas)") to { startActivity(Intent(this, VisoActivity::class.java)) },
            t("Sign in with Viso") to { visoSignIn() },
            t("Import Viso seed") to { visoSeed() }
        )
        if (hasSeed) {
            VisoVault.personas(this).sortedBy { it.optInt("index") }.forEach { o ->
                val label = "${o.optString("name").take(18)} (${RadicaMath.short(o.optString("pk"))})"
                items.add(0, label to { useLocalVisoPersona(o) })
            }
        }
        AlertDialog.Builder(this).setTitle(t("Your Viso persona"))
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    private fun useLocalVisoPersona(o: JSONObject) {
        val seed = VisoVault.seed(this) ?: return toast(t("Could not open the seed"))
        busy = t("Making the persona…"); error = null; render()
        engine.call("fromVisoSeed", JSONArray().put(seed).put(o.optInt("index"))) { r ->
            if (isDestroyed) return@call
            r.onSuccess { s -> keep(JSONObject(s)) }.onFailure(::fail)
        }
    }

    /** Viso's seed makes every persona: Liliput keeps only the chosen persona's keys, never the seed. */
    private fun visoSeed() {
        val seed = Lcd.input(this, p, t("Seed: 64 hex characters"))
        val index = Lcd.input(this, p, t("Persona number (0 is the first)")).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("0")
        }
        val form = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; addView(seed); addView(index)
        }
        AlertDialog.Builder(this).setTitle(t("Import Viso seed"))
            .setMessage(t("The seed (Viso, Settings, Back up) can make all your personas: anyone who sees it IS you. " +
                "Liliput keeps only this persona's keys and forgets the seed. Prefer Sign in with Viso when Viso runs on this node."))
            .setView(form)
            .setPositiveButton(t("Import")) { _, _ ->
                val n = index.text.toString().toIntOrNull() ?: 0
                busy = t("Reading your persona…"); render()
                engine.call("fromVisoSeed", JSONArray().put(seed.text.toString()).put(n)) { r ->
                    seed.setText("")
                    r.onSuccess { s -> keep(JSONObject(s)) }.onFailure(::fail)
                }
            }
            .setNegativeButton(t("Cancel"), null).show()
    }

    /** Opens Viso on the node; it sends the user back to Radica's address with the persona and Radica's key. */
    private fun visoSignIn() {
        error = null
        VisoSignIn.start(this, engine, null, { busy = it; render() }) { r -> r.onSuccess(::keep).onFailure(::fail) }
    }

    /** Keeps an identity from Viso: the persona is the number, and aligns Orto with it. */
    private fun keep(who: JSONObject) {
        MessagesKey.save(this, who, who.getString("persona"))
        OrtoKey.syncFromVisoPersona(this, engine, who) {
            if (!isDestroyed) {
                busy = null
                render()
            }
        }
    }

    /** Takes [secret] as this phone's key, once the engine has worked out its number. */
    private fun adopt(secret: String) {
        busy = t("Making your number…"); render()
        engine.call("publicOf", JSONArray().put(secret)) { r ->
            busy = null
            r.onSuccess {
                MessagesKey.save(this, JSONObject().put("sk", secret), JSONArray("[$it]").getString(0))
                render()
            }.onFailure(::fail)
        }
    }

    private fun exportKey() {
        AlertDialog.Builder(this).setTitle(t("Copy your key?"))
            .setMessage(t("This key IS your number. Anyone who has it can read your messages, your Freenet backup, and write as you. " +
                "Keep it somewhere safe (a password manager), never send it to anyone. It is not in Liliput's backup file."))
            .setPositiveButton(t("Copy")) { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Liliput key", MessagesKey.export(this)))
                toast(t("Key copied. Paste it somewhere safe, then copy something else."))
            }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun importKey() {
        val field = Lcd.input(this, p, t("64 hex characters, or a copied Viso identity"))
        val replacing = MessagesKey.secret(this) != null
        AlertDialog.Builder(this).setTitle(t("Import a key"))
            .setMessage(if (replacing) t("This replaces your current number on this phone. Copy the current key first if you want it back.") else
                t("A Liliput key, or the key of a Radica identity (Radica, Identity & keys)."))
            .setView(field)
            .setPositiveButton(t("Import")) { _, _ ->
                val s = field.text.toString().trim()
                val hex = Regex("[0-9a-f]{64}")
                val who = if (s.startsWith("{")) runCatching { JSONObject(s) }.getOrNull() else null
                when {
                    s.lowercase().matches(hex) -> adopt(s.lowercase())
                    who != null && who.optString("sk").matches(hex) && who.optString("persona").matches(hex) -> keep(who)
                    else -> toast(t("A key is 64 hex characters"))
                }
            }
            .setNegativeButton(t("Cancel"), null).show()
    }

    private fun saveBackup(who: JSONObject) {
        val number = MessagesKey.number(this)
        busy = t("Saving on Freenet…"); error = null; render()
        Net.async({ Backup.toJson(this) }) { r ->
            r.onSuccess { json ->
                ask(t("Saving on Freenet… (encrypting, then writing)"), "saveBackup", JSONArray().put(who).put(json)) {
                    WeeklyBackup.saved(this, number)
                    toast(t("Backup saved on Freenet"))
                }
            }.onFailure(::fail)
        }
    }

    private fun loadBackup(who: JSONObject) = ask(t("Looking for your backup…"), "loadBackup", JSONArray().put(who)) { s ->
        val found = JSONArray("[$s]").optJSONObject(0)
        if (found == null) toast(t("No backup on Freenet for this number yet")) else AlertDialog.Builder(this)
            .setMessage(t("Replace Liliput's settings and data with the backup from {0}?", RadicaMath.date(found.optLong("ts"))))
            .setPositiveButton(t("Restore")) { _, _ ->
                Net.async({ Backup.fromJson(this, found.getString("json")) }) { r ->
                    toast(if (r.isSuccess) t("Restored") else t("Restore failed: {0}", r.exceptionOrNull()?.message))
                }
            }
            .setNegativeButton(t("Cancel"), null).show()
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
        error = t("{0}. Is the Freenet node running? (Freenet app, Node)", e.message)
        render()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }
}
