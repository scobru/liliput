package com.vibe.retralauncher

import android.app.AlertDialog
import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.widget.EditText
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Date

/**
 * The chat history Liliput keeps from messaging apps' notifications: one file in no-backup storage, so it never leaves
 * the phone (not in Liliput's backup, not in Android's). A chat is an app plus a conversation title.
 */
object ChatStore {
    private const val MAX_CHATS = 100
    /** Called on the main thread when a chat changes. */
    var onChange: (() -> Unit)? = null
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var cachedUnreadTotal: Int = -1
    @Volatile private var cachedUnreadByPkg: Map<String, Int> = emptyMap()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    private fun fireChange() {
        main.post {
            onChange?.invoke()
            listeners.forEach { it() }
        }
    }

    private fun file(c: Context) = File(c.noBackupFilesDir, "chats.json")

    @Synchronized private fun updateUnreadCache(all: JSONObject) {
        var total = 0
        val byPkg = HashMap<String, Int>()
        val it = all.keys()
        while (it.hasNext()) {
            val chat = all.optJSONObject(it.next()) ?: continue
            if (chat.optBoolean("unread")) {
                total++
                val pkg = chat.optString("pkg")
                if (pkg.isNotEmpty()) byPkg[pkg] = (byPkg[pkg] ?: 0) + 1
            }
        }
        cachedUnreadTotal = total
        cachedUnreadByPkg = byPkg
    }

    @Synchronized fun load(c: Context): JSONObject {
        val all = runCatching { JSONObject(file(c).readText()) }.getOrDefault(JSONObject())
        if (cachedUnreadTotal < 0) updateUnreadCache(all)
        return all
    }

    @Synchronized private fun save(c: Context, all: JSONObject) {
        val tmp = File(file(c).path + ".tmp")
        tmp.writeText(all.toString())
        tmp.renameTo(file(c))
        updateUnreadCache(all)
    }

    fun unreadCount(c: Context): Int {
        if (cachedUnreadTotal < 0) load(c)
        return cachedUnreadTotal.coerceAtLeast(0)
    }

    fun unreadByPackage(c: Context): Map<String, Int> {
        if (cachedUnreadTotal < 0) load(c)
        return cachedUnreadByPkg
    }

    fun key(pkg: String, title: String) = "$pkg|$title"

    fun messages(chat: JSONObject): List<ChatMsg> = chat.optJSONArray("msgs")?.let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { ChatMsg(it.optLong("t"), it.optString("from"), it.optString("text")) }
    }.orEmpty()

    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Adds what a messaging notification shows to its chat, off the main thread. */
    fun record(c: Context, sbn: StatusBarNotification) = io.execute { runCatching { recordNow(c.applicationContext, sbn) } }

    private fun recordNow(c: Context, sbn: StatusBarNotification) {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras
        val bundles = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!ChatMath.isChat(sbn.packageName, n.category, bundles != null)) return
        val title = (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: extras.getCharSequence(Notification.EXTRA_TITLE))
            ?.toString()?.trim().orEmpty()
        if (title.isEmpty()) return
        val msgs = bundles?.mapNotNull { it as? Bundle }?.mapNotNull { b ->
            // Notification.MessagingStyle's bundle keys; no sender means the phone's owner
            val text = b.getCharSequence("text")?.toString() ?: return@mapNotNull null
            val sender = b.getCharSequence("sender")?.toString()
                ?: (if (android.os.Build.VERSION.SDK_INT >= 28) b.getParcelable<android.app.Person>("sender_person")?.name?.toString() else null)
            ChatMsg(b.getLong("time", sbn.postTime), sender ?: "me", text)
        } ?: listOfNotNull(extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.let { ChatMsg(sbn.postTime, title, it) })
        add(c, sbn.packageName, title, msgs)
    }

    /** My reply, kept at once (the app may echo it back later; merge sees it is the same). */
    fun addMine(c: Context, pkg: String, title: String, text: String) =
        add(c, pkg, title, listOf(ChatMsg(System.currentTimeMillis(), "me", text)))

    @Synchronized private fun add(c: Context, pkg: String, title: String, msgs: List<ChatMsg>) {
        if (msgs.isEmpty()) return
        val all = load(c)
        val k = key(pkg, title)
        val chat = all.optJSONObject(k) ?: JSONObject().put("pkg", pkg).put("title", title)
        val merged = ChatMath.merge(messages(chat), msgs)
        if (merged == messages(chat)) return
        chat.put("msgs", JSONArray(merged.map { JSONObject().put("t", it.t).put("from", it.from).put("text", it.text) }))
            .put("last", merged.last().t).put("unread", true)
        all.put(k, chat)
        // the oldest chats go first when there are too many
        val keys = all.keys().asSequence().toList()
        if (keys.size > MAX_CHATS) keys.sortedBy { all.getJSONObject(it).optLong("last") }.take(keys.size - MAX_CHATS).forEach { all.remove(it) }
        save(c, all)
        fireChange()
    }

    @Synchronized fun markRead(c: Context, k: String) {
        val all = load(c)
        all.optJSONObject(k)?.takeIf { it.optBoolean("unread") }?.let {
            it.put("unread", false)
            save(c, all)
            fireChange()
        }
    }

    fun markPackageRead(c: Context, pkg: String) {
        if (pkg.isBlank()) return
        val app = c.applicationContext
        io.execute {
            runCatching {
                synchronized(ChatStore) {
                    val all = load(app)
                    var changed = false
                    val it = all.keys()
                    while (it.hasNext()) {
                        val chat = all.optJSONObject(it.next()) ?: continue
                        if (chat.optString("pkg") == pkg && chat.optBoolean("unread")) {
                            chat.put("unread", false)
                            changed = true
                        }
                    }
                    if (changed) {
                        save(app, all)
                        fireChange()
                    }
                }
            }
        }
    }

    fun markFromDismissal(c: Context, sbn: StatusBarNotification, allForPkg: Boolean) {
        if (allForPkg) {
            markPackageRead(c, sbn.packageName)
            return
        }
        val app = c.applicationContext
        val extras = sbn.notification.extras
        val title = (extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: extras.getCharSequence(Notification.EXTRA_TITLE))
            ?.toString()?.trim().orEmpty()
        if (title.isEmpty()) return
        io.execute { runCatching { markRead(app, key(sbn.packageName, title)) } }
    }

    @Synchronized fun remove(c: Context, k: String) {
        val all = load(c)
        if (all.remove(k) != null) {
            save(c, all)
            fireChange()
        }
    }

    @Synchronized fun clear(c: Context) {
        file(c).delete()
        cachedUnreadTotal = 0
        cachedUnreadByPkg = emptyMap()
        fireChange()
    }
}

/**
 * Chats: the messages of every messaging app on the phone in one list, from their notifications. Reply from here when
 * the app's notification offers a reply; open the chat in its app.
 */
class ChatsActivity : LcdScreen() {
    override val screenTitle = "Chats"
    private var open: String? = null // chat key
    private var draft: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open = intent.getStringExtra("chat_key")?.also { ChatStore.markRead(this, it) }
    }

    override fun onResume() { ChatStore.onChange = { render() }; NotifyService.onChange = { render() }; super.onResume() }
    override fun onPause() { ChatStore.onChange = null; NotifyService.onChange = null; super.onPause() }

    override fun headerRight(): String {
        val all = ChatStore.load(this)
        val unread = all.keys().asSequence().count { all.getJSONObject(it).optBoolean("unread") }
        return if (unread > 0) t("{0} new", unread) else ""
    }

    override fun build() {
        if (!NotifyService.enabled(this)) {
            add(Lcd.wrapped(this, t("Chats collects the messages of WhatsApp, Telegram, Signal, SMS and other messaging apps " +
                "from their notifications. It needs notification access. The messages stay on this phone, never in a backup."), p.fg))
            add(Lcd.keyRow(this, p, listOf(t("Allow notification access")), 16f) {
                Calls.open(this, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
            return
        }
        val all = ChatStore.load(this)
        val k = open
        val chat = k?.let { all.optJSONObject(it) }
        if (chat != null) thread(k, chat) else list(all)
    }

    private fun list(all: JSONObject) {
        open = null; draft = null
        val chats = all.keys().asSequence().map { it to all.getJSONObject(it) }.sortedByDescending { it.second.optLong("last") }.toList()
        val box = Lcd.box(this, p, t("{0} chats", chats.size))
        if (chats.isEmpty()) box.addView(Lcd.wrapped(this, t("New messages show up here as they arrive. Earlier ones cannot be read."), p.dim))
        chats.forEach { (k, c) ->
            val last = ChatStore.messages(c).lastOrNull()
            val mark = if (c.optBoolean("unread")) "* " else ""
            box.addView(Lcd.row(this, p, mark + c.optString("title").take(22), Calls.time(this, Date(c.optLong("last")))) {
                open = k; ChatStore.markRead(this, k); render()
            }.apply { setOnLongClickListener { chatMenu(k, c); true } })
            box.addView(Lcd.text(this, (label(c.optString("pkg")) + (last?.let { " · ${if (it.from == "me") t("me") else it.from}: ${it.text}" } ?: "")).replace('\n', ' ').take(40), 13f, p.dim))
        }
        add(box)
        if (chats.isNotEmpty()) add(Lcd.row(this, p, t("Clear all chats"), "") {
            Lcd.confirm(this, t("Delete every chat Liliput kept? The apps keep theirs.")) { ChatStore.clear(this); render() }
        })
    }

    private fun thread(k: String, c: JSONObject) {
        val pkg = c.optString("pkg"); val title = c.optString("title")
        val box = Lcd.box(this, p, "${label(pkg)} · $title")
        ChatStore.messages(c).takeLast(50).forEach { m ->
            box.addView(Lcd.text(this, "${if (m.from == "me") t("me") else m.from} · ${Calls.time(this, Date(m.t))}", 12f, p.dim)
                .apply { setPadding(0, Lcd.dp(this@ChatsActivity, 8), 0, 0) })
            box.addView(Lcd.wrapped(this, m.text, p.fg))
        }
        add(box)
        val reply = replyTarget(pkg, title)
        if (reply != null) {
            val old = draft?.text?.toString().orEmpty() // a redraw must not drop what is being typed
            val field = Lcd.input(this, p, t("Reply")).apply { setText(old) }
            draft = field
            add(field)
        } else draft = null
        add(Lcd.keyRow(this, p, if (reply != null) listOf(t("Send"), t("Open in app")) else listOf(t("Open in app")), 15f) {
            if (it == t("Open in app")) openInApp(pkg, title) else draft?.text?.toString()?.takeIf { txt -> txt.isNotBlank() }?.let { txt -> send(reply!!, pkg, title, txt) }
        })
        if (reply == null) add(Lcd.text(this, t("Reply from here while the app's notification is there and offers a reply."), 13f, p.dim))
    }

    /** The live notification of this chat with a reply action, if any. */
    private fun replyTarget(pkg: String, title: String): Pair<Notification.Action, RemoteInput>? {
        val sbn = live(pkg, title) ?: return null
        for (a in sbn.notification.actions.orEmpty()) {
            val ri = a.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: continue
            return a to ri
        }
        return null
    }

    private fun live(pkg: String, title: String): StatusBarNotification? = NotifyService.all().firstOrNull { s ->
        val e = s.notification.extras
        s.packageName == pkg && (e.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: e.getCharSequence(Notification.EXTRA_TITLE))?.toString()?.trim() == title
    }

    private fun send(target: Pair<Notification.Action, RemoteInput>, pkg: String, title: String, text: String) {
        val (action, input) = target
        val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(input.resultKey, text) })
        val ok = runCatching { action.actionIntent.send(this, 0, intent); true }.getOrDefault(false)
        if (!ok) return Toast.makeText(this, t("The app did not take the reply. Open it to answer."), Toast.LENGTH_LONG).show()
        draft?.setText("")
        ChatStore.addMine(this, pkg, title, text)
        render()
    }

    private fun openInApp(pkg: String, title: String) {
        val ok = NotifyService.launch(this, live(pkg, title)?.notification?.contentIntent)
        if (!ok) packageManager.getLaunchIntentForPackage(pkg)?.let { Calls.open(this, it) }
    }

    private fun chatMenu(k: String, c: JSONObject) {
        AlertDialog.Builder(this).setTitle(c.optString("title"))
            .setItems(arrayOf(t("Delete this chat"))) { _, _ -> ChatStore.remove(this, k); render() }.show()
    }

    private fun label(pkg: String): String =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (open != null) { open = null; render() } else super.onBackPressed()
    }
}
