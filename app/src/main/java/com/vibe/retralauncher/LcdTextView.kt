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
        if (!customFont) {
            paint.typeface = if (!ThemeManager.retro(context) && sp >= 20f) interMedium(context) else font(context)
        }
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp * ThemeManager.textScale(context), resources.displayMetrics)
        requestLayout()
    }

    private var customFont = false

    fun setFont(tf: Typeface, letterSpacing: Float = 0f) {
        customFont = true
        paint.typeface = tf
        paint.letterSpacing = letterSpacing
        invalidate()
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
        private var cachedVt: Typeface? = null
        private var cachedLight: Typeface? = null
        private var cachedRegular: Typeface? = null
        private var cachedMedium: Typeface? = null
        private var cachedSemibold: Typeface? = null
        private var cachedRatioLight: Typeface? = null

        private fun assetFont(context: Context, path: String): Typeface =
            runCatching { Typeface.createFromAsset(context.assets, path) }.getOrDefault(Typeface.SANS_SERIF)

        private fun vt323(context: Context): Typeface =
            cachedVt ?: Typeface.createFromAsset(context.assets, "vt323.ttf").also { cachedVt = it }

        fun interLight(context: Context): Typeface = if (ThemeManager.retro(context)) vt323(context)
            else cachedLight ?: assetFont(context, "fonts/inter_light.ttf").also { cachedLight = it }

        fun interRegular(context: Context): Typeface = if (ThemeManager.retro(context)) vt323(context)
            else cachedRegular ?: assetFont(context, "fonts/inter_regular.ttf").also { cachedRegular = it }

        fun interMedium(context: Context): Typeface = if (ThemeManager.retro(context)) vt323(context)
            else cachedMedium ?: assetFont(context, "fonts/inter_medium.ttf").also { cachedMedium = it }

        fun interSemibold(context: Context): Typeface = if (ThemeManager.retro(context)) vt323(context)
            else cachedSemibold ?: assetFont(context, "fonts/inter_semibold.ttf").also { cachedSemibold = it }

        fun ratioLight(context: Context): Typeface = if (ThemeManager.retro(context)) vt323(context)
            else cachedRatioLight ?: assetFont(context, "fonts/ratio_light.ttf").also { cachedRatioLight = it }

        /** VT323 in Retro mode, Inter Regular otherwise. */
        fun font(context: Context): Typeface = if (ThemeManager.retro(context)) vt323(context)
            else interRegular(context)
    }
}
