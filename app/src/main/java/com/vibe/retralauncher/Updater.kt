package com.vibe.retralauncher

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update from GitHub Releases: the APK of the same edition (lite or full), streamed into a PackageInstaller
 * session. Android shows its own confirmation and only accepts it if it is signed like the installed app.
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/scobru/liliput/releases/latest"

    data class Release(val tag: String, val apkUrl: String, val size: Long)

    /** The latest release if it is newer than this build, else null. */
    fun check(done: (Result<Release?>) -> Unit) = Net.async({
        val j = JSONObject(Net.get(LATEST))
        val tag = j.getString("tag_name")
        if (!UpdateMath.newer(BuildConfig.VERSION_NAME, tag)) null else {
            val name = UpdateMath.assetName(tag, BuildConfig.NOTIFICATIONS)
            val assets = j.getJSONArray("assets")
            val a = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name") == name }
                ?: error("$name is not in release $tag")
            Release(tag, a.getString("browser_download_url"), a.optLong("size", -1))
        }
    }, done)

    private fun prefs(c: Context) = c.getSharedPreferences("update", Context.MODE_PRIVATE)

    /** The newer release found by the daily check, for Home; null when up to date. */
    fun found(c: Context): String? = prefs(c).getString("tag", null)?.takeIf { UpdateMath.parts(BuildConfig.VERSION_NAME) != null && UpdateMath.newer(BuildConfig.VERSION_NAME, it) }

    /** Asks GitHub once a day (again after an hour if it fails); [changed] runs when there is a newer release. */
    fun checkDaily(c: Context, changed: () -> Unit) {
        if (UpdateMath.parts(BuildConfig.VERSION_NAME) == null) return // a test build: every release would look newer
        val now = System.currentTimeMillis()
        if (!UpdateMath.due(prefs(c).getLong("next", 0L), now, UpdateMath.DAY)) return
        prefs(c).edit().putLong("next", now + UpdateMath.HOUR).apply()
        check { r ->
            r.onSuccess { rel ->
                prefs(c).edit().putLong("next", now + UpdateMath.DAY).putString("tag", rel?.tag).apply()
                if (rel != null) changed()
            }
        }
    }

    /** False (and the system page to allow it opened) when Android does not let Liliput install apps yet. */
    fun canInstall(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < 26 || activity.packageManager.canRequestPackageInstalls()) return true
        runCatching {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
        }
        return false
    }

    /** Downloads [r] into an install session and commits it; [UpdateReceiver] then shows Android's confirmation. */
    fun install(context: Context, r: Release, done: (Result<Unit>) -> Unit) {
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        Net.async({
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(app.packageName) }
            val id = installer.createSession(params)
            val session = installer.openSession(id)
            try {
                val c = URL(r.apkUrl).openConnection() as HttpURLConnection
                c.connectTimeout = 15_000
                c.readTimeout = 60_000
                c.setRequestProperty("User-Agent", "Liliput-launcher")
                try {
                    if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
                    session.openWrite("liliput.apk", 0, r.size).use { out ->
                        c.inputStream.use { it.copyTo(out, 64 * 1024) }
                        session.fsync(out)
                    }
                } finally {
                    c.disconnect()
                }
                // FLAG_MUTABLE: the installer fills in the status extras
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), flags).intentSender)
                session.close()
            } catch (e: Exception) {
                session.abandon() // no half-written session left behind
                throw e
            }
        }, done)
    }
}

/** The install session's status: Android's confirmation screen, or why it failed. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Toast.makeText(context, context.t("Update failed: {0}",
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "?"), Toast.LENGTH_LONG).show()
        }
    }
}
