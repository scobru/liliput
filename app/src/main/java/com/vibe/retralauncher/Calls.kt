package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Persistent history of Liliput peer-to-peer calls (voice and video), stored in `calls` preferences. */
object CallLog {
    private const val PREFS = "calls"
    private const val KEY = "log"
    private const val KEY_SEEN_MISSED = "seen_missed_ts"
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun fireChange() { main.post { listeners.forEach { it() } } }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(c: Context): List<CallLogMath.CallEntry> {
        val raw = prefs(c).getString(KEY, "[]")
        val a = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val peer = o.optString("peer")
            if (peer.isEmpty()) return@mapNotNull null
            CallLogMath.CallEntry(
                peer = peer,
                media = o.optString("media", "audio"),
                dir = o.optString("dir", "out"),
                ts = o.optLong("ts"),
                reason = o.optString("reason")
            )
        }
    }

    private fun save(c: Context, items: List<CallLogMath.CallEntry>) {
        val a = JSONArray()
        items.take(CallLogMath.CAP).forEach { e ->
            a.put(JSONObject().put("peer", e.peer).put("media", e.media).put("dir", e.dir).put("ts", e.ts).put("reason", e.reason))
        }
        prefs(c).edit().putString(KEY, a.toString()).apply()
    }

    fun record(c: Context, peer: String, media: String, dir: String, reason: String = "") {
        if (peer.isBlank()) return
        val next = CallLogMath.add(list(c), CallLogMath.CallEntry(peer, media, dir, System.currentTimeMillis(), reason))
        save(c, next)
        fireChange()
    }

    fun remove(c: Context, index: Int) {
        val cur = list(c).toMutableList()
        if (index in cur.indices) {
            cur.removeAt(index)
            save(c, cur)
            fireChange()
        }
    }

    fun clear(c: Context) {
        prefs(c).edit().remove(KEY).apply()
        fireChange()
    }

    fun unreadMissedCount(c: Context): Int {
        val seen = prefs(c).getLong(KEY_SEEN_MISSED, 0L)
        return list(c).count { it.dir == "missed" && it.ts > seen }
    }

    fun markMissedSeen(c: Context) {
        val hadUnread = unreadMissedCount(c) > 0
        prefs(c).edit().putLong(KEY_SEEN_MISSED, System.currentTimeMillis()).apply()
        if (hadUnread) fireChange()
    }

    fun savedRadicaPeople(c: Context): List<Pair<String, String>> {
        val a = runCatching { JSONArray(c.getSharedPreferences("radica", Context.MODE_PRIVATE).getString("people", "[]")) }.getOrNull()
            ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val key = o.optString("key")
            val name = o.optString("name")
            if (key.isNotBlank()) key to name.ifBlank { RadicaMath.short(key) } else null
        }
    }

    fun personName(c: Context, key: String): String {
        val saved = savedRadicaPeople(c).firstOrNull { it.first == key }?.second
        return saved ?: RadicaMath.short(key)
    }
}

/**
 * Calls: dedicated voice & video calling app over Freenet + libp2p-rtc.
 * Keeps call history, contact shortcuts, active call banner, and background/relay toggles.
 */
class CallsActivity : LcdScreen() {
    override val screenTitle = "Calls"
    override val needsNode = true
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var conversations: JSONArray? = null
    private var refreshed = false
    private val names = HashMap<String, String>()
    private var busy: String? = null
    private var error: String? = null
    private var holding = false
    private var targetText = ""
    private var targetField: android.widget.EditText? = null

    override fun headerRight() = MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        conversations = MessagesCache.loadRaw(this, MessagesKey.number(this)).optJSONArray("convs")
        if (CallService.possible(this)) {
            holding = true
            CallService.hold(this)
        }
    }

    override fun onResume() {
        CallLog.markMissedSeen(this)
        super.onResume()
        if (holding) CallService.send(this, null)
        else if (CallService.possible(this)) {
            holding = true
            CallService.hold(this)
        }
    }

    override fun build() {
        targetField?.let { targetText = it.text.toString() }
        val who = MessagesKey.who(this)
        if (who == null) {
            val box = Lcd.box(this, p, t("Your number"))
            box.addView(Lcd.wrapped(this, t("Calls need a Freenet number: your identity on Freenet. Make one, import a key or use your Viso persona in Settings, Identity."), p.fg))
            box.addView(Lcd.keyRow(this, p, listOf(t("Identity")), 15f) { startActivity(Intent(this, IdentityActivity::class.java)) })
            add(box)
            return
        }

        if (!RtcService.available(this)) {
            val box = Lcd.box(this, p, t("Calls unavailable"))
            box.addView(Lcd.wrapped(this, t("The peer-to-peer call node is not included in this build."), p.dim))
            add(box)
            return
        }

        val cur = CallService.state
        val st = cur.optString("state", "idle")
        if (st != "idle") {
            val peer = cur.optString("peer")
            val media = cur.optString("media", "audio")
            val label = when (st) {
                "incoming" -> if (media == "video") t("Incoming video call: {0}", nameOf(peer)) else t("Incoming call: {0}", nameOf(peer))
                "ringing" -> t("Calling {0}…", nameOf(peer))
                else -> if (media == "video") t("Active video call: {0}", nameOf(peer)) else t("Active call: {0}", nameOf(peer))
            }
            val activeBox = Lcd.box(this, p, t("On call"))
            activeBox.addView(Lcd.row(this, p, label, t("Open >")) {
                startActivity(Intent(this, CallActivity::class.java))
            })
            add(activeBox)
        }

        val newCall = Lcd.box(this, p, t("New call"))
        val input = Lcd.input(this, p, t("Number or Radica link")).apply { setText(targetText) }
        targetField = input
        newCall.addView(input)
        newCall.addView(Lcd.keyRow(this, p, listOf(t("Voice"), t("Video")), 15f) { key ->
            targetText = input.text.toString()
            val peer = RadicaMath.ownerKey(targetText)
            if (peer == null) toast(t("Paste a 64-character number"))
            else CallActivity.start(this, peer, if (key == t("Video")) "video" else "audio")
        })
        add(newCall)

        val recent = CallLog.list(this)
        val recBox = Lcd.box(this, p, t("Recent calls"))
        if (recent.isEmpty()) {
            recBox.addView(Lcd.wrapped(this, t("No calls yet."), p.dim))
        } else {
            recent.take(30).forEachIndexed { idx, entry ->
                val title = "${nameOf(entry.peer).take(20)} · ${t(CallLogMath.directionLabel(entry.dir, entry.media))}"
                val whenStr = RadicaMath.date(entry.ts).takeLast(11)
                recBox.addView(Lcd.row(this, p, title, "$whenStr >") { recentMenu(idx, entry) })
            }
            recBox.addView(Lcd.keyRow(this, p, listOf(t("Clear history")), 14f) {
                Lcd.confirm(this, t("Clear all recent calls?")) { CallLog.clear(this); render() }
            })
        }
        add(recBox)

        val peopleBox = Lcd.box(this, p, t("Contacts & chats"))
        if ((conversations == null || !refreshed) && busy == null && error == null) {
            root.post { if (busy == null && (conversations == null || !refreshed)) refreshConversations(who) }
        }
        val peopleMap = LinkedHashMap<String, String>()
        CallLog.savedRadicaPeople(this).forEach { (k, n) -> peopleMap[k] = n }
        conversations?.let { convs ->
            for (i in 0 until convs.length()) {
                val c = convs.getJSONObject(i)
                val k = c.optString("peer")
                if (k.isNotBlank()) {
                    val n = c.optString("name").takeIf { it.isNotBlank() }
                    if (n != null) names[k] = n
                    if (!peopleMap.containsKey(k)) peopleMap[k] = nameOf(k)
                }
            }
        }
        if (peopleMap.isEmpty()) {
            peopleBox.addView(Lcd.wrapped(this, t("No saved Radica contacts or conversations yet."), p.dim))
        } else {
            peopleMap.entries.forEach { (k, name) ->
                peopleBox.addView(Lcd.row(this, p, name.take(24), t("Call >")) { peerMenu(k, name) })
            }
        }
        peopleBox.addView(Lcd.keyRow(this, p, listOf(t("Refresh")), 15f) { refreshConversations(who) })
        add(peopleBox)

        val settingsBox = Lcd.box(this, p, t("Call settings"))
        val bg = CallService.background(this)
        val relay = CallService.relay(this)
        settingsBox.addView(Lcd.wrapped(this,
            (if (bg) t("Liliput rings for calls and tells you about new messages even when closed. ") else t("Calls ring while Calls or Messages is open. ")) +
                (if (relay) t("Your phone relays calls for others when reachable from the internet.") else t("Your phone does not relay for others.")),
            p.dim, 14f))
        val bgLbl = if (bg) t("Background: on") else t("Background: off")
        val relayLbl = if (relay) t("Relay: on") else t("Relay: off")
        settingsBox.addView(Lcd.keyRow(this, p, listOf(bgLbl, relayLbl), 15f) { k ->
            if (k == bgLbl) {
                CallService.setBackground(this, !bg)
                if (!bg) { askBatteryExemption(); MessageNotice.askToNotify(this) }
            } else {
                CallService.setRelay(this, !relay)
                toast(t("The relay setting applies the next time calls start"))
            }
            render()
        })
        val me = MessagesKey.number(this).orEmpty()
        if (me.isNotEmpty()) {
            settingsBox.addView(Lcd.keyRow(this, p, listOf(t("Share number"), t("Identity")), 14f) { k ->
                if (k == t("Share number")) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, t("My Liliput number (Radica key): {0}", me)), t("Share your number")))
                else startActivity(Intent(this, IdentityActivity::class.java))
            })
        }
        add(settingsBox)

        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    private fun recentMenu(idx: Int, entry: CallLogMath.CallEntry) {
        val items = arrayOf(t("Voice call"), t("Video call"), t("Messages"), t("Remove"))
        AlertDialog.Builder(this).setTitle(nameOf(entry.peer)).setItems(items) { _, which ->
            when (which) {
                0 -> CallActivity.start(this, entry.peer, "audio")
                1 -> CallActivity.start(this, entry.peer, "video")
                2 -> startActivity(Intent(this, MessagesActivity::class.java).putExtra("peer", entry.peer))
                else -> { CallLog.remove(this, idx); render() }
            }
        }.show()
    }

    private fun peerMenu(key: String, name: String) {
        val items = arrayOf(t("Voice call"), t("Video call"), t("Messages"))
        AlertDialog.Builder(this).setTitle(name).setItems(items) { _, which ->
            when (which) {
                0 -> CallActivity.start(this, key, "audio")
                1 -> CallActivity.start(this, key, "video")
                else -> startActivity(Intent(this, MessagesActivity::class.java).putExtra("peer", key))
            }
        }.show()
    }

    private fun refreshConversations(who: JSONObject) {
        refreshed = true
        busy = t("Loading contacts…"); error = null; render()
        engine.call("conversations", JSONArray().put(who)) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess {
                conversations = JSONArray(it).also { arr -> MessagesCache.saveConversations(this, MessagesKey.number(this), arr) }
            }.onFailure { error = t("{0}. Is the Freenet node running? (Freenet app, Node)", it.message) }
            render()
        }
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        runCatching { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
    }

    private fun nameOf(k: String) = names[k] ?: CallLog.personName(this, k)

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        if (holding) CallService.release(this)
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }
}
