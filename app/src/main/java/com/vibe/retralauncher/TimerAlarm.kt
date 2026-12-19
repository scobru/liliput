package com.vibe.retralauncher

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build

/** System alarm for the Timer countdown, so it rings with the app closed or the screen off. */
class TimerAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("timer", context.t("Timer"), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                enableVibration(true)
            })
            Notification.Builder(context, "timer")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context).setSound(sound).setPriority(Notification.PRIORITY_MAX)
        }
        val open = PendingIntent.getActivity(context, 0, Intent(context, TimerActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(context.t("Time's up"))
            .setContentText(context.t("Timer finished"))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_ALARM)
            .build()
        runCatching { nm.notify(2, n) } // no-op without notification permission
    }

    companion object {
        private fun pending(context: Context) = PendingIntent.getBroadcast(
            context, 0, Intent(context, TimerAlarm::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        fun schedule(context: Context, atWallClock: Long) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            // Not setAlarmClock: that would make the Timer the phone's "next alarm" on Home and the status bar.
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atWallClock, pending(context))
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atWallClock, pending(context))
            }
        }

        fun cancel(context: Context) {
            (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(context))
        }
    }
}
