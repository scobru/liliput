package com.vibe.retralauncher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast

/** Plays one stream in the foreground so it keeps going with the screen off. */
class RadioService : Service() {
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val sleep = Runnable { stopAll() }

    companion object {
        const val PLAY = "play"
        const val STOP = "stop"
        const val SLEEP = "sleep"
        private val sleepSteps = listOf(0, 15, 30, 60)
        var playing: String? = null
            private set
        private var sleepMinutes = 0

        fun sleepLabel() = if (sleepMinutes == 0) "off" else "${sleepMinutes}m"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PLAY -> play(intent.getStringExtra("name") ?: "Radio", intent.getStringExtra("url") ?: return START_NOT_STICKY)
            SLEEP -> {
                sleepMinutes = sleepSteps[(sleepSteps.indexOf(sleepMinutes) + 1) % sleepSteps.size]
                handler.removeCallbacks(sleep)
                if (sleepMinutes > 0 && playing != null) handler.postDelayed(sleep, sleepMinutes * 60_000L)
            }
            else -> stopAll()
        }
        return START_NOT_STICKY
    }

    private fun play(name: String, url: String) {
        goForeground(name)
        player?.release()
        playing = name
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            setOnPreparedListener { it.start() }
            setOnErrorListener { _, _, _ ->
                Toast.makeText(applicationContext, "Cannot play $name", Toast.LENGTH_SHORT).show()
                stopAll(); true
            }
            try {
                setDataSource(url)
                prepareAsync()
            } catch (e: Exception) {
                Toast.makeText(applicationContext, "Cannot play $name", Toast.LENGTH_SHORT).show()
                stopAll()
            }
        }
        if (sleepMinutes > 0) { handler.removeCallbacks(sleep); handler.postDelayed(sleep, sleepMinutes * 60_000L) }
    }

    private fun goForeground(name: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("radio", "Radio", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "radio")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        val stop = PendingIntent.getService(this, 0, Intent(this, RadioService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, RadioActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(name).setContentText("Radio")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
    }

    private fun stopAll() {
        handler.removeCallbacks(sleep)
        player?.release()
        player = null
        playing = null
        sleepMinutes = 0
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        playing = null
        super.onDestroy()
    }
}
