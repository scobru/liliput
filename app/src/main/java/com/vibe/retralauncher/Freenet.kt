package com.vibe.retralauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Freenet: dApps served by a Freenet node, opened inside Liliput. The node itself runs in the
 * Freenet Android Node app (or on another computer reachable through a VPN).
 */
/** The Freenet node Liliput talks to: its address and whether it answers. */
object FreenetNode {
    const val APP = "org.freenet.androidnode" // Freenet Android Node
    private var upAt = 0L

    fun address(c: android.content.Context): String =
        c.getSharedPreferences("freenet", android.content.Context.MODE_PRIVATE).getString("node", FreenetMath.DEFAULT_NODE)!!

    /** Answered in the last 30 s: screens opened one after another need not ask again. */
    fun recentlyUp() = android.os.SystemClock.elapsedRealtime() - upAt < 30_000

    /** Any HTTP answer on the node's port means it is up. */
    fun probe(c: android.content.Context, done: (Boolean) -> Unit) {
        val node = address(c)
        Net.async({
            val conn = URL("http://$node/").openConnection() as HttpURLConnection
            conn.connectTimeout = 2000; conn.readTimeout = 2000
            try { conn.responseCode } finally { conn.disconnect() }
        }) { r ->
            upAt = if (r.isSuccess) android.os.SystemClock.elapsedRealtime() else 0L
            done(r.isSuccess)
        }
    }
}

class FreenetActivity : LcdScreen() {
    override val screenTitle = "Freenet"
    private val prefs by lazy { getSharedPreferences("freenet", MODE_PRIVATE) }
    private var status = "checking…"
    private var installing: String? = null

    companion object {
        const val NODE_APP = FreenetNode.APP

        /** Starter list: Radica, plus the dApps Freenet Android Node lists. */
        val defaults = listOf(
            "Radica" to "Ex88TLL48HQPA6CuYQuhc2zKFjcEdUeHbreNBrfVL2Sw",
            "River Chat" to "raAqMhMG7KUpXBU2SxgCQ3Vh4PYjttxdSWd9ftV7RLv",
            "Freenet Mail" to "122f6AR7PyF8d8mhczuNQM4xrLtBf5t8g2iB7PEVT7KC",
            "Fora" to "BvbQPohf6micoP1CBneuhNoZUBMToy6UqW4AzodyaLMW",
            "FreePinion" to "9ji1n5Pnuhje4k4GtsyW33tMp4CGGkhLAM6KCPCAQVrY",
            "Delta" to "EqJ5YpEEV3XLqEvKWLQHFhGAac2qXzSUoE6k2zbdnXBr",
            "Atlas" to "771DvtPMwt2PumPyrFvsz7fpvU1gogcmb5qtS1yYEEH9",
            "Ghostkey Vault" to "DLog47hEsrtuGT4N5XCeMBG45m4n1aWM89tBZXue2E1N",
            "Contracts Radar" to "5cdjJ85tJ7VGrLbHEvofxtyrAowsTyXuj4UZ7ZjQ2QnL",
            // scobru dApps and the Radica ecosystem (radica/ui/src/ecosystem.ts, scobru.github.io/links)
            "Orto" to "9eBjDkH6ZXA6ehUyWBBjT6Xg4tQE4ALZjSsgXERds4yZ",
            "Viso" to "GzHy3jnEtj26EoGqMsBpoawcY378hK9kp91rTcNYiAac",
            "FreeTunes" to "HiAQ4ucHkDKw6ShMa9ipX73h9XxdyGD5cN2DSW78Mqev",
            "FreePolls" to "9x8dZTsykTPC8n8LxDgwdvAocnqGaw8VVWutdjFggE2a",
            "FreeNames" to "CDC7PTxNxfaNnJ3RJs8UrNHTScpT2NTujhvUiwirVejE",
            "FreeHole" to "6d7GS576m4QBnsHh6fjdYYJfBZbCkR1W7Cu2xaqa78sp",
            "Freetree" to "4SC5QCzLzKWH9BSFFybivTynfBRkPw3PtXwegjXbPm8x",
            "Fisherman's Horizon" to "GyMDcXWozt4JNAz7mwPSpt9hjNyvijQRe4JhXzPAXPWm",
            "Folio" to "pzYToSx8kK9xZmc1a5A4nvwy1npgcMMedA4xj7cLaqK",
            "Aula" to "GbG8dmva2QsVJMqCnv9iTXwwdbVjKMfZcTRCF94oTUes",
            "FreeSwap" to "DmkoT2bcfsB5PoftnQzdCK2kehThmMVxcMfJGYLRmWye",
            "Mecenate" to "Y5omXUzKFd3crTrq29XvRZpiQyo4faR7mNpYwzkQaJQ",
            "Distant Worlds" to "HT5bH4jbGcJQ67zjmKFcRXiMF366FEVtvosn2498Q4BQ",
            "Asocial Games" to "BhhLhAiMAcZaSEJ31Zwri59D3F3E112DY6w3J51iLJT9",
            "Hive" to "AqiX61ZEVgTVWudkbTqDv8w57vsQ24ZhjytEGVwzas7A",
            "Clover Search" to "933fpshxJ83kA3CAPRqLqqPJge1bbdbZtqLwDAfZsEvN",
            "Clover Reader" to "74GCZ122m8rqodD3NH66jQk6gwYiCQHX9p8H2sfUw2us",
            "Fedlink Portal" to "5XYeLigeakxWuvqwm31ejFjvv1Mb1oKFoEfxY7FWT5TM"
        )
    }

    private fun node() = prefs.getString("node", FreenetMath.DEFAULT_NODE)!!

    override fun headerRight() = status

    override fun onResume() {
        super.onResume()
        probe()
    }

    private fun probe() = FreenetNode.probe(this) { up -> if (!isDestroyed) { status = if (up) "node on" else "node off"; render() } }

    override fun build() {
        val nodeBox = Lcd.box(this, p, "Node")
        val installed = packageManager.getLaunchIntentForPackage(NODE_APP)
        if (status == "node off") {
            nodeBox.addView(Lcd.text(this, if (installed != null) "Not running. Start it in Freenet Node."
                else "Freenet runs in the Freenet Android Node app. Install it, then start the node.", 15f, p.dim))
        }
        installing?.let { nodeBox.addView(Lcd.text(this, it, 15f, p.dim)) }
        nodeBox.addView(Lcd.keyRow(this, p, if (installed != null) listOf("Open Node", "Update", "Check") else listOf("Install Node", "Check"), 15f) { key ->
            when (key) {
                "Check" -> { status = "checking…"; render(); probe() }
                "Open Node" -> installed?.let { startActivity(it) }
                else -> installNode()
            }
        })
        nodeBox.addView(Lcd.row(this, p, "Address", node() + " >") {
            val field = Lcd.input(this, p, FreenetMath.DEFAULT_NODE).apply { setText(node()) }
            android.app.AlertDialog.Builder(this).setTitle("Node address").setView(field)
                .setPositiveButton("Save") { _, _ ->
                    val v = field.text.toString().trim().ifEmpty { FreenetMath.DEFAULT_NODE }
                    prefs.edit().putString("node", v).apply(); status = "checking…"; render(); probe()
                }
                .setNeutralButton("Default") { _, _ -> prefs.edit().remove("node").apply(); render(); probe() }
                .setNegativeButton("Cancel", null).show()
        })
        add(nodeBox)

        val sites = sites()
        val box = Lcd.box(this, p, "dApps")
        for (i in 0 until sites.length()) {
            val s = sites.getJSONObject(i)
            box.addView(Lcd.row(this, p, s.getString("name").take(26), ">") {
                // a dApp is only a blank page without the node
                if (status == "node off") {
                    android.app.AlertDialog.Builder(this).setTitle("Freenet node not running")
                        .setMessage("Start the node first (Node, above), then open ${s.getString("name")}.").setPositiveButton("OK", null).show()
                    return@row
                }
                startActivity(Intent(this, FreenetWebActivity::class.java)
                    .putExtra("name", s.getString("name"))
                    .putExtra("url", FreenetMath.siteUrl(s.getString("key"), node())))
            }.apply {
                setOnLongClickListener {
                    Lcd.confirm(this@FreenetActivity, "Remove ${s.getString("name")}?") { sites.remove(i); saveSites(sites); render() }
                    true
                }
            })
        }
        box.addView(Lcd.text(this, "Long-press a dApp to remove it", 13f, p.dim))
        add(box)

        val addBox = Lcd.box(this, p, "Add a dApp")
        val name = Lcd.input(this, p, "Name")
        val key = Lcd.input(this, p, "Contract key or link")
        addBox.addView(name)
        addBox.addView(key, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Lcd.dp(this@FreenetActivity, 6) })
        addBox.addView(Lcd.keyRow(this, p, listOf("Add", "Restore list"), 15f) { k ->
            if (k == "Restore list") { prefs.edit().remove("sites").apply(); render(); return@keyRow }
            val stored = FreenetMath.storedKey(key.text.toString())
            if (stored == null) { Toast.makeText(this, "Paste a contract key or a /v1/contract/web/ link", Toast.LENGTH_SHORT).show(); return@keyRow }
            sites.put(JSONObject().put("name", name.text.toString().trim().ifEmpty { stored.takeLast(8) }).put("key", stored))
            saveSites(sites); render()
        })
        add(addBox)
    }

    /** Latest Freenet Android Node from GitHub, downloaded here and handed to Android's installer. */
    private fun installNode() {
        if (installing != null) return
        if (!NodeInstaller.allowed(this)) {
            android.app.AlertDialog.Builder(this)
                .setMessage("To install Freenet Node, allow Liliput to install apps (once). Then come back and press Install again.")
                .setPositiveButton("Allow") { _, _ -> NodeInstaller.openPermission(this) }
                .setNegativeButton("Cancel", null).show()
            return
        }
        installing = "Looking for the latest release…"; render()
        Net.async({
            val apk = NodeInstaller.latest()
            NodeInstaller.download(this, apk) { pct ->
                if (pct % 5 == 0) runOnUiThread { installing = "Downloading ${apk.tag}… " + (if (pct >= 0) "$pct%" else ""); render() }
            }
        }) { r ->
            installing = null
            r.mapCatching { NodeInstaller.install(this, it) }
                .onFailure { Toast.makeText(this, "Could not install Freenet Node: ${it.message}", Toast.LENGTH_LONG).show() }
            render()
        }
    }

    private fun sites(): JSONArray = prefs.getString("sites", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
        ?: JSONArray().apply { defaults.forEach { (n, k) -> put(JSONObject().put("name", n).put("key", k)) } }

    private fun saveSites(a: JSONArray) = prefs.edit().putString("sites", a.toString()).apply()
}

/** One dApp full screen, under a thin LCD title bar. */
class FreenetWebActivity : Activity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled") // dApps are JavaScript apps; no native bridge is exposed to them.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        window.decorView.setBackgroundColor(p.bg)
        val url = intent.getStringExtra("url") ?: return finish()
        val origin = Uri.parse(url).let { "${it.scheme}://${it.authority}" }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Lcd.dp(this@FreenetWebActivity, 10)
            setPadding(pad, pad, pad, 0)
        }
        root.addView(Lcd.header(this, p, intent.getStringExtra("name") ?: "Freenet", "reload").apply {
            (this as ViewGroup).getChildAt(1).setOnClickListener { web?.reload() }
        })
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            // dApps like FreeTunes start playback after fetching audio from the network, past the tap's gesture window.
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                // Pages of the node stay here; anything else opens in the browser.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val target = request.url.toString()
                    if (target.startsWith(origin)) return false
                    Calls.open(this@FreenetWebActivity, Intent(Intent.ACTION_VIEW, request.url))
                    return true
                }
            }
            loadUrl(url)
        }
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            .apply { topMargin = Lcd.dp(this@FreenetWebActivity, 4) })
        setContentView(root)
    }

    override fun onBackPressed() {
        if (web?.canGoBack() == true) web?.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }
}
