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
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/** Plays one stream, or a SporeFM channel track after track, in the foreground so it keeps going with the screen off. */
class RadioService : Service() {
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val sleep = Runnable { stopAll() }
    private var spore: List<SporeFm.Track> = emptyList()
    private var sporeIndex = 0
    private var errors = 0

    companion object {
        const val PLAY = "play"
        const val STOP = "stop"
        const val SLEEP = "sleep"
        const val PLAY_SPORE = "spore"
        private val sleepSteps = listOf(0, 15, 30, 60)
        var playing: String? = null
            private set
        /** SporeFM attribution: title, artist and licence of the track on air. */
        var track: String? = null
            private set
        private var sleepMinutes = 0
        private val listeners = CopyOnWriteArraySet<() -> Unit>()

        fun sleepLabel() = if (sleepMinutes == 0) "off" else "${sleepMinutes}m"
        fun addListener(l: () -> Unit) { listeners += l }
        fun removeListener(l: () -> Unit) { listeners -= l }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PLAY -> {
                spore = emptyList(); track = null
                play(intent.getStringExtra("name") ?: "Radio", intent.getStringExtra("url") ?: return START_NOT_STICKY, 0)
            }
            PLAY_SPORE -> tuneSpore(intent.getStringExtra("name") ?: "SporeFM", intent.getStringExtra("channel") ?: return START_NOT_STICKY)
            SLEEP -> {
                sleepMinutes = sleepSteps[(sleepSteps.indexOf(sleepMinutes) + 1) % sleepSteps.size]
                handler.removeCallbacks(sleep)
                if (sleepMinutes > 0 && playing != null) handler.postDelayed(sleep, sleepMinutes * 60_000L)
            }
            else -> stopAll()
        }
        return START_NOT_STICKY
    }

    /** Loads the channel's playlist and joins it where the shared clock says it is now. */
    private fun tuneSpore(name: String, channel: String) {
        player?.release(); player = null
        handler.removeCallbacks(next)
        spore = emptyList()
        playing = name
        track = t("tuning…")
        goForeground(name)
        publishState()
        Net.async({
            val arr = JSONObject(Net.get("${SporeFm.BASE}/playlists/${Net.enc(channel)}.json")).getJSONArray("tracks")
            val tracks = (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                SporeFm.Track(it.optString("key"), it.optString("title", "Untitled"), it.optString("artist"),
                    it.optString("license"), it.optDouble("duration", 0.0), SporeFm.url(it.optString("src")))
            }
            SporeFm.shuffle(tracks, channel)
        }) { r ->
            if (playing != name) return@async // stopped or switched while loading
            val list = r.getOrNull().orEmpty()
            val slot = SporeFm.onAir(list, System.currentTimeMillis())
            if (slot == null) {
                Toast.makeText(applicationContext, t("{0}: off air", name), Toast.LENGTH_SHORT).show()
                stopAll(); return@async
            }
            spore = list; errors = 0
            playTrack(slot.first, slot.second)
        }
    }

    private val next = Runnable { playTrack(sporeIndex + 1, 0.0) }

    private fun playTrack(i: Int, offset: Double) {
        if (spore.isEmpty()) return
        sporeIndex = i % spore.size
        val t = spore[sporeIndex]
        track = "${t.title} - ${t.artist} (${t.license.uppercase()})"
        play(playing ?: "SporeFM", t.src, (offset * 1000).toInt())
    }

    private fun play(name: String, url: String, seekMs: Int) {
        player?.release()
        playing = name
        goForeground(name)
        publishState()
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            setOnPreparedListener { errors = 0; if (seekMs > 0) it.seekTo(seekMs); it.start() }
            // SporeFM: after a track, play the next one; a plain stream ending means it dropped.
            setOnCompletionListener { if (spore.isNotEmpty()) playTrack(sporeIndex + 1, 0.0) else stopAll() }
            setOnErrorListener { _, _, _ -> failed(name); true }
            try {
                setDataSource(url)
                prepareAsync()
            } catch (e: Exception) {
                failed(name)
            }
        }
        if (sleepMinutes > 0) { handler.removeCallbacks(sleep); handler.postDelayed(sleep, sleepMinutes * 60_000L) }
    }

    /** A dead SporeFM source skips to the next track; a broken stream, or five dead tracks in a row, stops. */
    private fun failed(name: String) {
        if (spore.isNotEmpty() && ++errors < 5) { handler.postDelayed(next, 2000); return }
        Toast.makeText(applicationContext, t("Cannot play {0}", name), Toast.LENGTH_SHORT).show()
        stopAll()
    }

    private fun goForeground(name: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("radio", t("Radio"), NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "radio")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        val stop = PendingIntent.getService(this, 0, Intent(this, RadioService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0, Intent(this, RadioActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(name).setContentText(track ?: t("Radio"))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, t("Stop"), stop).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
    }

    private fun publishState() {
        getSharedPreferences("radio", Context.MODE_PRIVATE).edit().apply {
            if (playing == null) remove("playing") else putString("playing", playing)
            if (track == null) remove("track") else putString("track", track)
        }.apply()
        RadioWidget.updateAll(this)
        handler.post { listeners.forEach { it() } }
    }

    private fun stopAll() {
        handler.removeCallbacks(sleep)
        handler.removeCallbacks(next)
        spore = emptyList()
        track = null
        player?.release()
        player = null
        playing = null
        sleepMinutes = 0
        publishState()
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        playing = null
        track = null
        handler.removeCallbacks(next)
        publishState()
        super.onDestroy()
    }
}
