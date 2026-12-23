package com.vibe.retralauncher

import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where the Messages key (the Liliput "number") lives: its own preferences file, left out of every backup.
 * A key made here is just "secret". A Viso persona adds "read" (Radica's app key, for the encryption), "persona"
 * (the number, when it is not the secret's own public key) and "cert" (Viso's signature linking the two).
 */
object MessagesKey {
    const val PREFS = "liliput_key"
    private val FIELDS = listOf("sk" to "secret", "rk" to "read", "persona" to "persona")

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun secret(c: Context): String? = prefs(c).getString("secret", null)
    fun number(c: Context): String? = prefs(c).getString("public", null)

    /** The identity as the engine takes it: {sk, rk?, persona?, cert?}. */
    fun who(c: Context): JSONObject? {
        val p = prefs(c)
        if (p.getString("secret", null) == null) return null
        val o = JSONObject()
        FIELDS.forEach { (k, pref) -> p.getString(pref, null)?.let { o.put(k, it) } }
        p.getString("cert", null)?.let { o.put("cert", JSONObject(it)) }
        return o
    }

    fun save(c: Context, who: JSONObject, number: String): Boolean {
        val e = prefs(c).edit().clear().putString("public", number)
        FIELDS.forEach { (k, pref) -> who.optString(k).takeIf { it.isNotEmpty() }?.let { e.putString(pref, it) } }
        who.optJSONObject("cert")?.let { e.putString("cert", it.toString()) }
        return e.commit()
    }

    /** What "Copy key" hands out: the bare secret for a key made here, the whole identity for a Viso persona. */
    fun export(c: Context): String? = who(c)?.let { if (it.length() == 1) it.getString("sk") else it.toString() }
}

/** Local search cache of Freenet conversations & loaded messages (no-backup storage). */
object MessagesCache {
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var cachedRaw: JSONObject? = null
    @Volatile private var cachedMe: String? = null
    @Volatile private var cachedUnreadPeerCount: Int = -1
    @Volatile private var cachedUnreadForMe: String? = null

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun fireChange() {
        main.post { listeners.forEach { it() } }
    }

    private fun file(c: Context) = java.io.File(c.noBackupFilesDir, "freenet_msgs.json")

    @Synchronized fun loadRaw(c: Context, me: String?): JSONObject {
        if (me == null) return JSONObject()
        val hit = cachedRaw
        if (hit != null && cachedMe == me) return JSONObject(hit.toString())
        val obj = runCatching { JSONObject(file(c).readText()) }.getOrNull() ?: JSONObject()
        val valid = if (obj.optString("me") == me) obj else JSONObject()
        cachedRaw = valid
        cachedMe = me
        updateUnreadCacheLocked(me, valid)
        return JSONObject(valid.toString())
    }

    @Synchronized private fun writeRaw(c: Context, me: String, obj: JSONObject): Boolean {
        val prevUnread = if (cachedUnreadForMe == me) cachedUnreadPeerCount else -1
        obj.put("me", me)
        cachedRaw = obj
        cachedMe = me
        val nextUnread = updateUnreadCacheLocked(me, obj)
        runCatching {
            val f = file(c)
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeText(obj.toString())
            if (!tmp.renameTo(f)) f.writeText(obj.toString())
        }
        return prevUnread != nextUnread
    }

    @Synchronized private fun updateUnreadCacheLocked(me: String, obj: JSONObject): Int {
        val seen = obj.optJSONObject("seen") ?: return 0.also {
            cachedUnreadPeerCount = 0
            cachedUnreadForMe = me
        }
        val latest = HashMap<String, Long>()
        obj.optJSONArray("convs")?.let { convs ->
            for (i in 0 until convs.length()) {
                val c = convs.optJSONObject(i) ?: continue
                val peer = c.optString("peer").takeIf { it.isNotEmpty() } ?: continue
                val ts = c.optLong("ts")
                latest[peer] = maxOf(latest[peer] ?: 0L, ts)
            }
        }
        obj.optJSONObject("inboxTs")?.let { inbox ->
            val it = inbox.keys()
            while (it.hasNext()) {
                val peer = it.next()
                val ts = inbox.optLong(peer)
                latest[peer] = maxOf(latest[peer] ?: 0L, ts)
            }
        }
        var count = 0
        for ((peer, ts) in latest) {
            if (ts > seen.optLong(peer, 0L)) count++
        }
        cachedUnreadPeerCount = count
        cachedUnreadForMe = me
        return count
    }

    @Synchronized fun unreadCount(c: Context): Int {
        val me = MessagesKey.number(c) ?: return 0
        if (cachedUnreadForMe != me || cachedUnreadPeerCount < 0) loadRaw(c, me)
        return cachedUnreadPeerCount.coerceAtLeast(0)
    }

    @Synchronized fun saveConversations(c: Context, me: String?, convs: JSONArray) {
        if (me == null) return
        val cur = loadRaw(c, me)
        cur.put("convs", convs)
        if (!cur.has("seen")) {
            val seen = JSONObject()
            for (i in 0 until convs.length()) {
                val conv = convs.optJSONObject(i) ?: continue
                val peer = conv.optString("peer").takeIf { it.isNotEmpty() } ?: continue
                seen.put(peer, conv.optLong("ts"))
            }
            cur.put("seen", seen)
        }
        if (writeRaw(c, me, cur)) fireChange()
    }

    @Synchronized fun saveThread(c: Context, me: String?, peer: String, msgs: JSONArray) {
        if (me == null) return
        val cur = loadRaw(c, me)
        val threads = cur.optJSONObject("threads") ?: JSONObject()
        val tail = JSONArray()
        for (i in maxOf(0, msgs.length() - 50) until msgs.length()) tail.put(msgs.getJSONObject(i))
        threads.put(peer, tail)
        cur.put("threads", threads)
        if (writeRaw(c, me, cur)) fireChange()
    }

    @Synchronized fun markPeerSeen(c: Context, me: String?, peer: String, ts: Long = System.currentTimeMillis()) {
        if (me == null || peer.isBlank()) return
        val cur = loadRaw(c, me)
        val seen = cur.optJSONObject("seen") ?: JSONObject().also { cur.put("seen", it) }
        var targetTs = maxOf(seen.optLong(peer, 0L), ts)
        cur.optJSONArray("convs")?.let { convs ->
            for (i in 0 until convs.length()) {
                val conv = convs.optJSONObject(i) ?: continue
                if (conv.optString("peer") == peer) targetTs = maxOf(targetTs, conv.optLong("ts"))
            }
        }
        cur.optJSONObject("inboxTs")?.optLong(peer)?.let { targetTs = maxOf(targetTs, it) }
        cur.optJSONObject("threads")?.optJSONArray(peer)?.let { arr ->
            if (arr.length() > 0) targetTs = maxOf(targetTs, arr.getJSONObject(arr.length() - 1).optLong("ts"))
        }
        if (targetTs <= seen.optLong(peer, 0L) && cur.has("seen")) return
        seen.put(peer, targetTs)
        if (writeRaw(c, me, cur)) fireChange()
        if (unreadCount(c) == 0) MessageNotice.cancel(c)
    }

    /** When each peer last wrote, from the call engine's watch; returns those with a message newer than known and not seen. */
    @Synchronized fun onInboxPeers(c: Context, me: String?, peers: JSONObject): List<String> {
        if (me == null || peers.length() == 0) return emptyList()
        val cur = loadRaw(c, me)
        if (!cur.has("seen")) {
            val seen = JSONObject()
            val it = peers.keys()
            while (it.hasNext()) {
                val peer = it.next()
                seen.put(peer, peers.optLong(peer))
            }
            cur.put("seen", seen)
            cur.put("inboxTs", JSONObject(peers.toString()))
            if (writeRaw(c, me, cur)) fireChange()
            return emptyList()
        }
        val seen = cur.getJSONObject("seen")
        val inboxTs = cur.optJSONObject("inboxTs") ?: JSONObject().also { cur.put("inboxTs", it) }
        var changed = false
        val fresh = mutableListOf<String>()
        val it = peers.keys()
        while (it.hasNext()) {
            val peer = it.next()
            val ts = peers.optLong(peer)
            if (ts > inboxTs.optLong(peer, 0L)) {
                inboxTs.put(peer, ts)
                changed = true
                if (ts > seen.optLong(peer, 0L)) fresh += peer
            }
        }
        if (changed && writeRaw(c, me, cur)) fireChange()
        return fresh
    }
}

/** The "new message" notification: who wrote, never what. One for all conversations, so nobody can flood the phone. */
object MessageNotice {
    private const val ID = 8

    fun show(c: Context, fresh: List<String>) {
        val unread = MessagesCache.unreadCount(c)
        if (fresh.isEmpty() || unread == 0) return
        val nm = c.getSystemService(NotificationManager::class.java)
        val one = fresh.singleOrNull()?.takeIf { unread == 1 }
        val open = Intent(c, MessagesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        one?.let { open.putExtra("peer", it) }
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("messages", c.t("Messages"), NotificationManager.IMPORTANCE_HIGH))
            Notification.Builder(c, "messages")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(c).setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL)
        }
        nm.notify(ID, builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(if (one != null) c.t("New message from {0}", nameOf(c, one)) else c.t("New messages in {0} conversations", unread))
            .setContentText(c.t("Tap to read"))
            .setCategory(Notification.CATEGORY_MESSAGE).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .build())
    }

    /** Android 13+ shows no notification until the user says yes. */
    fun askToNotify(a: android.app.Activity) {
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(permission) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            a.requestPermissions(arrayOf(permission), 0)
    }

    fun cancel(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ID)

    /** The name saved in Radica, else the one in the conversation list, else the short number. */
    private fun nameOf(c: Context, peer: String): String {
        CallLog.savedRadicaPeople(c).firstOrNull { it.first == peer }?.let { return it.second }
        val convs = MessagesCache.loadRaw(c, MessagesKey.number(c)).optJSONArray("convs") ?: JSONArray()
        return (0 until convs.length()).mapNotNull { convs.optJSONObject(it) }.firstOrNull { it.optString("peer") == peer }
            ?.optString("name")?.takeIf { it.isNotBlank() }?.take(40) ?: RadicaMath.short(peer)
    }
}

/**
 * Messages: Radica's encrypted direct messages, with this phone's own key as its number. Liliput and Radica
 * Messenger users can write to each other, and call (CallActivity). New messages show when the screen opens or on Refresh;
 * CallService tells when there are some ([MessageNotice]).
 */
class MessagesActivity : LcdScreen() {
    override val screenTitle = "Messages"
    override val needsNode = true
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var peer: String? = null // open conversation
    private var conversations: JSONArray? = null
    private val threads = HashMap<String, JSONArray>()
    private val refreshedThreads = HashSet<String>()
    private var refreshedConvsFor: String? = null
    private val names = HashMap<String, String>()
    private var busy: String? = null
    private var error: String? = null
    private var draft = ""
    private var field: android.widget.EditText? = null
    override fun headerRight() = MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: ""

    private var calls = false // this screen holds CallService
    private var shown: String? = null // number the lists belong to

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        peer = intent.getStringExtra("peer")?.let { RadicaMath.ownerKey(it) }
        if (savedInstanceState == null && CallService.possible(this)) MessageNotice.askToNotify(this)
    }

    override fun build() {
        val who = MessagesKey.who(this)
        val me = MessagesKey.number(this)
        if (me != shown) {
            shown = me
            threads.clear()
            refreshedThreads.clear()
            refreshedConvsFor = null
            if (me != null) {
                val cached = MessagesCache.loadRaw(this, me)
                conversations = cached.optJSONArray("convs")
                cached.optJSONObject("threads")?.let { obj ->
                    val it = obj.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        obj.optJSONArray(k)?.let { arr -> threads[k] = arr }
                    }
                }
            } else {
                conversations = null
            }
            peer = intent.getStringExtra("peer")?.let { RadicaMath.ownerKey(it) }
        } // changed in Identity
        when {
            who == null -> setup()
            peer != null -> thread(who, peer!!)
            else -> home(who)
        }
    }

    private fun setup() {
        val box = Lcd.box(this, p, t("Your number"))
        box.addView(Lcd.wrapped(this, t("Messages needs a number: your identity on Freenet. Make one, import a key or use your " +
            "Viso persona in Settings, Identity."), p.fg))
        box.addView(Lcd.keyRow(this, p, listOf(t("Identity")), 15f) { startActivity(Intent(this, IdentityActivity::class.java)) })
        add(box)
    }

    private fun home(who: JSONObject) {
        val me = MessagesKey.number(this)!!
        val mine = Lcd.box(this, p, t("Your number"))
        mine.addView(Lcd.wrapped(this, me, p.dim, 14f))
        mine.addView(Lcd.keyRow(this, p, listOf(t("Share"), t("Identity")), 15f) {
            if (it == t("Share")) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, t("My Liliput number (Radica key): {0}", me)), t("Share your number")))
            else startActivity(Intent(this, IdentityActivity::class.java))
        })
        add(mine)

        val write = Lcd.box(this, p, t("New message"))
        val to = Lcd.input(this, p, t("Their number or Radica link"))
        write.addView(to)
        write.addView(Lcd.keyRow(this, p, listOf(t("Write")), 15f) {
            val k = RadicaMath.ownerKey(to.text.toString())
            if (k == null) toast(t("Paste a 64-character number")) else open(who, k)
        })
        add(write)

        val list = Lcd.box(this, p, t("Conversations"))
        val convs = conversations
        if ((convs == null || refreshedConvsFor != me) && busy == null && error == null) {
            root.post { if (busy == null && (conversations == null || refreshedConvsFor != me)) refresh(who) } // not inside this render
        }
        if (convs != null) {
            if (convs.length() == 0) list.addView(Lcd.wrapped(this, t("No conversations yet."), p.dim))
            for (i in 0 until convs.length()) {
                val c = convs.getJSONObject(i)
                val k = c.getString("peer")
                c.optString("name").takeIf { it.isNotBlank() }?.let { names[k] = it }
                list.addView(Lcd.row(this, p, nameOf(k).take(24), RadicaMath.date(c.optLong("ts")).take(10) + " >") { open(who, k) })
            }
        }
        list.addView(Lcd.keyRow(this, p, listOf(t("Refresh")), 15f) { refresh(who) })
        add(list)

        if (calls) {
            add(Lcd.row(this, p, t("Calls & video"), ">") { startActivity(Intent(this, CallsActivity::class.java)) })
        }
        add(Lcd.row(this, p, t("Download Radica Messenger (APK)"), ">") { NativeApps.open(this, NativeApps.MESSENGER_APK) })
        status()
    }

    private fun thread(who: JSONObject, k: String) {
        field?.let { draft = it.text.toString() } // a redraw must not drop what is being typed
        val box = Lcd.box(this, p, nameOf(k))
        val msgs = threads[k]
        if ((msgs == null || k !in refreshedThreads) && busy == null && error == null) {
            root.post { if (busy == null && (threads[k] == null || k !in refreshedThreads)) loadThread(who, k) } // not inside this render
        }
        if (msgs != null) {
            if (msgs.length() == 0) box.addView(Lcd.wrapped(this, t("No messages yet. Say hello."), p.dim))
            for (i in maxOf(0, msgs.length() - 50) until msgs.length()) {
                val m = msgs.getJSONObject(i)
                val from = if (m.optBoolean("mine")) t("me") else nameOf(k)
                val edited = if (m.optBoolean("edited")) t(" · edited") else ""
                // The text is selectable, so its long press copies; the line above it opens the message's actions.
                box.addView(Lcd.text(this, "$from · ${RadicaMath.date(m.optLong("ts"))}$edited  ⋯", 12f, p.dim).apply {
                    setPadding(0, Lcd.dp(this@MessagesActivity, 8), 0, 0)
                    setOnClickListener { messageMenu(who, k, m) }
                })
                box.addView(Lcd.wrapped(this, m.optString("text"), p.fg))
            }
        }
        add(box)
        val input = Lcd.input(this, p, t("Message")).apply { setText(draft) }
        field = input
        add(input)
        if (calls) add(Lcd.keyRow(this, p, listOf(t("Call"), t("Video")), 15f) {
            CallActivity.start(this, k, if (it == t("Video")) "video" else "audio")
        })
        add(Lcd.keyRow(this, p, listOf(t("Send"), t("Refresh"), t("More")), 15f) {
            draft = input.text.toString()
            when (it) {
                t("Refresh") -> loadThread(who, k)
                t("More") -> conversationMenu(who, k)
                else -> if (draft.isNotBlank() && busy == null) send(who, k, draft)
            }
        })
        status()
    }

    override fun onResume() {
        super.onResume()
        if (calls) CallService.send(this, null) // the number may have changed in Identity
        else if (CallService.possible(this)) { calls = true; CallService.hold(this); render() }
    }

    /** Calls: whether they wait in the background (ringing with Messages closed), and the relay. */
    private fun callSettings() {
        val box = Lcd.box(this, p, "Calls")
        val bg = CallService.background(this)
        val relay = CallService.relay(this)
        box.addView(Lcd.wrapped(this, (if (bg) "Liliput rings for calls even with Messages closed. " else "Calls ring while Messages is open. ") +
            (if (relay) "Your phone relays calls for others when it is reachable from the internet (usually Wi-Fi with UPnP or IPv6)."
            else "Your phone does not relay for others."), p.dim, 14f))
        box.addView(Lcd.keyRow(this, p, listOf(if (bg) "Background: on" else "Background: off", if (relay) "Relay: on" else "Relay: off"), 15f) {
            if (it.startsWith("Background")) {
                CallService.setBackground(this, !bg)
                if (!bg) askBatteryExemption()
            } else {
                CallService.setRelay(this, !relay)
                toast("The relay setting applies the next time calls start")
            }
            render()
        })
        add(box)
    }

    /** Without it Android puts the phone to sleep and calls stop reaching it. */
    @android.annotation.SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        runCatching { startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))) }
    }

    private fun status() {
        busy?.let { add(Lcd.text(this, it, 15f, p.dim)) }
        error?.let { add(Lcd.wrapped(this, it, p.dim)) }
    }

    private fun open(who: JSONObject, k: String) {
        peer = k; draft = ""; field = null; error = null
        MessagesCache.markPeerSeen(this, MessagesKey.number(this), k)
        if (threads[k] == null || k !in refreshedThreads) loadThread(who, k) else render()
    }

    private fun refresh(who: JSONObject) {
        val me = MessagesKey.number(this)
        refreshedConvsFor = me
        ask(t("Reading your inbox…"), "conversations", JSONArray().put(who)) {
            conversations = JSONArray(it).also { arr -> MessagesCache.saveConversations(this, me, arr) }
        }
    }

    private fun loadThread(who: JSONObject, k: String) {
        refreshedThreads += k
        ask(t("Reading messages…"), "messages", JSONArray().put(who).put(k)) {
            threads[k] = JSONArray(it).also { arr ->
                MessagesCache.saveThread(this, MessagesKey.number(this), k, arr)
                MessagesCache.markPeerSeen(this, MessagesKey.number(this), k)
            }
        }
    }

    private fun send(who: JSONObject, k: String, text: String) =
        ask(t("Sending… (a short proof of work first)"), "send", JSONArray().put(who).put(k).put(text)) {
            draft = ""
            field?.setText("")
            val sentMsg = JSONObject(it)
            val arr = threads.getOrPut(k) { JSONArray() }.put(sentMsg)
            MessagesCache.saveThread(this, MessagesKey.number(this), k, arr)
            MessagesCache.markPeerSeen(this, MessagesKey.number(this), k, sentMsg.optLong("ts", System.currentTimeMillis()))
            conversations = null // the list shows this conversation on the next look
        }

    private fun messageMenu(who: JSONObject, k: String, m: JSONObject) {
        val id = m.getString("id")
        val mine = m.optBoolean("mine")
        val items = if (mine) arrayOf(t("Edit"), t("Delete for both")) else arrayOf(t("Delete for me"))
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (items[which]) {
                t("Edit") -> {
                    val f = Lcd.input(this, p, t("Message")).apply { setText(m.optString("text")) }
                    AlertDialog.Builder(this).setTitle(t("Edit message")).setView(f)
                        .setPositiveButton(t("Save")) { _, _ ->
                            val txt = f.text.toString()
                            if (txt.isNotBlank()) change(t("Saving the edit…"), "edit", JSONArray().put(who).put(k).put(id).put(txt), k)
                        }
                        .setNegativeButton(t("Cancel"), null).show()
                }
                else -> change(t("Deleting…"), "remove", JSONArray().put(who).put(k).put(id), k)
            }
        }.show()
    }

    private fun conversationMenu(who: JSONObject, k: String) {
        val items = arrayOf(t("Clear messages"), t("Remove conversation"))
        AlertDialog.Builder(this).setItems(items) { _, which ->
            val remove = which == 1
            AlertDialog.Builder(this)
                .setMessage(if (remove) t("Take this conversation off your list? It comes back if {0} writes again.", nameOf(k)) else
                    t("Hide every message so far, on this number. {0} still has them.", nameOf(k)))
                .setPositiveButton(items[which]) { _, _ ->
                    change(t("Updating…"), if (remove) "forget" else "clear", JSONArray().put(who).put(k), k)
                    if (remove) { peer = null; field = null }
                }
                .setNegativeButton(t("Cancel"), null).show()
        }.show()
    }

    /** A change to a conversation: once written, the thread and the list are read again. */
    private fun change(label: String, method: String, args: JSONArray, k: String) = ask(label, method, args) {
        threads.remove(k); refreshedThreads.remove(k); conversations = null; refreshedConvsFor = null
    }

    /** One engine call with a status line; [ok] gets the JSON answer. */
    private fun ask(label: String, method: String, args: JSONArray, ok: (String) -> Unit) {
        busy = label; error = null; render()
        engine.call(method, args) { r ->
            if (isDestroyed) return@call
            busy = null
            r.onSuccess(ok).onFailure(::fail)
            render()
        }
    }

    private fun fail(e: Throwable) {
        busy = null
        error = t("{0}. Is the Freenet node running? (Freenet app, Node)", e.message)
        render()
    }

    private fun nameOf(k: String) = names[k] ?: savedRadicaName(k) ?: RadicaMath.short(k)

    private fun savedRadicaName(k: String): String? {
        val a = runCatching { JSONArray(getSharedPreferences("radica", MODE_PRIVATE).getString("people", "[]")) }.getOrNull() ?: return null
        return (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("key") == k }?.optString("name")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (peer != null) { peer = null; field = null; error = null; render() } else super.onBackPressed()
    }

    override fun onDestroy() {
        if (calls) CallService.release(this) // a call goes on in CallService; calls stop with it unless in the background
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }
}
