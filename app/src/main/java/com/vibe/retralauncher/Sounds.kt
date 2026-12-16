package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast

/** Square-wave sounds, the same voice as the ringtones: a short click for keys, played only in normal ringer mode. */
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

/** Ringtones: Liliput's own monophonic tunes. Tap to hear one, then set it for calls, notifications or alarms. */
class RingtonesActivity : LcdScreen() {
    override val screenTitle = "Ringtones"
    private var playing: String? = null

    override fun build() {
        val box = Lcd.box(this, p, "Tunes")
        for (t in ToneMath.tunes) {
            val name = ToneMath.name(t)
            box.addView(Lcd.row(this, p, if (name == playing) "> $name" else name, "Set >") { menu(t) })
        }
        add(box)
        add(Lcd.keyRow(this, p, listOf(if (playing == null) "Play all" else "Stop"), 15f) {
            if (playing != null) stopTune() else play(ToneMath.tunes)
        })
        val keys = Lcd.box(this, p, "Key sounds")
        keys.addView(Lcd.row(this, p, "Click on keys", if (Sounds.on(this)) "ON" else "OFF") { Sounds.setOn(this, !Sounds.on(this)); render() })
        add(keys)
        add(Lcd.wrapped(this, "Setting a tune copies it to the phone's Ringtones, Notifications or Alarms folder.", p.dim, 14f))
    }

    private fun play(tunes: List<String>) {
        val notes = tunes.flatMap { ToneMath.parse(it) + Note(0.0, 600) }
        playing = if (tunes.size == 1) ToneMath.name(tunes[0]) else "all"
        Sounds.play(ToneMath.pcm(notes))
        val ms = notes.sumOf { it.ms }.toLong()
        val tag = playing
        root.postDelayed({ if (playing == tag) { playing = null; render() } }, ms)
        render()
    }

    private fun stopTune() { Sounds.stop(); playing = null; render() }

    private fun menu(tune: String) {
        val name = ToneMath.name(tune)
        play(listOf(tune))
        AlertDialog.Builder(this).setTitle(name)
            .setItems(arrayOf("Set as ringtone", "Set as notification sound", "Set as alarm")) { _, which ->
                set(tune, listOf(RingtoneManager.TYPE_RINGTONE, RingtoneManager.TYPE_NOTIFICATION, RingtoneManager.TYPE_ALARM)[which])
            }
            .setOnDismissListener { stopTune() }
            .show()
    }

    private fun set(tune: String, type: Int) {
        if (!Settings.System.canWrite(this)) {
            toast("Allow Liliput to change system settings, then set the tune again")
            startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        // shortcut: MediaStore folders need Android 10+; on older phones the tune is not offered as a ringtone.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) { toast("Needs Android 10 or later"); return }
        val name = ToneMath.name(tune)
        Net.async({ save(name, ToneMath.wav(ToneMath.pcm(ToneMath.parse(tune))), type) }) { r ->
            r.onSuccess { uri ->
                RingtoneManager.setActualDefaultRingtoneUri(this, type, uri)
                toast("$name set")
            }.onFailure { toast("Could not set: ${it.message}") }
        }
    }

    /** Writes the WAV into the shared folder for [type], replacing Liliput's earlier copy of the same tune. */
    private fun save(name: String, wav: ByteArray, type: Int): Uri {
        val (folder, flag) = when (type) {
            RingtoneManager.TYPE_NOTIFICATION -> "Notifications" to MediaStore.Audio.Media.IS_NOTIFICATION
            RingtoneManager.TYPE_ALARM -> "Alarms" to MediaStore.Audio.Media.IS_ALARM
            else -> "Ringtones" to MediaStore.Audio.Media.IS_RINGTONE
        }
        val file = "Liliput $name.wav"
        val audio = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        runCatching { // only our own earlier copies are visible to this app
            contentResolver.delete(audio, "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                arrayOf(file, "$folder/"))
        }
        val uri = contentResolver.insert(audio, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file)
            put(MediaStore.MediaColumns.TITLE, "Liliput $name")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/")
            put(flag, true)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: error("the phone refused the file")
        contentResolver.openOutputStream(uri)!!.use { it.write(wav) }
        contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onPause() {
        Sounds.stop(); playing = null
        super.onPause()
    }
}
