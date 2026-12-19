package com.vibe.retralauncher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.net.Uri
import android.os.Build

/** Soft, low-latency UI sounds (SoundPool) and calm notification chimes from res/raw. */
object Sounds {
    private const val PREFS = "sounds"
    private const val KEY_ON = "keys"
    private const val KEY_LEVEL = "level"

    val levels = listOf("Quiet" to 0.35f, "Soft" to 0.60f, "Medium" to 0.85f)

    private var pool: SoundPool? = null
    private val loaded = HashSet<Int>()
    private var idTap = 0
    private var idToggleOn = 0
    private var idToggleOff = 0
    private var idBack = 0
    private var previewPlayer: MediaPlayer? = null

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun on(c: Context): Boolean = prefs(c).getBoolean(KEY_ON, true)
    fun setOn(c: Context, v: Boolean) = prefs(c).edit().putBoolean(KEY_ON, v).apply()

    fun levelIndex(c: Context): Int = prefs(c).getInt(KEY_LEVEL, 0).coerceIn(0, levels.lastIndex)
    fun levelName(c: Context): String = levels[levelIndex(c)].first
    fun levelVolume(c: Context): Float = levels[levelIndex(c)].second
    fun setLevel(c: Context, index: Int) = prefs(c).edit().putInt(KEY_LEVEL, index.coerceIn(0, levels.lastIndex)).apply()

    /** android.resource:// URI for NotificationChannel.setSound and MediaPlayer. */
    fun uri(c: Context, resId: Int): Uri = Uri.parse("android.resource://${c.packageName}/$resId")

    private fun ensurePool(c: Context): SoundPool {
        pool?.let { return it }
        val app = c.applicationContext
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val sp = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(attrs)
            .build()
        sp.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) synchronized(loaded) { loaded.add(sampleId) }
        }
        idTap = sp.load(app, R.raw.liliput_tap, 1)
        idToggleOn = sp.load(app, R.raw.liliput_toggle_on, 1)
        idToggleOff = sp.load(app, R.raw.liliput_toggle_off, 1)
        idBack = sp.load(app, R.raw.liliput_back, 1)
        pool = sp
        return sp
    }

    private fun ringerNormal(c: Context): Boolean =
        (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode == AudioManager.RINGER_MODE_NORMAL

    private fun playUi(c: Context, resSelect: () -> Int, volumeScale: Float = 1f) {
        if (!on(c) || !ringerNormal(c)) return
        runCatching {
            val sp = ensurePool(c)
            val id = resSelect()
            val ready = synchronized(loaded) { id in loaded }
            if (!ready || id == 0) return
            val vol = (levelVolume(c) * volumeScale).coerceIn(0f, 1f)
            sp.play(id, vol, vol, 1, 0, 1f)
        }
    }

    fun key(c: Context) = playUi(c, { idTap })
    fun toggle(c: Context, enabled: Boolean) = playUi(c, { if (enabled) idToggleOn else idToggleOff })
    fun back(c: Context) = playUi(c, { idBack }, 0.9f)

    /** Plays one of the calm chimes (preview in Settings), stopping any previous preview. */
    fun preview(c: Context, resId: Int) {
        runCatching {
            previewPlayer?.release()
            previewPlayer = MediaPlayer().apply {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                setAudioAttributes(attrs)
                setDataSource(c.applicationContext, uri(c, resId))
                val v = if (Build.VERSION.SDK_INT >= 21) levelVolume(c).coerceAtLeast(0.45f) else 0.7f
                setVolume(v, v)
                setOnCompletionListener { it.release(); if (previewPlayer === it) previewPlayer = null }
                prepare()
                start()
            }
        }
    }
}
