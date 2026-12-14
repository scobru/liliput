package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/** Small builders shared by the LCD screens. */
object Lcd {
    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun text(context: Context, value: String, sp: Float, color: Int) = LcdTextView(context).apply {
        setText(value)
        setSizeSp(sp)
        setColor(color)
    }

    fun border(context: Context, color: Int) = GradientDrawable().apply { setStroke(dp(context, 1), color) }

    /** Bordered vertical section with an optional small caption. */
    fun box(context: Context, p: ThemeManager.Palette, caption: String?): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = border(context, p.fg)
            val pad = dp(context, 8)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(context, 10) }
            if (caption != null) addView(text(context, caption.uppercase(), 11f, p.dim))
        }

    /** Label on the left, value on the right, whole row tappable when [onClick] is set. */
    fun row(context: Context, p: ThemeManager.Palette, left: String, right: String, onClick: (() -> Unit)? = null) =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 6), 0, dp(context, 6))
            addView(text(context, left, 17f, p.fg), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(text(context, right, 15f, p.dim))
            onClick?.let { action -> setOnClickListener { action() } }
        }

    /** "< Title" bar that closes the activity, with an optional value on the right. */
    fun header(activity: Activity, p: ThemeManager.Palette, title: String, right: String = ""): View =
        row(activity, p, "< $title", right) { activity.finish() }.apply {
            (getChildAt(0) as LcdTextView).setSizeSp(22f)
        }
}
