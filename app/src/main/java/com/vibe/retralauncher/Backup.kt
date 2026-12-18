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
 * Export and import of everything Liliput keeps: settings, Home pins, mini-app data, alarms, presets.
 * All of it lives in SharedPreferences, so a backup is every preferences file as typed JSON.
 * Photos, songs and contacts stay in the phone's own storage and are not included.
 */
object Backup {
    private const val FORMAT = 1
    /** Keys (Messages, Orto): never in a backup, nor restored from one. */
    private val PRIVATE = setOf(MessagesKey.PREFS, OrtoKey.PREFS, VisoVault.PREFS)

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
     * Replaces the preference files found in the backup at [uri] with its content, then reschedules alarms.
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
        Alarms.scheduleAll(c)
        return plan.size
    }
}
