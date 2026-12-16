package com.vibe.retralauncher

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack

/** Square-wave key click, like an old keypad phone: a short click for keys, played only in normal ringer mode. */
object Sounds {
    private const val PREFS = "sounds"
    private val click by lazy { ToneMath.pcm(listOf(Note(1760.0, 18)), 0.15) }
    private var track: AudioTrack? = null

    fun on(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("keys", true)
    fun setOn(c: Context, v: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("keys", v).apply()

    fun key(c: Context) {
        if (!on(c) || (c.getSystemService(Context.AUDIO_SERVICE) as AudioManager).ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        runCatching { play(click, AudioAttributes.USAGE_ASSISTANCE_SONIFICATION) }
    }

    /** Plays [pcm] once, stopping whatever was playing. */
    fun play(pcm: ShortArray, usage: Int = AudioAttributes.USAGE_MEDIA) {
        stop()
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(ToneMath.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(maxOf(pcm.size * 2, 64))
            .build().apply { write(pcm, 0, pcm.size); play() }
    }

    fun stop() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }
}
