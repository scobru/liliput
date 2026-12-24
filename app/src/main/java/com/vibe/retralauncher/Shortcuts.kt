package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pinned shortcuts: links and web apps added "to Home screen" from Brave, Chrome, Firefox and others.
 * Android hands them to the default launcher, which stores them and starts them through LauncherApps.
 */
object Shortcuts {
    const val PREFIX = "shortcut:"

    private fun prefs(c: Context) = c.getSharedPreferences("shortcuts", Context.MODE_PRIVATE)

    private fun stored(c: Context): JSONArray = runCatching { JSONArray(prefs(c).getString("list", "[]")) }.getOrDefault(JSONArray())

    fun key(pkg: String, id: String) = "$PREFIX$pkg/$id"

    fun infos(c: Context): List<AppInfo> {
        val a = stored(c)
        return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val pkg = o.getString("pkg"); val id = o.getString("id")
            AppInfo(o.getString("label"), Intent(c, ShortcutLaunchActivity::class.java).putExtra("pkg", pkg).putExtra("id", id), key(pkg, id))
        }
    }

    fun add(c: Context, pkg: String, id: String, label: String) {
        val a = stored(c)
        val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (key(it.getString("pkg"), it.getString("id")) != key(pkg, id)) out.put(it) }
        out.put(JSONObject().put("pkg", pkg).put("id", id).put("label", label))
        prefs(c).edit().putString("list", out.toString()).apply()
        AppLoader.invalidate()
    }

    fun remove(c: Context, appKey: String) {
        val a = stored(c)
        val out = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (key(it.getString("pkg"), it.getString("id")) != appKey) out.put(it) }
        prefs(c).edit().putString("list", out.toString()).apply()
        AppLoader.invalidate()
        if (appKey in ThemeManager.pins(c)) ThemeManager.togglePin(c, appKey)
    }
}

/** Receives "Add to Home screen" requests: keeps the shortcut and pins it to Home when there is room. */
class PinShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 26) {
            val req = (getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps).getPinItemRequest(intent)
            val info = req?.shortcutInfo
            if (req != null && info != null && req.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT &&
                req.isValid && req.accept()) {
                val label = (info.shortLabel ?: info.longLabel ?: info.`package`).toString()
                Shortcuts.add(this, info.`package`, info.id, label)
                val key = Shortcuts.key(info.`package`, info.id)
                val pinned = key in ThemeManager.pins(this) || ThemeManager.togglePin(this, key)
                Toast.makeText(this, if (pinned) t("{0} added to Home", label) else t("{0} added to Apps (Home is full)", label), Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }
}

/** Starts a stored shortcut; only the default launcher may do this. */
class ShortcutLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("pkg")
        val id = intent.getStringExtra("id")
        val ok = pkg != null && id != null && Build.VERSION.SDK_INT >= 25 && runCatching {
            (getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps).startShortcut(pkg, id, null, null, Process.myUserHandle())
        }.isSuccess
        if (!ok) Toast.makeText(this, t("This shortcut is gone, or Liliput is not the default home app"), Toast.LENGTH_LONG).show()
        finish()
    }
}
