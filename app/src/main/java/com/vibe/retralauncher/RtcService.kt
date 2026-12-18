package com.vibe.retralauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.system.Os
import net.mkg20001.libp2p_rtc.NodeLib
import org.json.JSONArray
import java.io.File
import java.security.SecureRandom

/**
 * Liliput's call node: libp2p-rtc's rtc-node (librtc_node.so) in its own process (`:rtc`), because a loaded library
 * cannot be unloaded and the node runs once per process. CallService starts it and stops it. Like any rtc-node it
 * relays for others once it is reachable from the internet, unless the Relay setting is off (`--is-relay false`).
 * Clients (the engine's calls.js) connect to ws://127.0.0.1:7701/v3 with [token], which only Liliput knows.
 */
class RtcService : Service() {
    companion object {
        private const val PORT = 7701
        const val URL = "ws://127.0.0.1:$PORT/v3"

        fun available(c: Context) = File(c.applicationInfo.nativeLibraryDir, "librtc_node.so").isFile

        /** The node's `--token` (and admin token): read by both processes, made once. */
        @Synchronized
        fun token(c: Context): String {
            val f = File(c.noBackupFilesDir, "rtc-token")
            if (!f.isFile) {
                val tmp = File(c.noBackupFilesDir, "rtc-token.tmp")
                tmp.writeText(ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) })
                tmp.renameTo(f)
            }
            return f.readText()
        }

        fun start(c: Context) {
            val i = Intent(c, RtcService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) = c.stopService(Intent(c, RtcService::class.java))
    }

    @Volatile private var started = false
    @Volatile private var loaded = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground()
        if (!started) {
            started = true
            Thread(::runNode, "rtc-node").start()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (loaded) NodeLib.stop()
        super.onDestroy()
    }

    private fun runNode() {
        try {
            val dir = File(noBackupFilesDir, "rtc").apply { mkdirs() }
            val log = File(dir, "node.log")
            if (log.length() > 1_000_000) log.delete()
            val token = token(this)
            // no crash reports to libp2p-rtc's Sentry, no lag reports: nothing leaves the phone but the calls
            Os.setenv("RTC_NODE_ARGS", JSONArray(listOf("--state-dir", File(dir, "state").path, "--ws-listen", "127.0.0.1:$PORT",
                "--token", token, "--admin-token", token, "--crash-reports", "false", "--report", "false") +
                (if (CallService.relay(this)) emptyList() else listOf("--is-relay", "false"))).toString(), true)
            Os.setenv("RTC_NODE_LOG", log.path, true)
            Os.setenv("NO_COLOR", "1", true)
            Os.setenv("HOME", filesDir.path, true)
            Os.setenv("TMPDIR", cacheDir.path, true)
            System.loadLibrary("rtc_node")
            loaded = true
            NodeLib.run(applicationContext)
        } catch (e: Throwable) {
            android.util.Log.w("Liliput", "rtc-node did not start", e)
        } finally {
            // the next start needs a fresh process (the library runs once per process)
            stopSelf()
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MessagesActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("calls", "Calls", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "calls")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        val n = builder.setSmallIcon(R.drawable.ic_launcher).setContentTitle("Liliput calls on")
            .setContentText("Call node" + if (CallService.relay(this)) ", relaying when reachable" else "").setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(6, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(6, n)
    }
}
