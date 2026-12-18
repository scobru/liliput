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
    private val engineLazy = lazy { LiliputEngine(this) }
    private val engine by engineLazy
    private var busy: String? = null
    private var error: String? = null

    override fun headerRight() = MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: ""

    override fun build() {
        val who = MessagesKey.who(this)
        val box = Lcd.box(this, p, "Your number")
        if (who == null) {
            box.addView(Lcd.wrapped(this, "Your number is your identity on Freenet: people write to you with it (Messages, " +
                "Radica Messenger), your Radica posts carry it, and it encrypts your Freenet backup. Make one on this phone, " +
                "import a key, or use your Viso persona.", p.fg))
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
        } else {
            val me = MessagesKey.number(this)!!
            box.addView(Lcd.wrapped(this, me, p.dim, 14f))
            val kind = when {
                who.has("cert") -> "Viso persona (signed in with Viso)"
                who.has("rk") -> "Viso persona (from its seed)"
                else -> "key made or imported on this phone"
            }
            box.addView(Lcd.text(this, kind, 13f, p.dim))
            box.addView(Lcd.row(this, p, "Share my number", ">") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "My Liliput number (Radica key): $me"), "Share your number"))
            })
            box.addView(Lcd.row(this, p, "Copy key (back it up)", ">") { exportKey() })
            box.addView(Lcd.row(this, p, "Import another key", ">") { importKey() })
            box.addView(Lcd.row(this, p, "Use a Viso persona", ">") { visoMenu() })
        }
        add(box)
        status()

        if (who != null) {
            val saved = Lcd.box(this, p, "Backup on Freenet")
            saved.addView(Lcd.wrapped(this, "Liliput's settings and data (as in Settings, Export data), encrypted with your key " +
                "and kept on Freenet. Restore them on any phone that has this number. The keys are never in it.", p.dim, 14f))
            saved.addView(Lcd.keyRow(this, p, listOf("Save", "Restore"), 15f) { if (it == "Save") saveBackup(who) else loadBackup(who) })
            add(saved)
        }

        val orto = Lcd.box(this, p, "Orto")
        val id = OrtoKey.id(this)
        orto.addView(Lcd.text(this, when {
            id == null -> "Not connected"
            id.has("secret") -> "Connected with Orto's own key"
            else -> "Connected with your Viso persona"
        }, 15f, p.fg))
        orto.addView(Lcd.row(this, p, if (id == null) "Connect Orto" else "Open Orto", ">") { startActivity(Intent(this, OrtoActivity::class.java)) })
        if (id != null) orto.addView(Lcd.row(this, p, "Disconnect Orto", ">") {
            Lcd.confirm(this, "Disconnect Orto on this phone? Your Orto data stays on Freenet.") { OrtoKey.save(this, null); render() }
        })
        add(orto)
        add(Lcd.text(this, "Keys stay on this phone: never in Liliput's backup file or in Android's backups.", 13f, p.dim))
    }

    private fun status() {
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    private fun visoMenu() {
        AlertDialog.Builder(this).setTitle("Your Viso persona")
            .setItems(arrayOf("Viso on this phone (seed and personas)", "Sign in with Viso", "Import Viso seed")) { _, which ->
                when (which) { 0 -> startActivity(Intent(this, VisoActivity::class.java)); 1 -> visoSignIn(); else -> visoSeed() }
            }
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
        error = null
        VisoSignIn.start(this, engine, null, { busy = it; render() }) { r -> r.onSuccess(::keep).onFailure(::fail) }
    }

    /** Keeps an identity from Viso: the persona is the number. */
    private fun keep(who: JSONObject) {
        busy = null
        MessagesKey.save(this, who, who.getString("persona"))
        render()
    }

    /** Takes [secret] as this phone's key, once the engine has worked out its number. */
    private fun adopt(secret: String) {
        busy = "Making your number…"; render()
        engine.call("publicOf", JSONArray().put(secret)) { r ->
            busy = null
            r.onSuccess {
                MessagesKey.save(this, JSONObject().put("sk", secret), JSONArray("[$it]").getString(0))
                render()
            }.onFailure(::fail)
        }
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

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.destroy()
        super.onDestroy()
    }
}
