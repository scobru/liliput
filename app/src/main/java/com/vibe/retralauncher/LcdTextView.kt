package com.vibe.retralauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View

/** Single-line mixed-case text drawn with the bundled VT323 font (LCD style). */
class LcdTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        typeface = font(context)
    }

    var text: String = ""
        private set

    /** Center text horizontally inside the view. */
    var centered: Boolean = false
        set(value) { field = value; invalidate() }

    init {
        setSizeSp(16f)
    }

    fun setColor(value: Int) {
        paint.color = value
        invalidate()
    }

    fun setText(value: String) {
        if (value == text) return
        text = value
        contentDescription = value // read by TalkBack, since the text is drawn by hand
        invalidate()
        requestLayout()
    }

    fun setSizeSp(sp: Float) {
        val modern = ThemeManager.modern(context)
        // Modern: titles in medium weight, as One UI does
        paint.typeface = if (modern && sp >= 20f) Typeface.create("sans-serif-medium", Typeface.NORMAL) else font(context)
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp * ThemeManager.textScale(context), resources.displayMetrics)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val fm = paint.fontMetrics
        val w = paint.measureText(text).toInt() + paddingLeft + paddingRight
        val h = (fm.descent - fm.ascent).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val x = if (centered) (width - paint.measureText(text)) / 2f else paddingLeft.toFloat()
        canvas.drawText(text, x, paddingTop - paint.fontMetrics.ascent, paint)
    }

    companion object {
        private var cached: Typeface? = null
        /** VT323 in the Retro style, the system sans in Modern. */
        fun font(context: Context): Typeface = if (ThemeManager.modern(context)) Typeface.SANS_SERIF
            else cached ?: Typeface.createFromAsset(context.assets, "vt323.ttf").also { cached = it }
    }
}
