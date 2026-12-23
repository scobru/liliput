package com.vibe.retralauncher

import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.os.Build
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.provider.Settings

/**
 * Reads the phone's notifications for Tree and Home, removes those of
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
