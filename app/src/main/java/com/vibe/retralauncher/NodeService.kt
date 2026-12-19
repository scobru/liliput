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
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Liliput's own Freenet node: the official freenet-core binary (packaged as libfreenet.so, so Android extracts it
 * where it may run) started as a child process while this foreground service lives. Client API on 127.0.0.1:7509.
 */
class NodeService : Service() {
    companion object {
        private const val PORT = 7509
        private const val INDEX = "https://freenet.org/keys/gateways.toml"
        /** freenet-core's own fallback gateways (crates/core/src/config.rs, FALLBACK_GATEWAYS). */
        private val FALLBACK = listOf(
            "gw1.freenet.org:31337" to "25836988b1d2449f7971a3c553dc896619a170d9c6ad46e75c2443778d70585a",
            "gw2.freenet.org:31338" to "a7e93b2b0f6c353a66a115b618547bcb739353f4640f1431cae91833beaf690c",
            "gw3.freenet.org:31336" to "0d4a65d85b0772d46878668ecbad74332aa599dbea947969eb6c99def5adbb62",
        )
        private val KEY = Regex("^\\s*([0-9a-fA-F]{64}|[1-9A-HJ-NP-Za-km-z]{43,44})\\s*$")

        @Volatile var running = false
            private set
        /** What the node is doing or why it stopped, for the Freenet screen. */
        @Volatile var detail = ""
            private set

        private fun binary(c: Context) = File(c.applicationInfo.nativeLibraryDir, "libfreenet.so")

        /** This APK carries the node for this phone (arm64 only). */
        fun available(c: Context) = binary(c).isFile

        fun start(c: Context) {
            val i = Intent(c, NodeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) = c.stopService(Intent(c, NodeService::class.java))
    }

    @Volatile private var proc: Process? = null
    @Volatile private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground()
        if (!running) {
            running = true
            stopping = false
            Thread(::runNode, "freenet-node").start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopping = true
        proc?.destroy()
        super.onDestroy()
    }

    private fun runNode() {
        try {
            if (portBusy()) { detail = t("Another Freenet node already answers on {0}", PORT); return }
            val root = File(filesDir, "node").apply { mkdirs() }
            val config = File(root, "config").apply { mkdirs() }
            detail = t("Fetching the gateway list…")
            writeGateways(root, File(config, "gateways.toml"))
            if (stopping) return
            val b = ProcessBuilder(binary(this).path, "network",
                "--config-dir", config.path, "--data-dir", File(root, "data").path, "--log-dir", File(root, "logs").path,
                "--ws-api-address", "127.0.0.1", "--ws-api-port", "$PORT",
                "--disable-auto-update", "--skip-load-from-network")
                .directory(root).redirectErrorStream(true)
            b.environment().apply {
                put("HOME", root.path)
                put("XDG_CONFIG_HOME", config.path)
                put("XDG_DATA_HOME", root.path)
                put("XDG_CACHE_HOME", cacheDir.path)
                put("TMPDIR", cacheDir.path)
            }
            val p = b.start()
            proc = p
            if (stopping) p.destroy()
            detail = t("Starting…")
            // drain the output (a full pipe would block the node) and keep its last line for the screen
            p.inputStream.bufferedReader().forEachLine { line -> if (line.isNotBlank()) detail = line.take(160) }
            val code = p.waitFor()
            detail = if (stopping) t("Stopped") else t("Node stopped (exit {0}): {1}", code, detail)
        } catch (e: Exception) {
            detail = t("Could not start the node: {0}", e.message)
        } finally {
            proc = null
            running = false
            if (!stopping) stopSelf()
        }
    }

    /**
     * gateways.toml with IP addresses and local key files: from freenet.org's index when it answers, else the one saved
     * last time, else freenet-core's fallback list.
     */
    private fun writeGateways(root: File, out: File) {
        val keys = File(root, "keys").apply { mkdirs() }
        fun keyFile(name: String, text: String): String {
            require(KEY.matches(text)) { "bad gateway key $name" }
            return File(keys, File(name).name).apply { writeText(text.trim()) }.path
        }
        fun resolve(host: String): String? = runCatching {
            InetAddress.getAllByName(host).let { a -> (a.firstOrNull { it is Inet4Address } ?: a.first()).hostAddress }
        }.getOrNull()
        val fresh = runCatching {
            val index = Net.get(INDEX)
            val paths = FreenetMath.gatewayKeyPaths(index)
            require(paths.isNotEmpty()) { "empty gateway index" }
            val local = paths.associateWith { keyFile(it, Net.get("https://freenet.org/" + it.trimStart('/'))) }
            FreenetMath.localGateways(index, { local.getValue(it) }, ::resolve)
        }.getOrNull()
        when {
            fresh != null -> out.writeText(fresh)
            out.isFile -> Unit // offline: the list from last time
            else -> out.writeText(FreenetMath.gatewaysToml(FALLBACK.mapNotNull { (addr, key) ->
                val host = addr.substringBeforeLast(':')
                resolve(host)?.let { "$it:${addr.substringAfterLast(':')}" to keyFile("${host.substringBefore('.')}.pub", key) }
            }.ifEmpty { throw IllegalStateException("no network: cannot reach any Freenet gateway") }))
        }
    }

    private fun portBusy() = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", PORT), 500) } }.isSuccess

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(this, 0, Intent(this, FreenetActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("node", t("Freenet node"), NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "node")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        val n = builder.setSmallIcon(R.drawable.ic_launcher).setContentTitle(t("Freenet node running"))
            .setContentText(t("Liliput's node, on this phone")).setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(5, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(5, n)
    }
}
