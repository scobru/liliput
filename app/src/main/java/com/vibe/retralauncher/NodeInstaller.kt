package com.vibe.retralauncher

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Installs Freenet Android Node from its latest GitHub release without leaving Liliput: Liliput downloads the APK
 * and hands it to Android's package installer. Android still asks the user, every time (and once, to let Liliput
 * install apps); it also checks the APK's signature, so an update only installs over the same developer's app.
 */
object NodeInstaller {
    private const val RELEASES_API = "https://api.github.com/repos/HostFat/freenet-android-node/releases/latest"
    private const val ACTION = "com.vibe.retralauncher.NODE_INSTALLED"

    class Apk(val tag: String, val name: String, val url: String, val sha256: String?)

    /** The latest release's APK for this phone (blocking: call off the main thread). */
    fun latest(): Apk {
        val rel = JSONObject(Net.get(RELEASES_API))
        val assets = rel.getJSONArray("assets")
        val all = (0 until assets.length()).map { assets.getJSONObject(it) }
        val i = FreenetMath.pickApk(all.map { it.getString("name") }, Build.SUPPORTED_ABIS.toList())
            ?: throw IllegalStateException("No APK in release ${rel.optString("tag_name")}")
        val a = all[i]
        val digest = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
        return Apk(rel.optString("tag_name"), a.getString("name"), a.getString("browser_download_url"), digest)
    }

    /** Downloads [apk] into the cache, checking GitHub's SHA-256 when the release lists one (blocking). */
    fun download(c: Context, apk: Apk, progress: (Int) -> Unit): File {
        val out = File(c.cacheDir, "freenet-node.apk")
        val conn = URL(apk.url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", "Liliput-launcher")
        try {
            if (conn.responseCode !in 200..299) throw java.io.IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var last = -1
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != last) { last = pct; progress(pct) }
                    }
                }
            }
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (apk.sha256 != null && !got.equals(apk.sha256, ignoreCase = true)) {
                out.delete()
                throw SecurityException("Download damaged or changed (SHA-256 does not match the release)")
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    /** Whether Android lets Liliput install apps; if not, the user allows it once in system settings. */
    fun allowed(c: Context) = Build.VERSION.SDK_INT < 26 || c.packageManager.canRequestPackageInstalls()

    fun openPermission(a: Activity) = a.startActivity(
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${a.packageName}")))

    /** Hands [apk] to Android's installer; [NodeInstallReceiver] shows the confirmation and the result. */
    fun install(c: Context, apk: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { input -> s.openWrite("node.apk", 0, apk.length()).use { input.copyTo(it); s.fsync(it) } }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val done = PendingIntent.getBroadcast(c, id, Intent(c, NodeInstallReceiver::class.java).setAction(ACTION), flags)
            s.commit(done.intentSender)
        }
    }
}

/** Installer callbacks: shows Android's "Install?" screen, then the outcome. */
class NodeInstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> {
                File(c.cacheDir, "freenet-node.apk").delete()
                Toast.makeText(c, "Freenet Node installed. Open it and start the node.", Toast.LENGTH_LONG).show()
            }
            else -> Toast.makeText(c, "Not installed: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"), Toast.LENGTH_LONG).show()
        }
    }
}
