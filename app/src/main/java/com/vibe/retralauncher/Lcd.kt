package com.vibe.retralauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.widget.EditText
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

    /** Retro: 1px frame in the text color. Modern: rounded filled card. */
    fun border(context: Context, p: ThemeManager.Palette) = GradientDrawable().apply {
        if (ThemeManager.modern(context)) { cornerRadius = dp(context, 22).toFloat(); setColor(p.card) }
        else setStroke(dp(context, 1), p.fg)
    }

    /** Bordered vertical section with an optional small caption. */
    fun box(context: Context, p: ThemeManager.Palette, caption: String?): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = border(context, p)
            val modern = ThemeManager.modern(context)
            val pad = dp(context, if (modern) 16 else 8)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(context, if (modern) 14 else 10) }
            if (caption != null) addView(if (modern) text(context, caption, 15f, p.dim) else text(context, caption.uppercase(), 11f, p.dim))
        }

    /** Label on the left, value on the right, whole row tappable when [onClick] is set. */
    fun row(context: Context, p: ThemeManager.Palette, left: String, right: String, onClick: (() -> Unit)? = null) =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 6), 0, dp(context, 6))
            addView(text(context, left, 17f, p.fg), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(text(context, right, 15f, p.dim))
            onClick?.let { action -> setOnClickListener { Sounds.key(context); action() } }
        }

    /** "< Title" bar that closes the activity, with an optional value on the right. */
    fun header(activity: Activity, p: ThemeManager.Palette, title: String, right: String = ""): View =
        row(activity, p, "< $title", right) { activity.finish() }.apply {
            (getChildAt(0) as LcdTextView).setSizeSp(22f)
        }

    /** Text field in the LCD font with a border. */
    fun input(context: Context, p: ThemeManager.Palette, hint: String, multiline: Boolean = false) =
        EditText(context).apply {
            typeface = LcdTextView.font(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * ThemeManager.textScale(context))
            setTextColor(p.fg)
            setHintTextColor(p.dim)
            this.hint = hint
            background = border(context, p)
            val pad = dp(context, if (ThemeManager.modern(context)) 14 else 8)
            setPadding(pad, pad, pad, pad)
            if (multiline) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                gravity = Gravity.TOP or Gravity.START
                minLines = 12
            } else {
                setSingleLine()
            }
        }

    /** Multi-line text in the LCD font (LcdTextView draws one line only). */
    fun wrapped(context: Context, value: String, color: Int, sp: Float = 17f) = android.widget.TextView(context).apply {
        text = value
        typeface = LcdTextView.font(context)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * ThemeManager.textScale(context))
        setTextColor(color)
        setTextIsSelectable(true)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** Bordered key, as on a keypad. */
    fun key(context: Context, p: ThemeManager.Palette, label: String, sp: Float = 20f, onClick: () -> Unit) =
        text(context, label, sp, p.fg).apply {
            centered = true
            background = border(context, p)
            val pad = dp(context, 10)
            setPadding(pad, pad, pad, pad)
            isClickable = true
            setOnClickListener { Sounds.key(context); onClick() }
        }

    /** Equal-width keys side by side. */
    fun keyRow(context: Context, p: ThemeManager.Palette, labels: List<String>, sp: Float = 20f, onClick: (String) -> Unit) =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(context, 6) }
            labels.forEachIndexed { i, label ->
                addView(key(context, p, label, sp) { onClick(label) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (i > 0) marginStart = dp(context, 6)
                    })
            }
        }

    fun confirm(activity: Activity, message: String, action: () -> Unit) {
        AlertDialog.Builder(activity)
            .setMessage(message)
            .setPositiveButton("Delete") { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
