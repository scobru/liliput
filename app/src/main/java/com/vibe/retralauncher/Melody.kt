package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** Persistent saved melodies and optional active custom alarm tune. */
object MelodyStore {
    private const val PREFS = "mini_apps"
    private const val KEY_LIST = "melodies"
    private const val KEY_ALARM = "alarm_melody"

    data class Entry(
        val id: String,
        val name: String,
        val steps: IntArray,
        val scaleIdx: Int,
        val waveIdx: Int,
        val bpm: Int,
        val echo: Boolean = true
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("steps", MelodyMath.encodeSteps(steps))
            .put("scale", scaleIdx)
            .put("wave", waveIdx)
            .put("bpm", bpm)
            .put("echo", echo)

        companion object {
            fun fromJson(o: JSONObject): Entry? {
                val id = o.optString("id")
                if (id.isBlank()) return null
                return Entry(
                    id = id,
                    name = o.optString("name").ifBlank { "Tune" },
                    steps = MelodyMath.decodeSteps(o.optString("steps")),
                    scaleIdx = o.optInt("scale", 0).coerceIn(0, MelodyMath.scales.lastIndex),
                    waveIdx = o.optInt("wave", 0).coerceIn(0, MelodyMath.waves.lastIndex),
                    bpm = o.optInt("bpm", 110).coerceIn(70, 200),
                    echo = o.optBoolean("echo", true)
                )
            }
        }
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(c: Context): List<Entry> {
        val raw = prefs(c).getString(KEY_LIST, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Entry.fromJson(it) }
        }
    }

    private fun writeAll(c: Context, items: List<Entry>) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        prefs(c).edit().putString(KEY_LIST, arr.toString()).apply()
    }

    fun save(
        c: Context,
        name: String,
        steps: IntArray,
        scaleIdx: Int,
        waveIdx: Int,
        bpm: Int,
        echo: Boolean = true
    ): Entry {
        val cleanName = name.trim().ifEmpty { "Tune ${list(c).size + 1}" }
        val entry = Entry(
            id = "m_${System.currentTimeMillis()}",
            name = cleanName,
            steps = steps.copyOf(),
            scaleIdx = scaleIdx.coerceIn(0, MelodyMath.scales.lastIndex),
            waveIdx = waveIdx.coerceIn(0, MelodyMath.waves.lastIndex),
            bpm = bpm.coerceIn(70, 200),
            echo = echo
        )
        writeAll(c, listOf(entry) + list(c))
        return entry
    }

    fun delete(c: Context, id: String) {
        writeAll(c, list(c).filterNot { it.id == id })
        if (alarmId(c) == id) setAlarmId(c, null)
    }

    fun alarmId(c: Context): String? = prefs(c).getString(KEY_ALARM, null)?.takeIf { it.isNotBlank() }

    fun setAlarmId(c: Context, id: String?) {
        prefs(c).edit().apply {
            if (id.isNullOrBlank()) remove(KEY_ALARM) else putString(KEY_ALARM, id)
        }.apply()
    }

    fun alarmPcm(c: Context): ShortArray? {
        val id = alarmId(c) ?: return null
        val entry = list(c).firstOrNull { it.id == id } ?: return null
        if (entry.steps.all { it !in 0 until MelodyMath.ROWS }) return null
        return MelodyMath.synthPcm(
            entry.steps,
            entry.scaleIdx,
            entry.waveIdx,
            entry.bpm,
            volume = 0.62,
            echo = entry.echo
        )
    }
}

/** 16-step polyphonic ringtone & ambient melody maker with delicate acoustic voices & custom alarm assignment. */
class MelodyActivity : LcdScreen() {
    override val screenTitle = "Melody"

    private val bpms = listOf(75, 90, 110, 125, 145, 170)
    private var steps = MelodyMath.generate("Lullaby", 42)
    private var scaleIdx = 0
    private var waveIdx = 0
    private var styleIdx = 0
    private var bpmIdx = 2
    @Volatile private var echo = true
    private var seed = 77

    @Volatile private var playing = false
    private var playThread: Thread? = null
    private var track: AudioTrack? = null
    private val previewLock = Any()
    private var previewTrack: AudioTrack? = null
    private var gridView: MelodyGridView? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        val pPrefs = getSharedPreferences("mini_apps", MODE_PRIVATE)
        pPrefs.getString("melody_draft_steps", null)?.let { steps = MelodyMath.decodeSteps(it) }
        scaleIdx = pPrefs.getInt("melody_draft_scale", 0).coerceIn(0, MelodyMath.scales.lastIndex)
        waveIdx = pPrefs.getInt("melody_draft_wave", 0).coerceIn(0, MelodyMath.waves.lastIndex)
        bpmIdx = pPrefs.getInt("melody_draft_bpm", 2).coerceIn(0, bpms.lastIndex)
        echo = pPrefs.getBoolean("melody_draft_echo", true)
        super.onCreate(savedInstanceState)
    }

    override fun build() {
        val playLabel = if (playing) t("Stop") else t("Play")
        val echoLabel = if (echo) t("Echo: On") else t("Echo: Off")
        add(Lcd.keyRow(this, p, listOf(playLabel, t("Random"), echoLabel), 14f) { k ->
            when (k) {
                playLabel -> togglePlay()
                t("Random") -> randomize()
                echoLabel -> { echo = !echo; saveDraft(); render() }
            }
        })

        val soundLabel = t("Sound: {0}", t(MelodyMath.waves[waveIdx]))
        val scaleLabel = t("Scale: {0}", t(MelodyMath.scales[scaleIdx].name))
        add(Lcd.keyRow(this, p, listOf(soundLabel, scaleLabel), 13f) { k ->
            when (k) {
                soundLabel -> {
                    waveIdx = (waveIdx + 1) % MelodyMath.waves.size
                    saveDraft()
                    if (!playing) previewNote(3)
                    render()
                }
                scaleLabel -> { scaleIdx = (scaleIdx + 1) % MelodyMath.scales.size; saveDraft(); render() }
            }
        })

        val styleLabel = t("Style: {0}", t(MelodyMath.styles[styleIdx]))
        val bpmLabel = "${bpms[bpmIdx]} BPM"
        add(Lcd.keyRow(this, p, listOf(styleLabel, bpmLabel), 13f) { k ->
            when (k) {
                styleLabel -> {
                    styleIdx = (styleIdx + 1) % MelodyMath.styles.size
                    randomize()
                }
                bpmLabel -> { bpmIdx = (bpmIdx + 1) % bpms.size; saveDraft(); render() }
            }
        })

        val grid = MelodyGridView(
            this,
            p,
            steps,
            onPreview = { row -> previewNote(row) },
            onChange = { saveDraft() }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Lcd.dp(this@MelodyActivity, 210)
            ).apply { topMargin = Lcd.dp(this@MelodyActivity, 10) }
        }
        gridView = grid
        add(grid)

        add(Lcd.text(this, t("Tap or drag to place notes"), 13f, p.dim).apply {
            setPadding(0, Lcd.dp(this@MelodyActivity, 4), 0, Lcd.dp(this@MelodyActivity, 4))
        })

        add(Lcd.keyRow(this, p, listOf(t("Clear"), t("Save"), t("Use as alarm")), 14f) { k ->
            when (k) {
                t("Clear") -> {
                    steps.fill(-1)
                    gridView?.invalidate()
                    saveDraft()
                }
                t("Save") -> promptSave(useAsAlarm = false)
                t("Use as alarm") -> promptSave(useAsAlarm = true)
            }
        })

        val saved = MelodyStore.list(this)
        val alarmId = MelodyStore.alarmId(this)
        val box = Lcd.box(this, p, t("Saved melodies"))
        if (saved.isEmpty()) {
            box.addView(Lcd.wrapped(this, t("No saved melodies yet."), p.dim, 14f))
        } else {
            saved.forEach { entry ->
                val tag = if (entry.id == alarmId) "* ${t("Alarm")}" else "${entry.bpm} BPM"
                box.addView(Lcd.row(this, p, entry.name, tag) { showEntryMenu(entry) })
            }
        }
        if (alarmId != null) {
            box.addView(Lcd.row(this, p, t("Use system alarm"), ">") {
                MelodyStore.setAlarmId(this, null)
                Toast.makeText(this, t("System alarm restored"), Toast.LENGTH_SHORT).show()
                render()
            })
        }
        add(box)
    }

    private fun saveDraft() {
        getSharedPreferences("mini_apps", MODE_PRIVATE).edit()
            .putString("melody_draft_steps", MelodyMath.encodeSteps(steps))
            .putInt("melody_draft_scale", scaleIdx)
            .putInt("melody_draft_wave", waveIdx)
            .putInt("melody_draft_bpm", bpmIdx)
            .putBoolean("melody_draft_echo", echo)
            .apply()
    }

    private fun randomize() {
        seed = seed * 1103515245 + 12345
        val generated = MelodyMath.generate(MelodyMath.styles[styleIdx], seed)
        for (i in 0 until MelodyMath.STEPS) steps[i] = generated[i]
        saveDraft()
        render()
    }

    private fun promptSave(useAsAlarm: Boolean) {
        if (steps.all { it !in 0 until MelodyMath.ROWS }) {
            Toast.makeText(this, t("Add at least one note first"), Toast.LENGTH_SHORT).show()
            return
        }
        val input = Lcd.input(this, p, t("Melody name")).apply {
            setText(t("Tune {0}", MelodyStore.list(this@MelodyActivity).size + 1))
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(if (useAsAlarm) t("Save & use as alarm") else t("Save melody"))
            .setView(input)
            .setPositiveButton(t("Save")) { _, _ ->
                val saved = MelodyStore.save(this, input.text.toString(), steps, scaleIdx, waveIdx, bpms[bpmIdx], echo)
                if (useAsAlarm) {
                    MelodyStore.setAlarmId(this, saved.id)
                    Toast.makeText(this, t("Alarm melody set"), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, t("Saved"), Toast.LENGTH_SHORT).show()
                }
                render()
            }
            .setNegativeButton(t("Cancel"), null)
            .show()
    }

    private fun showEntryMenu(entry: MelodyStore.Entry) {
        val options = arrayOf(t("Load"), t("Use as alarm"), t("Delete"))
        AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setItems(options) { _, idx ->
                when (idx) {
                    0 -> {
                        for (i in 0 until MelodyMath.STEPS) steps[i] = entry.steps[i]
                        scaleIdx = entry.scaleIdx
                        waveIdx = entry.waveIdx
                        bpmIdx = bpms.indexOfFirst { it == entry.bpm }.let { if (it >= 0) it else 2 }
                        echo = entry.echo
                        saveDraft()
                        render()
                    }
                    1 -> {
                        MelodyStore.setAlarmId(this, entry.id)
                        Toast.makeText(this, t("Alarm melody set"), Toast.LENGTH_SHORT).show()
                        render()
                    }
                    2 -> {
                        MelodyStore.delete(this, entry.id)
                        render()
                    }
                }
            }
            .show()
    }

    private fun togglePlay() {
        if (playing) {
            stopPlay()
            render()
            return
        }
        startPlay()
        render()
    }

    private fun startPlay() {
        stopPreview()
        stopPlay()
        playing = true
        val t = Thread {
            val rate = MelodyMath.RATE
            val minBuf = AudioTrack.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val at = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return@Thread
            track = at
            runCatching { at.play() }
            val synth = MelodyMath.VoiceEngine()
            var step = 0
            while (playing) {
                val curStep = step
                val bpm = bpms[bpmIdx.coerceIn(0, bpms.lastIndex)]
                val sIdx = scaleIdx.coerceIn(0, MelodyMath.scales.lastIndex)
                val wIdx = waveIdx.coerceIn(0, MelodyMath.waves.lastIndex)
                val noteIdx = steps[curStep]
                if (noteIdx in 0 until MelodyMath.ROWS) {
                    synth.trigger(MelodyMath.scales[sIdx].hz[noteIdx], wIdx)
                }
                val stepSamples = rate * MelodyMath.stepMs(bpm) / 1000
                val pcm = synth.renderSamples(stepSamples, volume = 0.36, echo = echo)
                uiHandler.post { gridView?.setPlayStep(curStep) }
                val written = runCatching { at.write(pcm, 0, pcm.size) }.getOrElse { -1 }
                if (written < 0) break
                step = (step + 1) % MelodyMath.STEPS
            }
            uiHandler.post { gridView?.setPlayStep(-1) }
            runCatching { at.stop() }
            runCatching { at.release() }
            if (track === at) track = null
        }
        playThread = t
        t.start()
    }

    private fun previewNote(noteRow: Int) {
        if (playing) return
        val sIdx = scaleIdx.coerceIn(0, MelodyMath.scales.lastIndex)
        val wIdx = waveIdx.coerceIn(0, MelodyMath.waves.lastIndex)
        val eOn = echo
        val hz = MelodyMath.scales[sIdx].hz[noteRow.coerceIn(0, MelodyMath.ROWS - 1)]
        Thread {
            val pcm = MelodyMath.synthSingleNote(hz, wIdx, eOn)
            if (pcm.isEmpty() || playing) return@Thread
            synchronized(previewLock) {
                previewTrack?.let { runCatching { it.stop(); it.release() } }
                previewTrack = null
                if (playing) return@Thread
                previewTrack = runCatching {
                    AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(MelodyMath.RATE)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(pcm.size * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build().apply {
                            write(pcm, 0, pcm.size)
                            play()
                        }
                }.getOrNull()
            }
        }.start()
    }

    private fun stopPreview() {
        synchronized(previewLock) {
            previewTrack?.let { runCatching { it.stop(); it.release() } }
            previewTrack = null
        }
    }

    private fun stopPlay() {
        playing = false
        runCatching { track?.pause(); track?.flush() }
        playThread?.join(250)
        playThread = null
        gridView?.setPlayStep(-1)
    }

    override fun onPause() {
        stopPreview()
        if (playing) {
            stopPlay()
            render()
        }
        super.onPause()
    }

    override fun onDestroy() {
        stopPreview()
        stopPlay()
        super.onDestroy()
    }
}

private class MelodyGridView(
    context: Context,
    private val p: ThemeManager.Palette,
    private val steps: IntArray,
    private val onPreview: (Int) -> Unit,
    private val onChange: () -> Unit
) : View(context) {
    private val bgPaint = Paint().apply { color = p.card; style = Paint.Style.FILL }
    private val beatPaint = Paint().apply { color = p.tileFill; style = Paint.Style.FILL }
    private val playColPaint = Paint().apply {
        color = ThemeManager.blend(p.accent, p.bg, 0.72f)
        style = Paint.Style.FILL
    }
    private val notePaint = Paint().apply { color = p.fg; style = Paint.Style.FILL }
    private val activeNotePaint = Paint().apply { color = p.accent; style = Paint.Style.FILL }
    private val gridPaint = Paint().apply { color = p.divider; strokeWidth = 1f; style = Paint.Style.STROKE }
    private val borderPaint = Paint().apply {
        color = p.fg
        strokeWidth = Lcd.dpF(context, 1.5f)
        style = Paint.Style.STROKE
    }
    private var playStep = -1
    private var dragModeSet = true

    fun setPlayStep(step: Int) {
        if (playStep != step) {
            playStep = step
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cw = w / MelodyMath.STEPS
        val ch = h / MelodyMath.ROWS
        val inset = Lcd.dpF(context, 2f)

        for (s in 0 until MelodyMath.STEPS) {
            val left = s * cw
            val right = (s + 1) * cw
            if ((s / 4) % 2 == 1) canvas.drawRect(left, 0f, right, h, beatPaint)
            if (s == playStep) canvas.drawRect(left, 0f, right, h, playColPaint)

            val noteRow = steps[s]
            if (noteRow in 0 until MelodyMath.ROWS) {
                val visualRow = MelodyMath.ROWS - 1 - noteRow
                val top = visualRow * ch + inset
                val bottom = (visualRow + 1) * ch - inset
                canvas.drawRect(
                    left + inset,
                    top,
                    right - inset,
                    bottom,
                    if (s == playStep) activeNotePaint else notePaint
                )
            }
        }

        for (s in 1 until MelodyMath.STEPS) {
            val px = s * cw
            canvas.drawLine(px, 0f, px, h, gridPaint)
        }
        for (r in 1 until MelodyMath.ROWS) {
            val py = r * ch
            canvas.drawLine(0f, py, w, py, gridPaint)
        }
        canvas.drawRect(1f, 1f, w - 1f, h - 1f, borderPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cw = (width.toFloat() / MelodyMath.STEPS).coerceAtLeast(1f)
        val ch = (height.toFloat() / MelodyMath.ROWS).coerceAtLeast(1f)
        val step = (event.x / cw).toInt().coerceIn(0, MelodyMath.STEPS - 1)
        val visualRow = (event.y / ch).toInt().coerceIn(0, MelodyMath.ROWS - 1)
        val noteRow = MelodyMath.ROWS - 1 - visualRow

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragModeSet = steps[step] != noteRow
                steps[step] = if (dragModeSet) noteRow else -1
                if (dragModeSet) onPreview(noteRow) else Sounds.key(context)
                invalidate()
                onChange()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val target = if (dragModeSet) noteRow else -1
                if (steps[step] != target) {
                    steps[step] = target
                    invalidate()
                    onChange()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
