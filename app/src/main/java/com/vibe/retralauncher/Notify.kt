package com.vibe.retralauncher

import android.app.AlertDialog
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.os.Build
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.provider.Settings
import java.util.Date

/**
 * Reads the phone's notifications for Liliput's Notifications screen and Home, removes those of
 * muted apps as they arrive, and switches Do not disturb.
 */
class NotifyService : NotificationListenerService() {
    companion object {
        private var instance: NotifyService? = null
        /** Called on the main thread whenever the list changes. */
        var onChange: (() -> Unit)? = null
        private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
        private val main = android.os.Handler(android.os.Looper.getMainLooper())

        fun addListener(l: () -> Unit) { listeners.add(l) }
        fun removeListener(l: () -> Unit) { listeners.remove(l) }

        private fun fireChange() {
            main.post {
                onChange?.invoke()
                listeners.forEach { it() }
            }
        }

        fun enabled(c: Context): Boolean = BuildConfig.NOTIFICATIONS &&
            Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")?.contains(c.packageName) == true

        fun connected() = instance != null

        private fun prefs(c: Context) = c.getSharedPreferences("notify", Context.MODE_PRIVATE)
        fun muted(c: Context): Set<String> = prefs(c).getStringSet("muted", emptySet())!!
        fun toggleMute(c: Context, pkg: String) {
            val set = muted(c).toMutableSet()
            if (!set.remove(pkg)) set.add(pkg)
            prefs(c).edit().putStringSet("muted", set).apply()
            instance?.dropMuted()
            fireChange()
        }

        /** Opens what a notification points to. From Android 14 the sender has to allow the other app's screen to start. */
        fun launch(c: Context, pi: PendingIntent?): Boolean = pi != null && runCatching {
            val opts = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
            pi.send(c, 0, null, null, null, null, opts)
            true
        }.getOrDefault(false)

        /** Notifications worth showing: newest first, without ongoing ones, group summaries or Liliput's own. */
        fun list(c: Context): List<StatusBarNotification> = runCatching {
            instance?.activeNotifications.orEmpty()
                .filter { it.isClearable && it.packageName != c.packageName && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
                .sortedByDescending { it.postTime }
        }.getOrDefault(emptyList())

        /** Every active notification, for Chats' reply and open. */
        fun all(): List<StatusBarNotification> = runCatching { instance?.activeNotifications.orEmpty().toList() }.getOrDefault(emptyList())

        fun countsByPackage(c: Context): Map<String, Int> {
            if (!connected()) return emptyMap()
            val out = HashMap<String, Int>()
            for (sbn in list(c)) out[sbn.packageName] = (out[sbn.packageName] ?: 0) + 1
            return out
        }

        fun dismiss(key: String) { runCatching { instance?.cancelNotification(key) } }
        fun clearAll() { runCatching { instance?.cancelAllNotifications() } }

        fun dndOn(): Boolean = (instance?.currentInterruptionFilter ?: INTERRUPTION_FILTER_ALL) > INTERRUPTION_FILTER_ALL

        /** Priority-only Do not disturb, through the listener (no extra permission). False when not connected. */
        fun setDnd(on: Boolean): Boolean {
            val s = instance ?: return false
            s.requestInterruptionFilter(if (on) INTERRUPTION_FILTER_PRIORITY else INTERRUPTION_FILTER_ALL)
            return true
        }
    }

    override fun onListenerConnected() { instance = this; dropMuted(); fireChange() }
    override fun onListenerDisconnected() { instance = null; fireChange() }
    override fun onInterruptionFilterChanged(interruptionFilter: Int) { fireChange() }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        ChatStore.record(this, sbn) // before muting: a muted app's messages still reach Chats
        if (sbn.isClearable && sbn.packageName in muted(this)) cancelNotification(sbn.key)
        fireChange()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) { fireChange() }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
        if (reason == REASON_CLICK || reason == REASON_APP_CANCEL || reason == REASON_APP_CANCEL_ALL) {
            ChatStore.markFromDismissal(this, sbn, allForPkg = reason == REASON_APP_CANCEL_ALL)
        }
        fireChange()
    }

    private fun dropMuted() {
        val m = muted(this)
        runCatching { activeNotifications.filter { it.isClearable && it.packageName in m }.forEach { cancelNotification(it.key) } }
    }
}

/** Notifications: the phone's notifications in LCD, tap to open, mute noisy apps, Do not disturb. */
class NotificationsActivity : LcdScreen() {
    override val screenTitle = "Notifications"

    override fun onResume() { NotifyService.onChange = { render() }; super.onResume() }
    override fun onPause() { NotifyService.onChange = null; super.onPause() }

    override fun headerRight() = if (NotifyService.connected()) "${NotifyService.list(this).size}" else ""

    override fun build() {
        if (!NotifyService.enabled(this)) {
            add(Lcd.text(this, t("Liliput needs notification access to show your notifications here, mute noisy apps " +
                "and switch Do not disturb. Nothing leaves the phone."), 15f, p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Allow notification access")), 16f) {
                Calls.open(this, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
            return
        }
        val list = NotifyService.list(this)
        val clearLbl = t("Clear all")
        add(Lcd.keyRow(this, p, listOf(clearLbl, if (NotifyService.dndOn()) t("Do not disturb: on") else t("Do not disturb: off")), 15f) { key ->
            if (key == clearLbl) NotifyService.clearAll() else NotifyService.setDnd(!NotifyService.dndOn())
            root.postDelayed({ render() }, 300)
        })
        val box = Lcd.box(this, p, t("Inbox"))
        list.forEach { sbn ->
            val extras = sbn.notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val app = label(sbn.packageName)
            box.addView(Lcd.row(this, p, app.take(20), Calls.time(this, Date(sbn.postTime))) { open(sbn) }.apply {
                setOnLongClickListener { menu(sbn, app); true }
                contentDescription = "$app: $title. $text"
            })
            if (title.isNotEmpty()) box.addView(Lcd.text(this, title.take(60), 16f, p.fg).apply { setOnClickListener { open(sbn) } })
            if (text.isNotEmpty()) box.addView(Lcd.text(this, text.take(120), 14f, p.dim).apply { setOnClickListener { open(sbn) } })
        }
        if (list.isEmpty()) box.addView(Lcd.text(this, if (NotifyService.connected()) t("All clear") else t("Connecting…"), 16f, p.dim))
        else box.addView(Lcd.text(this, t("Tap to open, long-press to dismiss or mute the app"), 13f, p.dim))
        add(box)

        val muted = NotifyService.muted(this)
        if (muted.isNotEmpty()) {
            val m = Lcd.box(this, p, t("Muted apps"))
            muted.sortedBy { label(it).lowercase() }.forEach { pkg ->
                m.addView(Lcd.row(this, p, label(pkg).take(24), t("unmute >")) { NotifyService.toggleMute(this, pkg); render() })
            }
            m.addView(Lcd.text(this, t("Their notifications are removed as they arrive"), 13f, p.dim))
            add(m)
        }
    }

    private fun open(sbn: StatusBarNotification) {
        val ok = NotifyService.launch(this, sbn.notification.contentIntent)
        if (!ok) packageManager.getLaunchIntentForPackage(sbn.packageName)?.let { Calls.open(this, it) }
        if (sbn.notification.flags and Notification.FLAG_AUTO_CANCEL != 0) NotifyService.dismiss(sbn.key)
    }

    private fun menu(sbn: StatusBarNotification, app: String) {
        AlertDialog.Builder(this).setTitle(app)
            .setItems(arrayOf(t("Dismiss"), t("Mute {0}", app))) { _, i ->
                if (i == 0) NotifyService.dismiss(sbn.key) else NotifyService.toggleMute(this, sbn.packageName)
                root.postDelayed({ render() }, 300)
            }.show()
    }

    private fun label(pkg: String): String =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
}
