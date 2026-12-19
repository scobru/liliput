package com.vibe.retralauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.PorterDuff
import android.text.InputType
import android.util.TypedValue
import android.widget.EditText
import android.widget.ImageView
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/** Small builders shared by the LCD screens. */
object Lcd {
    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    fun dpF(context: Context, value: Float): Float = value * context.resources.displayMetrics.density

    fun text(context: Context, value: String, sp: Float, color: Int) = LcdTextView(context).apply {
        setText(value)
        setSizeSp(sp)
        setColor(color)
    }

    /** Retro: 1px frame in the text color. Modern: Ratio-style 10dp surface with 0.5dp hairline stroke. */
    fun border(context: Context, p: ThemeManager.Palette) = GradientDrawable().apply {
        if (ThemeManager.modern(context)) {
            cornerRadius = dpF(context, 10f)
            setColor(p.card)
            setStroke(maxOf(1, dpF(context, 0.75f).toInt()), p.divider)
        } else {
            setStroke(dp(context, 1), p.fg)
        }
    }

    /** Ratio-style tile background (10dp corners, subtle fill + thin border). */
    fun tileBg(context: Context, p: ThemeManager.Palette, radiusDp: Float = 10f, filled: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dpF(context, radiusDp)
        setColor(if (filled) p.accent else p.tileFill)
        if (!filled) setStroke(maxOf(1, dpF(context, 0.75f).toInt()), p.tileStroke)
    }

    /** Ratio-style floating pill background. */
    fun pillBg(context: Context, p: ThemeManager.Palette) = GradientDrawable().apply {
        cornerRadius = dpF(context, 24f)
        setColor(p.dockBg)
        setStroke(maxOf(1, dpF(context, 0.75f).toInt()), p.tileStroke)
    }

    /** Thin horizontal hairline divider matching Ratio's 0.5dp dividers. */
    fun hairline(context: Context, p: ThemeManager.Palette, horizontalMarginDp: Int = 24) = View(context).apply {
        setBackgroundColor(p.divider)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            maxOf(1, dpF(context, 0.75f).toInt())
        ).apply {
            val m = dp(context, horizontalMarginDp)
            marginStart = m
            marginEnd = m
        }
    }

    /** Uppercase tracked section header (10sp Inter Medium, letterSpacing 0.2) used in Ratio Root. */
    fun sectionLabel(context: Context, p: ThemeManager.Palette, title: String) = text(context, title.uppercase(), 12f, p.tertiary).apply {
        setFont(LcdTextView.interMedium(context), 0.2f)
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
                .apply { topMargin = dp(context, if (modern) 12 else 10) }
            if (caption != null) {
                addView(
                    if (modern) sectionLabel(context, p, caption).apply { setPadding(0, 0, 0, dp(context, 6)) }
                    else text(context, caption.uppercase(), 11f, p.dim)
                )
            }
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
        row(activity, p, "< $title", right, onClick = null).apply {
            val padV = dp(activity, 10)
            setPadding(0, padV, 0, padV)
            (getChildAt(0) as LcdTextView).setSizeSp(22f)
            setOnClickListener { Sounds.back(activity); activity.finish() }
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

    /** Compact Liliput pixel-person logo row for Welcome and About. */
    fun brandBadge(context: Context, p: ThemeManager.Palette, subtitle: String? = null): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 4), 0, dp(context, 6))
            val iconSize = dp(context, 40)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_launcher_fg)
                setColorFilter(p.fg, PorterDuff.Mode.SRC_IN)
                background = border(context, p)
                contentDescription = "Liliput logo"
            }, LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = dp(context, 12) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(context, "Liliput", 20f, p.fg))
                if (!subtitle.isNullOrBlank()) addView(text(context, subtitle, 13f, p.dim))
            })
        }
}
