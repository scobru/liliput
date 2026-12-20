package com.vibe.retralauncher

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.widget.LinearLayout
import android.widget.Toast
import java.util.concurrent.CopyOnWriteArraySet

/** A song on the phone, from MediaStore. */
class Song(val id: Long, val title: String, val artist: String, val album: String, val durationMs: Long) {
    val uri get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

/** Music: songs saved on the phone, searchable, with a queue that keeps playing with the screen off. */
class MusicActivity : LcdScreen() {
    override val screenTitle = "Music"
    private var songs: List<Song> = emptyList()
    private var query = ""
    private val handler = Handler(Looper.getMainLooper())
    private var posView: LcdTextView? = null
    private var shown: Long? = null
    private var shownPlaying = false

    private val permission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    // Follows the service: progress every second, full redraw when the song or play state changes.
    private val ticker = object : Runnable {
        override fun run() {
            val now = MusicService.current()
            if (now?.id != shown || MusicService.playing != shownPlaying) render()
            else posView?.setText(progress())
            handler.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        if (allowed()) songs = load()
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() { handler.removeCallbacks(ticker); super.onPause() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (allowed()) songs = load()
        render()
    }

    override fun headerRight() = if (songs.isEmpty()) "" else "${songs.size}"

    override fun build() {
        if (!allowed()) {
            add(Lcd.text(this, t("Music needs access to the songs saved on your phone."), 15f, p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Allow music"))) { requestPermissions(arrayOf(permission), 1) })
            return
        }
        val cur = MusicService.current()
        shown = cur?.id
        shownPlaying = MusicService.playing
        val now = Lcd.box(this, p, t("Now playing"))
        now.addView(Lcd.text(this, cur?.title ?: t("Nothing"), 20f, p.fg))
        if (cur != null) now.addView(Lcd.text(this, "${cur.artist} - ${cur.album}", 14f, p.dim))
        posView = Lcd.text(this, progress(), 16f, p.dim).apply { centered = true }
        now.addView(posView)
        now.addView(Lcd.keyRow(this, p, listOf("|<", if (MusicService.playing) t("Pause") else t("Play"), ">|"), 20f) { key ->
            send(when (key) { "|<" -> MusicService.PREV; ">|" -> MusicService.NEXT; else -> MusicService.TOGGLE })
        })
        val shuffleLbl = if (MusicService.shuffle) t("Shuffle on") else t("Shuffle off")
        val repeatLbl = if (MusicService.repeat) t("Repeat on") else t("Repeat off")
        now.addView(Lcd.keyRow(this, p, listOf(shuffleLbl, repeatLbl), 15f) { key ->
            if (key == shuffleLbl) MusicService.shuffle = !MusicService.shuffle else MusicService.repeat = !MusicService.repeat
            render()
        })
        add(now)

        val field = Lcd.input(this, p, t("Search songs, artists, albums")).apply { setText(query) }
        add(field)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            list.removeAllViews()
            val hits = MusicMath.filter(songs, query)
            if (hits.isNotEmpty()) list.addView(Lcd.row(this, p, t("Play all ({0})", hits.size), ">") { play(hits, 0) })
            // shortcut: rows for the first 200 matches only; search narrows the rest.
            hits.take(200).forEachIndexed { i, s ->
                list.addView(Lcd.row(this, p, s.title.take(24), s.artist.take(12)) { play(hits, i) }.apply {
                    contentDescription = "${s.title} - ${s.artist}"
                })
            }
            if (hits.isEmpty()) list.addView(Lcd.text(this, if (songs.isEmpty()) t("No songs on this phone") else t("No match"), 15f, p.dim))
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s.toString(); fill() }
        })
        fill()
        add(list)
    }

    private fun progress(): String {
        val cur = MusicService.current() ?: return ""
        return MusicMath.time(MusicService.position()) + " / " + MusicMath.time(cur.durationMs)
    }

    private fun play(queue: List<Song>, start: Int) {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        MusicService.setQueue(queue, start)
        send(MusicService.PLAY)
    }

    private fun send(action: String) {
        val i = Intent(this, MusicService::class.java).setAction(action)
        if (Build.VERSION.SDK_INT >= 26 && action == MusicService.PLAY) startForegroundService(i) else startService(i)
        handler.postDelayed({ render() }, 300)
    }

    private fun allowed() = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun load(): List<Song> {
        val out = ArrayList<Song>()
        runCatching {
            contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION),
                MediaStore.Audio.Media.IS_MUSIC + " != 0", null,
                MediaStore.Audio.Media.ARTIST + ", " + MediaStore.Audio.Media.ALBUM + ", " + MediaStore.Audio.Media.TRACK
            )?.use { c ->
                while (c.moveToNext()) {
                    out.add(Song(c.getLong(0), c.getString(1) ?: t("Untitled"), c.getString(2)?.takeIf { it != "<unknown>" } ?: t("Unknown"),
                        c.getString(3) ?: "", c.getLong(4)))
                }
            }
        }
        return out
    }
}

/** Plays the queue in the foreground, with lock-screen and headset controls through a MediaSession. */
class MusicService : Service() {
    private var player: MediaPlayer? = null
    private var session: MediaSession? = null
    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var focus: AudioFocusRequest? = null

    companion object {
        const val PLAY = "play"
        const val TOGGLE = "toggle"
        const val NEXT = "next"
        const val PREV = "prev"
        const val STOP = "stop"

        private var queue: List<Song> = emptyList()
        private var order: List<Int> = emptyList()
        private var at = 0
        private var instance: MusicService? = null
        var playing = false
            private set
        var shuffle = false
        var repeat = false
        private val listeners = CopyOnWriteArraySet<() -> Unit>()

        fun addListener(l: () -> Unit) { listeners += l }
        fun removeListener(l: () -> Unit) { listeners -= l }
        private fun notifyListeners() { Handler(Looper.getMainLooper()).post { listeners.forEach { it() } } }

        fun setQueue(songs: List<Song>, start: Int) {
            queue = songs
            order = MusicMath.order(songs.size, start, shuffle)
            at = 0
        }

        fun current(): Song? = order.getOrNull(at)?.let { queue.getOrNull(it) }

        fun position(): Long = instance?.player?.let { runCatching { it.currentPosition.toLong() }.getOrNull() } ?: 0L
    }

    // Headphones unplugged: pause instead of playing out loud.
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { if (playing) pause() }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playing) pause()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = MediaSession(this, "liliput-music").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resume()
                override fun onPause() = pause()
                override fun onSkipToNext() = skip(1)
                override fun onSkipToPrevious() = skip(-1)
                override fun onStop() = stopAll()
            })
            isActive = true
        }
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PLAY -> start()
            TOGGLE -> if (playing) pause() else resume()
            NEXT -> skip(1)
            PREV -> skip(-1)
            else -> stopAll()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        val song = current() ?: run { stopAll(); return }
        player?.release()
        player = null
        val mp = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            setOnCompletionListener { advance() }
            setOnErrorListener { _, _, _ -> advance(); true }
        }
        if (runCatching { mp.setDataSource(this, song.uri); mp.prepare() }.isFailure) {
            mp.release()
            Toast.makeText(applicationContext, t("Cannot play {0}", song.title), Toast.LENGTH_SHORT).show()
            update() // a service started in the foreground must show its notification before stopping
            stopAll()
            return
        }
        player = mp
        resume()
    }

    /** After a song ends: the next one, back to the start with repeat, or stop at the end. */
    private fun advance() {
        if (at + 1 < order.size) { at++; start() }
        else if (repeat && order.isNotEmpty()) { at = 0; start() }
        else stopAll()
    }

    private fun skip(step: Int) {
        if (order.isEmpty()) return
        // Back within the first 3 seconds goes to the previous song, later it restarts this one.
        if (step < 0 && position() > 3000) { player?.seekTo(0); update(); return }
        at = (at + step).mod(order.size)
        start()
    }

    private fun resume() {
        val p = player ?: return start()
        if (!requestFocus()) return
        p.start()
        playing = true
        update()
    }

    private fun pause() {
        player?.takeIf { it.isPlaying }?.pause()
        playing = false
        update()
    }

    private fun requestFocus(): Boolean {
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        return if (Build.VERSION.SDK_INT >= 26) {
            val req = focus ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener(focusListener).build().also { focus = it }
            audio.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    /** Refreshes the lock-screen metadata, play state and the notification. */
    private fun update() {
        val song = current() ?: return
        val s = session ?: return
        s.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, song.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, song.durationMs)
            .build())
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, position(), if (playing) 1f else 0f)
            .build())

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("music", t("Music"), NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "music")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        fun action(label: String, act: String, code: Int) = Notification.Action.Builder(null, label,
            PendingIntent.getService(this, code, Intent(this, MusicService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = builder.setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(song.title)
            .setContentText(song.artist)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MusicActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setDeleteIntent(PendingIntent.getService(this, 9, Intent(this, MusicService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE))
            .addAction(action(t("Prev"), PREV, 1))
            .addAction(action(if (playing) t("Pause") else t("Play"), TOGGLE, 2))
            .addAction(action(t("Next"), NEXT, 3))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(4, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(4, n)
        // Paused: stay as a dismissable notification instead of pinning the service in the foreground.
        if (!playing) {
            @Suppress("DEPRECATION") stopForeground(false)
        }
        notifyListeners()
    }

    private fun stopAll() {
        playing = false
        player?.release(); player = null
        if (Build.VERSION.SDK_INT >= 26) focus?.let { audio.abandonAudioFocusRequest(it) }
        else {
            @Suppress("DEPRECATION") audio.abandonAudioFocus(focusListener)
        }
        notifyListeners()
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        instance = null
        playing = false
        runCatching { unregisterReceiver(noisy) }
        session?.release(); session = null
        player?.release(); player = null
        notifyListeners()
        super.onDestroy()
    }
}
