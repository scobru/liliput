package com.vibe.retralauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class RatioIconKind {
    PREV, PLAY, PAUSE, NEXT, APPS_DOTS, SETTINGS, SEARCH
}

/** Crisp geometric Canvas icons (replaces inconsistent system emojis). */
class RatioIconView(
    context: Context,
    private val kind: RatioIconKind,
    private val color: Int,
    private val sizeDp: Int = 20
) : View(context) {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = this@RatioIconView.color
        style = Paint.Style.STROKE
        strokeWidth = Lcd.dpF(context, 1.8f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = this@RatioIconView.color
        style = Paint.Style.FILL
    }
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = Lcd.dp(context, sizeDp)
        setMeasuredDimension(resolveSize(s, widthMeasureSpec), resolveSize(s, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) * 0.34f

        when (kind) {
            RatioIconKind.PREV -> {
                path.reset()
                path.moveTo(cx + r * 0.45f, cy - r * 0.85f)
                path.lineTo(cx - r * 0.55f, cy)
                path.lineTo(cx + r * 0.45f, cy + r * 0.85f)
                canvas.drawPath(path, strokePaint)
            }
            RatioIconKind.NEXT -> {
                path.reset()
                path.moveTo(cx - r * 0.45f, cy - r * 0.85f)
                path.lineTo(cx + r * 0.55f, cy)
                path.lineTo(cx - r * 0.45f, cy + r * 0.85f)
                canvas.drawPath(path, strokePaint)
            }
            RatioIconKind.PLAY -> {
                path.reset()
                path.moveTo(cx - r * 0.55f, cy - r * 0.82f)
                path.lineTo(cx + r * 0.85f, cy)
                path.lineTo(cx - r * 0.55f, cy + r * 0.82f)
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            RatioIconKind.PAUSE -> {
                val barW = Lcd.dpF(context, 2.6f)
                val gap = Lcd.dpF(context, 2.6f)
                val top = cy - r * 0.78f
                val bot = cy + r * 0.78f
                canvas.drawRoundRect(cx - gap - barW, top, cx - gap, bot, barW, barW, fillPaint)
                canvas.drawRoundRect(cx + gap, top, cx + gap + barW, bot, barW, barW, fillPaint)
            }
            RatioIconKind.APPS_DOTS -> {
                val step = r * 0.78f
                val dotR = Lcd.dpF(context, 1.55f)
                for (row in -1..1) {
                    for (col in -1..1) {
                        canvas.drawCircle(cx + col * step, cy + row * step, dotR, fillPaint)
                    }
                }
            }
            RatioIconKind.SETTINGS -> {
                val left = cx - r
                val right = cx + r
                val y1 = cy - r * 0.45f
                val y2 = cy + r * 0.45f
                canvas.drawLine(left, y1, right, y1, strokePaint)
                canvas.drawLine(left, y2, right, y2, strokePaint)
                val knobR = Lcd.dpF(context, 2.3f)
                canvas.drawCircle(cx + r * 0.35f, y1, knobR, fillPaint)
                canvas.drawCircle(cx - r * 0.35f, y2, knobR, fillPaint)
            }
            RatioIconKind.SEARCH -> {
                val lensR = r * 0.68f
                val lx = cx - r * 0.16f
                val ly = cy - r * 0.16f
                canvas.drawCircle(lx, ly, lensR, strokePaint)
                val off = lensR * 0.72f
                canvas.drawLine(lx + off, ly + off, cx + r * 0.88f, cy + r * 0.88f, strokePaint)
            }
        }
    }
}

/** Line-art weather icon matching Ratio's weather card (sun in accent, cloud in fg). */
class RatioWeatherIconView(
    context: Context,
    private val code: Int,
    private val p: ThemeManager.Palette
) : View(context) {

    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.accentText
        style = Paint.Style.STROKE
        strokeWidth = Lcd.dpF(context, 1.6f)
        strokeCap = Paint.Cap.ROUND
    }
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        style = Paint.Style.STROKE
        strokeWidth = Lcd.dpF(context, 1.7f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = Lcd.dp(context, 28)
        setMeasuredDimension(resolveSize(s, widthMeasureSpec), resolveSize(s, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val clear = code == 0
        val partly = code in 1..2
        val rain = code in 51..67 || code in 80..82
        val snow = code in 71..77 || code in 85..86
        val storm = code >= 95

        if (clear || partly) {
            val sx = if (clear) w * 0.5f else w * 0.65f
            val sy = if (clear) h * 0.5f else h * 0.36f
            val sr = if (clear) w * 0.18f else w * 0.13f
            canvas.drawCircle(sx, sy, sr, sunPaint)
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                val r1 = sr * 1.45f
                val r2 = sr * 1.85f
                canvas.drawLine(
                    sx + (r1 * cos(a)).toFloat(), sy + (r1 * sin(a)).toFloat(),
                    sx + (r2 * cos(a)).toFloat(), sy + (r2 * sin(a)).toFloat(),
                    sunPaint
                )
            }
        }
        if (!clear) {
            val baseY = if (rain || snow || storm) h * 0.62f else h * 0.68f
            path.reset()
            path.moveTo(w * 0.24f, baseY)
            path.lineTo(w * 0.72f, baseY)
            path.cubicTo(w * 0.84f, baseY, w * 0.84f, baseY - h * 0.20f, w * 0.68f, baseY - h * 0.20f)
            path.cubicTo(w * 0.66f, baseY - h * 0.38f, w * 0.42f, baseY - h * 0.38f, w * 0.38f, baseY - h * 0.22f)
            path.cubicTo(w * 0.18f, baseY - h * 0.22f, w * 0.16f, baseY, w * 0.24f, baseY)
            canvas.drawPath(path, cloudPaint)
        }
        if (rain) {
            for (i in 0..2) {
                val x = w * (0.33f + i * 0.16f)
                canvas.drawLine(x, h * 0.70f, x - Lcd.dpF(context, 2f), h * 0.84f, sunPaint)
            }
        } else if (snow) {
            for (i in 0..2) {
                val x = w * (0.33f + i * 0.16f)
                canvas.drawCircle(x, h * 0.77f, Lcd.dpF(context, 1.3f), cloudPaint)
            }
        } else if (storm) {
            path.reset()
            path.moveTo(w * 0.52f, h * 0.64f)
            path.lineTo(w * 0.42f, h * 0.77f)
            path.lineTo(w * 0.52f, h * 0.77f)
            path.lineTo(w * 0.44f, h * 0.90f)
            canvas.drawPath(path, sunPaint)
        }
    }
}

/** Smooth hourly temperature curve with vertical guide + accent dot at current hour. */
class RatioWeatherCurveView(
    context: Context,
    private val temps: List<Float>,
    private val currentHour: Int,
    private val rain: Int?,
    private val wind: Int?,
    private val humidity: Int?,
    private val showHumidity: Boolean,
    private val p: ThemeManager.Palette
) : View(context) {

    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        style = Paint.Style.STROKE
        strokeWidth = Lcd.dpF(context, 2.2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.divider
        style = Paint.Style.STROKE
        strokeWidth = Lcd.dpF(context, 1f)
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(64, Color.red(p.accent), Color.green(p.accent), Color.blue(p.accent))
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.accent
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        textSize = Lcd.dpF(context, 10.5f)
        typeface = LcdTextView.interRegular(context)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.tertiary
        textSize = Lcd.dpF(context, 9.5f)
        typeface = LcdTextView.interLight(context)
    }
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = Lcd.dp(context, 112)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (temps.size < 2) return

        val padX = Lcd.dpF(context, 6f)
        val topY = Lcd.dpF(context, 34f)
        val botY = height - Lcd.dpF(context, 14f)
        val drawW = (width - padX * 2).coerceAtLeast(1f)
        val drawH = (botY - topY).coerceAtLeast(1f)

        val minT = temps.minOrNull() ?: 0f
        val maxT = temps.maxOrNull() ?: 1f
        val span = (maxT - minT).coerceAtLeast(2f)

        fun pt(idx: Int): Pair<Float, Float> {
            val x = padX + drawW * idx / (temps.size - 1).toFloat()
            val norm = (temps[idx] - minT) / span
            val y = botY - norm * drawH
            return x to y
        }

        val points = temps.indices.map(::pt)
        path.reset()
        path.moveTo(points[0].first, points[0].second)
        for (i in 0 until points.lastIndex) {
            val (x0, y0) = points[i]
            val (x1, y1) = points[i + 1]
            val midX = (x0 + x1) / 2f
            path.cubicTo(midX, y0, midX, y1, x1, y1)
        }
        canvas.drawPath(path, curvePaint)

        val markerIdx = currentHour.coerceIn(0, points.lastIndex)
        val (mx, my) = points[markerIdx]
        canvas.drawLine(mx, Lcd.dpF(context, 12f), mx, height.toFloat(), guidePaint)
        canvas.drawCircle(mx, my, Lcd.dpF(context, 8f), haloPaint)
        canvas.drawCircle(mx, my, Lcd.dpF(context, 4.2f), dotPaint)

        val lines = if (showHumidity) {
            listOfNotNull(
                humidity?.let { context.t("humidity: {0}%", it) },
                rain?.let { context.t("rain: {0}%", it) }
            )
        } else {
            listOfNotNull(
                rain?.let { context.t("rain: {0}%", it) },
                wind?.let { context.t("wind: {0}km/h", it) }
            )
        }

        if (lines.isNotEmpty()) {
            val maxLineW = lines.maxOf { labelPaint.measureText(it) }.coerceAtLeast(subPaint.measureText(context.t("today")))
            val textX = if (mx + maxLineW + Lcd.dpF(context, 14f) < width) {
                mx + Lcd.dpF(context, 8f)
            } else {
                (mx - maxLineW - Lcd.dpF(context, 8f)).coerceAtLeast(padX)
            }
            canvas.drawText(context.t("today"), textX, Lcd.dpF(context, 12f), subPaint)
            lines.forEachIndexed { idx, txt ->
                canvas.drawText(txt, textX, Lcd.dpF(context, 25f + idx * 12f), labelPaint)
            }
        }
    }
}

/** 24-hour Screen Time sparkline bars with accent highlight on active peak/recent bars. */
class RatioSparkBarsView(
    context: Context,
    private val buckets: LongArray,
    private val p: ThemeManager.Palette
) : View(context) {

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = Lcd.dp(context, 36)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (buckets.isEmpty()) return
        val maxVal = (buckets.maxOrNull() ?: 0L).coerceAtLeast(1L)
        val count = buckets.size
        val step = width.toFloat() / count
        val barW = (step * 0.56f).coerceAtLeast(Lcd.dpF(context, 2f))
        val minH = Lcd.dpF(context, 3f)
        val radius = barW / 2f
        val peakIdx = buckets.indices.maxByOrNull { buckets[it] } ?: -1

        for (i in 0 until count) {
            val v = buckets[i]
            val h = if (v <= 0L) minH else ((height - Lcd.dpF(context, 4f)) * v / maxVal.toFloat()).coerceAtLeast(minH)
            val left = i * step + (step - barW) / 2f
            barPaint.color = when {
                v > 0L && i == peakIdx -> p.accent
                v > 0L -> p.fg
                else -> p.divider
            }
            rect.set(left, height - h, left + barW, height.toFloat())
            canvas.drawRoundRect(rect, radius, radius, barPaint)
        }
    }
}

/** Minimalist Ratio pill toggle switch. */
class RatioPillSwitchView(
    context: Context,
    private val checked: Boolean,
    private val p: ThemeManager.Palette
) : View(context) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = Lcd.dp(context, 34)
        val h = Lcd.dp(context, 18)
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = height / 2f
        trackPaint.color = if (checked) p.accent else p.divider
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, r, r, trackPaint)

        thumbPaint.color = if (checked) p.onAccent else p.fg
        val pad = Lcd.dpF(context, 2.5f)
        val tr = r - pad
        val cx = if (checked) width - r else r
        canvas.drawCircle(cx, r, tr, thumbPaint)
    }
}
