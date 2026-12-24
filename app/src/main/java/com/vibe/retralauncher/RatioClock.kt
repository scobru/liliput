package com.vibe.retralauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

object RatioClockPrefs {
    private const val PREFS = "ratio_prefs"
    private const val KEY_STYLE = "clock_style"
    private const val KEY_24H = "clock_24h"
    private const val KEY_SECONDS = "clock_seconds"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun style(c: Context): ClockStyle = ClockStyle.fromKey(prefs(c).getString(KEY_STYLE, null))
    fun setStyle(c: Context, style: ClockStyle) = prefs(c).edit().putString(KEY_STYLE, style.name).apply()

    fun use24h(c: Context): Boolean {
        val p = prefs(c)
        return if (p.contains(KEY_24H)) p.getBoolean(KEY_24H, true) else DateFormat.is24HourFormat(c)
    }

    fun setUse24h(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_24H, on).apply()

    fun showSeconds(c: Context): Boolean = prefs(c).getBoolean(KEY_SECONDS, false)
    fun setShowSeconds(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_SECONDS, on).apply()
}

/** Minimalist Ratio analog clock drawn with Canvas. */
class RatioAnalogClockView(
    context: Context,
    private val p: ThemeManager.Palette,
    var showSeconds: Boolean = false
) : View(context) {

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.divider
        style = Paint.Style.STROKE
        strokeWidth = Lcd.dpF(context, 1.5f)
    }
    private val hourMarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        strokeWidth = Lcd.dpF(context, 2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val minMarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.tertiary
        strokeWidth = Lcd.dpF(context, 1f)
        strokeCap = Paint.Cap.ROUND
    }
    private val hourHandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        strokeWidth = Lcd.dpF(context, 4f)
        strokeCap = Paint.Cap.ROUND
    }
    private val minHandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        strokeWidth = Lcd.dpF(context, 2.2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val secHandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.accentText
        strokeWidth = Lcd.dpF(context, 1.2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.accent
        style = Paint.Style.FILL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val target = Lcd.dp(context, 172)
        val w = resolveSize(target, widthMeasureSpec)
        val h = resolveSize(target, heightMeasureSpec)
        val s = min(w, h)
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) * 0.88f

        canvas.drawCircle(cx, cy, r, circlePaint)
        for (i in 0 until 60) {
            val angle = Math.toRadians((i * 6 - 90).toDouble())
            val isHour = i % 5 == 0
            val inner = r * (if (isHour) 0.84f else 0.90f)
            val outer = r * 0.95f
            canvas.drawLine(
                cx + (inner * cos(angle)).toFloat(),
                cy + (inner * sin(angle)).toFloat(),
                cx + (outer * cos(angle)).toFloat(),
                cy + (outer * sin(angle)).toFloat(),
                if (isHour) hourMarkPaint else minMarkPaint
            )
        }

        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR)
        val minute = cal.get(Calendar.MINUTE)
        val second = cal.get(Calendar.SECOND)

        val hAngle = Math.toRadians(((hour + minute / 60f) * 30 - 90).toDouble())
        canvas.drawLine(cx, cy, cx + (r * 0.50f * cos(hAngle)).toFloat(), cy + (r * 0.50f * sin(hAngle)).toFloat(), hourHandPaint)

        val mAngle = Math.toRadians(((minute + second / 60f) * 6 - 90).toDouble())
        canvas.drawLine(cx, cy, cx + (r * 0.72f * cos(mAngle)).toFloat(), cy + (r * 0.72f * sin(mAngle)).toFloat(), minHandPaint)

        if (showSeconds) {
            val sAngle = Math.toRadians((second * 6 - 90).toDouble())
            canvas.drawLine(cx, cy, cx + (r * 0.80f * cos(sAngle)).toFloat(), cy + (r * 0.80f * sin(sAngle)).toFloat(), secHandPaint)
        }
        canvas.drawCircle(cx, cy, Lcd.dpF(context, 4f), centerPaint)
    }
}

/** Flip clock with subtle 3D flip animation on changed digits. */
class RatioFlipClockView(
    context: Context,
    private val p: ThemeManager.Palette,
    private val use24h: Boolean,
    private val showSeconds: Boolean
) : LinearLayout(context) {

    private val digitViews = mutableListOf<TextView>()
    private val prevDigits = CharArray(6) { ' ' }
    private var ampmView: TextView? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        val count = if (showSeconds) 8 else 5
        val digitSp = if (showSeconds) 44f else 56f
        val digitWidth = Lcd.dp(context, if (showSeconds) 34 else 42)
        for (i in 0 until count) {
            if (i == 2 || (showSeconds && i == 5)) {
                row.addView(TextView(context).apply {
                    text = ":"
                    setTextColor(p.tertiary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (showSeconds) 34f else 42f)
                    typeface = LcdTextView.interLight(context)
                    setPadding(Lcd.dp(context, 3), 0, Lcd.dp(context, 3), 0)
                })
            } else {
                val tv = TextView(context).apply {
                    text = "0"
                    setTextColor(p.fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, digitSp)
                    typeface = LcdTextView.interSemibold(context)
                    gravity = Gravity.CENTER
                    background = Lcd.tileBg(context, p, 8f)
                    setPadding(0, Lcd.dp(context, 4), 0, Lcd.dp(context, 4))
                }
                digitViews.add(tv)
                row.addView(tv, LayoutParams(digitWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    val m = Lcd.dp(context, 2)
                    marginStart = m; marginEnd = m
                })
            }
        }
        addView(row)
        if (!use24h) {
            ampmView = TextView(context).apply {
                setTextColor(p.accentText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = LcdTextView.interMedium(context)
                letterSpacing = 0.2f
                setPadding(0, Lcd.dp(context, 4), 0, 0)
            }
            addView(ampmView)
        }
        update(animate = false)
    }

    fun update(animate: Boolean = true) {
        val cal = Calendar.getInstance()
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val hour = if (use24h) hour24 else (if (hour24 % 12 == 0) 12 else hour24 % 12)
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)
        val str = if (showSeconds) "%02d%02d%02d".format(Locale.US, hour, min, sec)
        else "%02d%02d".format(Locale.US, hour, min)

        ampmView?.text = if (hour24 < 12) "AM" else "PM"
        str.forEachIndexed { i, c ->
            val v = digitViews.getOrNull(i) ?: return@forEachIndexed
            if (prevDigits[i] != c) {
                if (animate && prevDigits[i] != ' ') flipDigit(v, c.toString()) else v.text = c.toString()
                prevDigits[i] = c
            }
        }
    }

    private fun flipDigit(view: TextView, value: String) {
        val outAnim = ObjectAnimator.ofFloat(view, View.ROTATION_X, 0f, -90f).apply { duration = 120 }
        val inAnim = ObjectAnimator.ofFloat(view, View.ROTATION_X, 90f, 0f).apply { duration = 120 }
        outAnim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { view.text = value }
        })
        AnimatorSet().apply { playSequentially(outAnim, inAnim); start() }
    }
}

/** shortcut: the words of Word Clock stay in English; other languages need their own grammar in [ClockStyle.format]. */
private fun ClockStyle.text(c: Context, cal: Calendar, use24h: Boolean, showSeconds: Boolean) =
    format(cal, use24h, showSeconds).replace("% of day", c.t("% of day"))

/** Hero clock block for Ratio Root home screen. */
class RatioClockHeroView(
    context: Context,
    private val p: ThemeManager.Palette
) : LinearLayout(context) {

    private var style = RatioClockPrefs.style(context)
    private var use24h = RatioClockPrefs.use24h(context)
    private var showSeconds = RatioClockPrefs.showSeconds(context)

    private var analogView: RatioAnalogClockView? = null
    private var flipView: RatioFlipClockView? = null
    private var textView: TextView? = null
    private val dateView: TextView
    private val datePattern = DateFormat.getBestDateTimePattern(I18n.locale(context), "EEEEMMMMd") // each language has its own order

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(Lcd.dp(context, 16), Lcd.dp(context, 36), Lcd.dp(context, 16), Lcd.dp(context, 18))

        when (style) {
            ClockStyle.ANALOG -> {
                analogView = RatioAnalogClockView(context, p, showSeconds)
                addView(analogView)
            }
            ClockStyle.FLIP -> {
                flipView = RatioFlipClockView(context, p, use24h, showSeconds)
                addView(flipView)
            }
            else -> {
                textView = TextView(context).apply {
                    gravity = Gravity.CENTER
                    setTextColor(p.fg)
                    includeFontPadding = false
                    when (style) {
                        ClockStyle.MINIMAL -> {
                            typeface = LcdTextView.ratioLight(context)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (showSeconds) 50f else 62f)
                            letterSpacing = -0.02f
                        }
                        ClockStyle.BOLD -> {
                            typeface = LcdTextView.interSemibold(context)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (showSeconds) 48f else 60f)
                            letterSpacing = -0.02f
                        }
                        ClockStyle.WORD -> {
                            typeface = LcdTextView.interLight(context)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                            setLineSpacing(Lcd.dpF(context, 2f), 1f)
                        }
                        ClockStyle.BINARY -> {
                            typeface = LcdTextView.interMedium(context)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                            letterSpacing = 0.2f
                        }
                        ClockStyle.BAR -> {
                            typeface = LcdTextView.interRegular(context)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                        }
                        else -> {}
                    }
                }
                addView(textView)
            }
        }

        dateView = TextView(context).apply {
            setTextColor(p.dim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = LcdTextView.interLight(context)
            gravity = Gravity.CENTER
            setPadding(0, Lcd.dp(context, 6), 0, 0)
        }
        addView(dateView)

        setOnClickListener {
            Sounds.key(context)
            SystemApps.alarms(context)
        }
        setOnLongClickListener {
            Sounds.key(context)
            context.startActivity(Intent(context, ClockPickerActivity::class.java))
            true
        }
        tick()
    }

    fun tick() {
        val cal = Calendar.getInstance()
        analogView?.invalidate()
        flipView?.update(animate = true)
        textView?.let { tv ->
            val next = style.text(context, cal, use24h, showSeconds)
            if (tv.text.toString() != next) tv.text = next
        }
        val nextDate = SimpleDateFormat(datePattern, I18n.locale(context)).format(Date(cal.timeInMillis))
        if (dateView.text.toString() != nextDate) dateView.text = nextDate
    }
}

/** Clock style picker with live previews for all 7 Ratio styles + 24h / seconds toggles. */
class ClockPickerActivity : LcdScreen() {
    override val screenTitle = "Clock style"

    override fun build() {
        val current = RatioClockPrefs.style(this)
        val use24 = RatioClockPrefs.use24h(this)
        val sec = RatioClockPrefs.showSeconds(this)

        val opts = Lcd.box(this, p, t("Format"))
        opts.addView(Lcd.row(this, p, t("24-hour clock"), if (use24) t("ON") else t("OFF")) {
            RatioClockPrefs.setUse24h(this, !use24); render()
        })
        opts.addView(Lcd.row(this, p, t("Show seconds"), if (sec) t("ON") else t("OFF")) {
            RatioClockPrefs.setShowSeconds(this, !sec); render()
        })
        add(opts)

        val cal = Calendar.getInstance()
        ClockStyle.entries.forEach { style ->
            val selected = style == current
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = Lcd.tileBg(this@ClockPickerActivity, p, 10f)
                if (selected) {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = Lcd.dpF(this@ClockPickerActivity, 10f)
                        setColor(p.card)
                        setStroke(Lcd.dp(this@ClockPickerActivity, 2), p.accent)
                    }
                }
                val pad = Lcd.dp(this@ClockPickerActivity, 14)
                setPadding(pad, pad, pad, pad)
                setOnClickListener {
                    Sounds.key(this@ClockPickerActivity)
                    RatioClockPrefs.setStyle(this@ClockPickerActivity, style)
                    render()
                }
            }

            card.addView(Lcd.row(
                this, p,
                t(style.displayName),
                if (selected) t("Active") else t("Select")
            ))

            when (style) {
                ClockStyle.ANALOG -> card.addView(RatioAnalogClockView(this, p, sec), LinearLayout.LayoutParams(Lcd.dp(this, 120), Lcd.dp(this, 120)))
                ClockStyle.FLIP -> card.addView(RatioFlipClockView(this, p, use24, sec))
                else -> card.addView(TextView(this).apply {
                    text = style.text(this@ClockPickerActivity, cal, use24, sec)
                    gravity = Gravity.CENTER
                    setTextColor(p.fg)
                    typeface = when (style) {
                        ClockStyle.BOLD -> LcdTextView.interSemibold(this@ClockPickerActivity)
                        ClockStyle.MINIMAL -> LcdTextView.ratioLight(this@ClockPickerActivity)
                        else -> LcdTextView.interRegular(this@ClockPickerActivity)
                    }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (style == ClockStyle.BAR) 16f else 30f)
                    setPadding(0, Lcd.dp(this@ClockPickerActivity, 8), 0, Lcd.dp(this@ClockPickerActivity, 4))
                })
            }

            add(card.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = Lcd.dp(this@ClockPickerActivity, 10) }
            })
        }
    }
}
