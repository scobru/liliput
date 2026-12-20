package com.vibe.retralauncher

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowManager
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

/** Liliput's own alarms: stored in prefs, scheduled with AlarmManager.setAlarmClock, rung by [AlarmService]. */
object Alarms {
    data class Alarm(val id: Int, val h: Int, val m: Int, val days: Int, val on: Boolean)

    private const val KEY = "alarms"
    const val SNOOZE_MIN = 10

    private fun prefs(c: Context) = c.getSharedPreferences("mini_apps", Context.MODE_PRIVATE)

    fun all(c: Context): List<Alarm> = runCatching {
        val a = JSONArray(prefs(c).getString(KEY, "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }
            .map { Alarm(it.getInt("id"), it.getInt("h"), it.getInt("m"), it.optInt("days"), it.optBoolean("on", true)) }
    }.getOrDefault(emptyList()).sortedWith(compareBy({ it.h }, { it.m }))

    private fun saveAll(c: Context, list: List<Alarm>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("h", it.h).put("m", it.m).put("days", it.days).put("on", it.on)) }
        prefs(c).edit().putString(KEY, a.toString()).commit()
    }

    /** Adds an alarm and schedules it; false when Android refused the exact alarm. */
    fun add(c: Context, h: Int, m: Int, days: Int): Boolean {
        val list = all(c)
        saveAll(c, list + Alarm((list.maxOfOrNull { it.id } ?: 0) + 1, h, m, days, true))
        return scheduleAll(c)
    }

    fun update(c: Context, alarm: Alarm) { saveAll(c, all(c).map { if (it.id == alarm.id) alarm else it }); scheduleAll(c) }

    fun delete(c: Context, id: Int) { cancel(c, id); saveAll(c, all(c).filter { it.id != id }) }

    /** (Re)schedules every alarm that is on. Called after any change, after a ring and after a reboot. */
    fun scheduleAll(c: Context): Boolean {
        val now = System.currentTimeMillis()
        var ok = true
        all(c).forEach { a ->
            cancel(c, a.id)
            if (a.on) ok = set(c, AlarmMath.next(a.h, a.m, a.days, now), pending(c, a.id, false)) && ok
        }
        return ok
    }

    fun snooze(c: Context, id: Int) = set(c, System.currentTimeMillis() + SNOOZE_MIN * 60_000L, pending(c, id, true))

    /** After an alarm rang: a one-off one turns off, a repeating one is set for its next day. */
    fun rang(c: Context, id: Int) {
        all(c).firstOrNull { it.id == id && it.days == 0 }?.let { saveAll(c, all(c).map { a -> if (a.id == id) a.copy(on = false) else a }) }
        scheduleAll(c)
    }

    private fun set(c: Context, at: Long, op: PendingIntent): Boolean = runCatching {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val show = PendingIntent.getActivity(c, 0, Intent(c, ClockActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), op)
    }.isSuccess // SecurityException when exact alarms are not allowed

    private fun cancel(c: Context, id: Int) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pending(c, id, false))
        am.cancel(pending(c, id, true))
    }

    private fun pending(c: Context, id: Int, snooze: Boolean) = PendingIntent.getBroadcast(
        c, (if (snooze) 50_000 else 10_000) + id,
        Intent(c, AlarmReceiver::class.java).putExtra("id", id).putExtra("snooze", snooze),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}

/** Fires when an alarm is due: starts the ringing service and sets the next occurrence. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("id", -1)
        val ring = Intent(context, AlarmService::class.java).setAction(AlarmService.RING).putExtra("id", id)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(ring) else context.startService(ring)
        if (!intent.getBooleanExtra("snooze", false)) Alarms.rang(context, id)
    }
}

/** Alarms live in AlarmManager, which forgets them on reboot: put them back. */
class AlarmBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Alarms.scheduleAll(context)
    }
}

/** Plays the alarm sound in a loop and vibrates until stopped, snoozed or ten minutes pass. */
class AlarmService : Service() {
    private var player: MediaPlayer? = null
    private var melodyTrack: AudioTrack? = null
    private val handler = Handler(Looper.getMainLooper())
    private var id = -1

    companion object {
        const val RING = "ring"
        const val STOP = "stop"
        const val SNOOZE = "snooze"
        var ringing = false
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            RING -> ring(intent.getIntExtra("id", -1))
            SNOOZE -> { Alarms.snooze(this, id); finish() }
            else -> finish()
        }
        return START_NOT_STICKY
    }

    private fun ring(alarmId: Int) {
        id = alarmId
        ringing = true
        goForeground()
        player?.release(); player = null
        melodyTrack?.let { runCatching { it.stop(); it.release() } }
        melodyTrack = null

        val customPcm = MelodyStore.alarmPcm(this)
        if (customPcm != null) {
            melodyTrack = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(MelodyMath.RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(customPcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build().apply {
                        write(customPcm, 0, customPcm.size)
                        setLoopPoints(0, customPcm.size, -1)
                        play()
                    }
            }.getOrNull()
        }

        if (melodyTrack == null) {
            player = runCatching {
                MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    setDataSource(this@AlarmService, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
                    isLooping = true
                    prepare()
                    start()
                }
            }.getOrNull()
        }
        vibrator()?.let { v ->
            val pattern = longArrayOf(0, 800, 600)
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(pattern, 0))
            else { @Suppress("DEPRECATION") v.vibrate(pattern, 0) }
        }
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ finish() }, 10 * 60_000L)
        // Also try directly: works while Liliput is on screen, which it usually is, being the launcher.
        runCatching { startActivity(Intent(this, AlarmRingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    @Suppress("DEPRECATION")
    private fun vibrator(): Vibrator? = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    private fun goForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("alarm", t("Alarms"), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // the service plays the sound itself, in a loop
            })
            Notification.Builder(this, "alarm")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this).setPriority(Notification.PRIORITY_MAX)
        }
        val ringScreen = PendingIntent.getActivity(this, 0, Intent(this, AlarmRingActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun action(label: String, act: String, code: Int) = Notification.Action.Builder(null, label,
            PendingIntent.getService(this, code, Intent(this, AlarmService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(t("Alarm {0}", Calls.time(this, Date())))
            .setContentText(t("Tap to open"))
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(ringScreen)
            .setFullScreenIntent(ringScreen, true)
            .addAction(action(t("Snooze {0} min", Alarms.SNOOZE_MIN), SNOOZE, 1))
            .addAction(action(t("Stop"), STOP, 2))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(3, n)
    }

    private fun finish() {
        ringing = false
        handler.removeCallbacksAndMessages(null)
        player?.release(); player = null
        melodyTrack?.let { runCatching { it.stop(); it.release() } }; melodyTrack = null
        vibrator()?.cancel()
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
        sendBroadcast(Intent(AlarmRingActivity.DONE).setPackage(packageName))
    }

    override fun onDestroy() {
        ringing = false
        player?.release(); player = null
        melodyTrack?.let { runCatching { it.stop(); it.release() } }; melodyTrack = null
        vibrator()?.cancel()
        super.onDestroy()
    }
}

/** Full-screen ringing screen, shown over the lock screen: big time, Snooze and Stop. */
class AlarmRingActivity : Activity() {
    companion object { const val DONE = "com.scobru.liliput.ALARM_DONE" }

    private val done = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!AlarmService.ringing) { finish(); return }

        val p = ThemeManager.current(this)
        ThemeManager.applyWindow(this, p)
        window.decorView.setBackgroundColor(p.bg)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            val pad = Lcd.dp(this@AlarmRingActivity, 24)
            setPadding(pad, pad, pad, pad)
        }
        root.addView(Lcd.text(this, t("ALARM"), 22f, p.dim).apply { centered = true })
        root.addView(Lcd.text(this, Calls.time(this, Date()), 72f, p.fg).apply { centered = true })
        root.addView(Lcd.keyRow(this, p, listOf(t("Snooze {0}m", Alarms.SNOOZE_MIN)), 26f) { send(AlarmService.SNOOZE) })
        root.addView(Lcd.keyRow(this, p, listOf(t("Stop")), 26f) { send(AlarmService.STOP) })
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(done, android.content.IntentFilter(DONE), Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(done, android.content.IntentFilter(DONE))
    }

    private fun send(action: String) {
        startService(Intent(this, AlarmService::class.java).setAction(action))
        finish()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(done) }
        super.onDestroy()
    }

    // Back must not silence an alarm by accident.
    override fun onBackPressed() {}
}
