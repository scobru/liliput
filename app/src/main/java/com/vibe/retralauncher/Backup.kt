package com.vibe.retralauncher

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Export and import of everything Liliput keeps: settings, Home pins, mini-app data, presets.
 * All of it lives in SharedPreferences, so a backup is every preferences file as typed JSON.
 * Photos, songs and contacts stay in the phone's own storage and are not included.
 */
object Backup {
    private const val FORMAT = 1
    /** Keys (Messages, Orto) and what is true of this phone only: never in a backup, nor restored from one. */
    private val PRIVATE = setOf(MessagesKey.PREFS, OrtoKey.PREFS, VisoVault.PREFS, WeeklyBackup.PREFS)

    fun fileName(): String = "liliput-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".json"

    private fun prefFiles(c: Context): List<String> =
        File(c.applicationInfo.dataDir, "shared_prefs").list().orEmpty()
            .filter { it.endsWith(".xml") }.map { it.removeSuffix(".xml") }.filter { it !in PRIVATE }.sorted()

    /** Writes the backup to [uri]; returns how many preference files went in. */
    fun export(c: Context, uri: Uri): Int {
        val doc = JSONObject(toJson(c))
        c.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(doc.toString(1)) }
        return doc.getJSONObject("prefs").length()
    }

    /** Every preference file but the Messages key, as one JSON document (also what Messages saves on Freenet). */
    fun toJson(c: Context): String {
        val files = JSONObject()
        prefFiles(c).forEach { name ->
            val values = JSONObject()
            c.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
                val typed = when (v) {
                    is String -> JSONArray().put("s").put(v)
                    is Int -> JSONArray().put("i").put(v)
                    is Long -> JSONArray().put("l").put(v)
                    is Float -> JSONArray().put("f").put(v.toDouble())
                    is Boolean -> JSONArray().put("b").put(v)
                    is Set<*> -> JSONArray().put("S").put(JSONArray(v.map { it.toString() }))
                    else -> null
                }
                typed?.let { values.put(k, it) }
            }
            files.put(name, values)
        }
        val doc = JSONObject().put("app", "liliput").put("format", FORMAT)
            .put("exported", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))
            .put("prefs", files)
        return doc.toString()
    }

    /**
     * Replaces the preference files found in the backup at [uri] with its content,.
     * Fails without touching anything when the file is not a Liliput backup.
     */
    fun import(c: Context, uri: Uri): Int =
        fromJson(c, c.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })

    /** Same as [import], from the backup's text. */
    fun fromJson(c: Context, text: String): Int {
        val doc = JSONObject(text)
        require(doc.optString("app") == "liliput") { "Not a Liliput backup" }
        require(doc.optInt("format") in 1..FORMAT) { "Backup from a newer Liliput" }
        val files = doc.getJSONObject("prefs")
        // Check every value first, so a damaged file changes nothing.
        val plan = files.keys().asSequence().toList().map { name ->
            require(name.matches(Regex("[A-Za-z0-9_.-]+")) && name !in PRIVATE) { "Bad file name in backup" }
            val values = files.getJSONObject(name)
            name to values.keys().asSequence().toList().map { k ->
                val a = values.getJSONArray(k)
                k to when (val t = a.getString(0)) {
                    "s" -> a.getString(1)
                    "i" -> a.getInt(1)
                    "l" -> a.getLong(1)
                    "f" -> a.getDouble(1).toFloat()
                    "b" -> a.getBoolean(1)
                    "S" -> a.getJSONArray(1).let { s -> (0 until s.length()).map { s.getString(it) }.toSet() }
                    else -> throw IllegalArgumentException("Unknown value type $t")
                }
            }
        }
        plan.forEach { (name, values) ->
            val e = c.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            values.forEach { (k, v) ->
                @Suppress("UNCHECKED_CAST")
                when (v) {
                    is String -> e.putString(k, v)
                    is Int -> e.putInt(k, v)
                    is Long -> e.putLong(k, v)
                    is Float -> e.putFloat(k, v)
                    is Boolean -> e.putBoolean(k, v)
                    is Set<*> -> e.putStringSet(k, v as Set<String>)
                }
            }
            e.commit()
        }
        return plan.size
    }
}

/**
 * The backup on Freenet, made again every week while the node answers. It starts only after a Save by hand on this
 * phone: a new phone with the same number must not replace the backup before it is restored.
 */
object WeeklyBackup {
    const val PREFS = "freenet_backup"
    private const val WEEK = 7 * UpdateMath.DAY
    private const val RETRY = 10 * 60_000L
    private var tried = 0L // elapsedRealtime of the last try

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** When this phone last saved the backup of its present number; 0 if it never did. */
    fun last(c: Context): Long = prefs(c).takeIf { it.getString("number", null) == MessagesKey.number(c) }?.getLong("last", 0L) ?: 0L
    fun saved(c: Context, number: String?) = prefs(c).edit().putString("number", number).putLong("last", System.currentTimeMillis()).apply()
    fun on(c: Context) = prefs(c).getBoolean("on", true)
    fun setOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean("on", on).apply()

    /** Called when Home shows: saves if a week has passed; silent, and tried again later if the node is off or it fails. */
    fun runIfDue(context: Context) {
        val c = context.applicationContext
        val who = MessagesKey.who(c) ?: return
        val last = last(c)
        if (!on(c) || last == 0L || !UpdateMath.due(last + WEEK, System.currentTimeMillis(), WEEK)) return
        val up = android.os.SystemClock.elapsedRealtime()
        if (tried != 0L && up - tried < RETRY) return
        tried = up
        val number = MessagesKey.number(c)
        FreenetNode.probe(c) { answers ->
            if (answers) Net.async({ Backup.toJson(c) }) { r ->
                val json = r.getOrNull() ?: return@async
                val engine = LiliputEngine.acquire(c)
                engine.call("saveBackup", org.json.JSONArray().put(who).put(json)) { done ->
                    if (done.isSuccess && MessagesKey.number(c) == number) saved(c, number)
                    engine.release()
                }
            }
        }
    }
}
