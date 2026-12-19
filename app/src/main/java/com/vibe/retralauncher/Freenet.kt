package com.vibe.retralauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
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
 * Freenet: dApps served by a Freenet node, opened inside Liliput. The node runs in Liliput itself
 * ([NodeService]), or on another computer reachable through a VPN (Address).
 */
/** The Freenet node Liliput talks to: its address and whether it answers. */
object FreenetNode {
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

/** Direct APK downloads for the full native Android apps (Radica and Radica Messenger). */
object NativeApps {
    const val RADICA_APK = "https://github.com/scobru/radica/releases/latest/download/radica-android.apk"
    const val MESSENGER_APK = "https://github.com/scobru/radica/releases/latest/download/radica-messenger-android.apk"

    fun open(a: Activity, url: String) = Calls.open(a, Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    fun buildBox(screen: LcdScreen, p: ThemeManager.Palette): View {
        val box = Lcd.box(screen, p, screen.t("Native apps"))
        box.addView(Lcd.wrapped(screen, screen.t("Want the full native Android apps? Download their APKs directly from GitHub."), p.dim, 14f))
        listOf(
            screen.t("Radica (APK)") to RADICA_APK,
            screen.t("Radica Messenger (APK)") to MESSENGER_APK
        ).forEach { (label, url) ->
            box.addView(Lcd.row(screen, p, label, screen.t("download >")) { open(screen, url) })
        }
        return box
    }
}

class FreenetActivity : LcdScreen() {
    override val screenTitle = "Freenet"
    private val prefs by lazy { getSharedPreferences("freenet", MODE_PRIVATE) }
    private var statusState = "checking" // checking, starting, on, off
    private val tick = android.os.Handler(android.os.Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() { probe(); tick.postDelayed(this, 3000) }
    }

    companion object {
        /** Starter list: Radica, plus well-known Freenet dApps. */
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

    override fun headerRight() = when (statusState) {
        "on" -> t("node on")
        "off" -> t("node off")
        "starting" -> t("starting…")
        else -> t("checking…")
    }

    override fun onResume() {
        super.onResume()
        tick.post(refresh) // the node takes a while to start: keep its status current while this screen shows
    }

    override fun onPause() {
        tick.removeCallbacks(refresh)
        super.onPause()
    }

    private var shown = ""

    /** Re-renders only when something changed, so a 3 s refresh does not wipe what is being typed below. */
    private fun probe() = FreenetNode.probe(this) { up ->
        if (isDestroyed) return@probe
        statusState = if (up) "on" else "off"
        val now = "$statusState ${NodeService.running} ${if (NodeService.running) "" else NodeService.detail}"
        if (now != shown) { shown = now; render() }
    }

    override fun build() {
        val nodeBox = Lcd.box(this, p, t("Node"))
        val own = NodeService.available(this)
        if (NodeService.running || statusState == "off") {
            nodeBox.addView(Lcd.wrapped(this, when {
                NodeService.running -> if (statusState == "on") t("Running on this phone.") else t("Starting… (the first start takes a minute)")
                !own -> t("This phone cannot run Liliput's node (it needs a 64-bit ARM phone). Set the address of a node on another computer.")
                else -> NodeService.detail.ifEmpty { t("Not running. Start runs a Freenet node inside Liliput.") }
            }, p.dim, 15f))
        }
        val keys = buildList {
            if (own) add(if (NodeService.running) t("Stop") else t("Start"))
            add(t("Check"))
        }
        nodeBox.addView(Lcd.keyRow(this, p, keys, 15f) { key ->
            when (key) {
                t("Start") -> { NodeService.start(this); statusState = "starting"; render() }
                t("Stop") -> { NodeService.stop(this); statusState = "checking"; render(); probe() }
                else -> { statusState = "checking"; render(); probe() }
            }
        })
        nodeBox.addView(Lcd.row(this, p, t("Address"), node() + " >") {
            val field = Lcd.input(this, p, FreenetMath.DEFAULT_NODE).apply { setText(node()) }
            android.app.AlertDialog.Builder(this).setTitle(t("Node address")).setView(field)
                .setPositiveButton(t("Save")) { _, _ ->
                    val v = field.text.toString().trim().ifEmpty { FreenetMath.DEFAULT_NODE }
                    prefs.edit().putString("node", v).apply(); statusState = "checking"; render(); probe()
                }
                .setNeutralButton(t("Default")) { _, _ -> prefs.edit().remove("node").apply(); render(); probe() }
                .setNegativeButton(t("Cancel"), null).show()
        })
        add(nodeBox)

        val sites = sites()
        val box = Lcd.box(this, p, t("dApps"))
        for (i in 0 until sites.length()) {
            val s = sites.getJSONObject(i)
            box.addView(Lcd.row(this, p, s.getString("name").take(26), ">") {
                // a dApp is only a blank page without the node
                if (statusState == "off") {
                    android.app.AlertDialog.Builder(this).setTitle(t("Freenet node not running"))
                        .setMessage(t("Start the node first (Node, above), then open {0}.", s.getString("name"))).setPositiveButton(t("OK"), null).show()
                    return@row
                }
                startActivity(Intent(this, FreenetWebActivity::class.java)
                    .putExtra("name", s.getString("name"))
                    .putExtra("url", FreenetMath.siteUrl(s.getString("key"), node())))
            }.apply {
                setOnLongClickListener {
                    Lcd.confirm(this@FreenetActivity, t("Remove {0}?", s.getString("name"))) { sites.remove(i); saveSites(sites); render() }
                    true
                }
            })
        }
        box.addView(Lcd.text(this, t("Long-press a dApp to remove it"), 13f, p.dim))
        add(box)

        val addBox = Lcd.box(this, p, t("Add a dApp"))
        val name = Lcd.input(this, p, t("Name"))
        val key = Lcd.input(this, p, t("Contract key or link"))
        addBox.addView(name)
        addBox.addView(key, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Lcd.dp(this@FreenetActivity, 6) })
        addBox.addView(Lcd.keyRow(this, p, listOf(t("Add"), t("Restore list")), 15f) { k ->
            if (k == t("Restore list")) { prefs.edit().remove("sites").apply(); render(); return@keyRow }
            val stored = FreenetMath.storedKey(key.text.toString())
            if (stored == null) { Toast.makeText(this, t("Paste a contract key or a /v1/contract/web/ link"), Toast.LENGTH_SHORT).show(); return@keyRow }
            sites.put(JSONObject().put("name", name.text.toString().trim().ifEmpty { stored.takeLast(8) }).put("key", stored))
            saveSites(sites); render()
        })
        add(addBox)
        add(NativeApps.buildBox(this, p))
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
        root.addView(Lcd.header(this, p, intent.getStringExtra("name") ?: "Freenet", t("reload")).apply {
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
