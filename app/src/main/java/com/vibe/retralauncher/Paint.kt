package com.vibe.retralauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast

/** Pixel-art wallpaper studio: draw, mirror, flood-fill, or procedurally generate lock & home wallpapers. */
class PaintActivity : LcdScreen() {
    override val screenTitle = "Paint"

    private var pixels = PaintMath.blank()
    private val undoStack = ArrayDeque<IntArray>()
    private var colorIdx = 1 // 0=bg, 1=ink, 2=accent, 3=dim
    private var fillMode = false
    private var symmetry = 0 // 0=off, 1=mirror X, 2=4-way
    private var styleIdx = 0
    private var seed = 101
    private var canvasView: PaintCanvasView? = null
    private var swatchesRow: LinearLayout? = null
    private var toolsRow: View? = null

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        pixels = if (Wallpapers.hasCustom(this)) {
            Wallpapers.loadCustom(this)
        } else {
            PaintMath.generate(PaintMath.generators[0], seed)
        }
        super.onCreate(savedInstanceState)
    }

    override fun build() {
        val colorLabels = listOf(t("Paper"), t("Ink"), t("Accent"), t("Dim"))
        val colorValues = listOf(p.bg, p.fg, p.accent, p.dim)

        val paletteRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Lcd.dp(this@PaintActivity, 4) }
        }
        colorLabels.forEachIndexed { idx, label ->
            val tile = Lcd.text(this, if (idx == colorIdx) "* $label" else label, 13f,
                if (idx == 0) p.fg else colorValues[idx]).apply {
                centered = true
                val bg = GradientDrawable().apply {
                    cornerRadius = Lcd.dpF(this@PaintActivity, 8f)
                    setColor(if (idx == colorIdx) p.tileFill else p.card)
                    setStroke(Lcd.dp(this@PaintActivity, if (idx == colorIdx) 2 else 1),
                        if (idx == colorIdx) p.accent else p.divider)
                }
                background = bg
                val pad = Lcd.dp(this@PaintActivity, 8)
                setPadding(pad, pad, pad, pad)
                isClickable = true
                setOnClickListener {
                    Sounds.key(this@PaintActivity)
                    colorIdx = idx
                    render()
                }
            }
            paletteRow.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = Lcd.dp(this@PaintActivity, 6)
            })
        }
        swatchesRow = paletteRow
        add(paletteRow)

        val symLabel = when (symmetry) {
            1 -> t("Sym: X")
            2 -> t("Sym: 4")
            else -> t("Sym: Off")
        }
        val toolLabel = if (fillMode) t("Fill") else t("Brush")
        toolsRow = Lcd.keyRow(this, p, listOf(toolLabel, symLabel, t("Undo"), t("Clear")), 14f) { k ->
            when (k) {
                toolLabel -> { fillMode = !fillMode; render() }
                symLabel -> { symmetry = (symmetry + 1) % 3; render() }
                t("Undo") -> undo()
                t("Clear") -> clearCanvas()
            }
        }
        add(toolsRow!!)

        val styleName = PaintMath.generators[styleIdx]
        val styleBtn = t("Style: {0}", t(styleName))
        add(Lcd.keyRow(this, p, listOf(styleBtn, t("Generate")), 14f) { k ->
            if (k == styleBtn) {
                styleIdx = (styleIdx + 1) % PaintMath.generators.size
                generateWithCurrentStyle()
            } else {
                generateWithCurrentStyle()
            }
        })

        val dm = resources.displayMetrics
        val maxW = (dm.widthPixels - Lcd.dp(this, 64)).coerceAtLeast(Lcd.dp(this, 180))
        val targetH = minOf((dm.heightPixels * 0.44f).toInt(), (maxW * PaintMath.H / PaintMath.W))
        val targetW = (targetH * PaintMath.W / PaintMath.H).coerceAtMost(maxW)

        val view = PaintCanvasView(
            this,
            p,
            pixels,
            onTapCell = { x, y, strokeStart -> handleDraw(x, y, strokeStart) },
            onStrokeEnd = { Wallpapers.saveCustom(this, pixels) }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(targetW, targetH).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = Lcd.dp(this@PaintActivity, 10)
                bottomMargin = Lcd.dp(this@PaintActivity, 6)
            }
        }
        canvasView = view
        add(view)

        add(Lcd.keyRow(this, p, listOf(t("Set lock screen"), t("Lock + home")), 15f) { k ->
            applyWallpaper(alsoHome = (k == t("Lock + home")))
        })
    }

    private fun pushUndo() {
        undoStack.addLast(pixels.copyOf())
        if (undoStack.size > 25) undoStack.removeFirst()
    }

    private fun handleDraw(x: Int, y: Int, strokeStart: Boolean) {
        if (fillMode) {
            if (!strokeStart) return
            pushUndo()
            pixels = PaintMath.floodFill(pixels, x, y, colorIdx)
            canvasView?.setPixels(pixels)
            Wallpapers.saveCustom(this, pixels)
            return
        }
        if (strokeStart) pushUndo()
        PaintMath.set(pixels, x, y, colorIdx, mirrorX = symmetry >= 1, mirrorY = symmetry == 2)
        canvasView?.invalidate()
    }

    private fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        pixels = prev
        canvasView?.setPixels(pixels)
        Wallpapers.saveCustom(this, pixels)
    }

    private fun clearCanvas() {
        pushUndo()
        pixels = PaintMath.blank()
        canvasView?.setPixels(pixels)
        Wallpapers.saveCustom(this, pixels)
    }

    private fun generateWithCurrentStyle() {
        pushUndo()
        seed = seed * 1103515245 + 12345
        pixels = PaintMath.generate(PaintMath.generators[styleIdx], seed)
        Wallpapers.saveCustom(this, pixels)
        render()
    }

    private fun applyWallpaper(alsoHome: Boolean) {
        Wallpapers.saveCustom(this, pixels)
        Wallpapers.apply(this, "Custom", p, alsoHome) { res ->
            val msg = if (res.isSuccess) t("Wallpaper set") else t("Could not set wallpaper")
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }
}

private class PaintCanvasView(
    context: Context,
    private val p: ThemeManager.Palette,
    private var pixels: IntArray,
    private val onTapCell: (x: Int, y: Int, strokeStart: Boolean) -> Unit,
    private val onStrokeEnd: () -> Unit
) : View(context) {
    private val cellPaint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = false }
    private val gridPaint = Paint().apply {
        color = p.divider
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }
    private val borderPaint = Paint().apply {
        color = p.fg
        strokeWidth = Lcd.dpF(context, 1.5f)
        style = Paint.Style.STROKE
    }
    private val paletteColors = intArrayOf(p.bg, p.fg, p.accent, p.dim)
    private var lastX = -1
    private var lastY = -1

    fun setPixels(next: IntArray) {
        pixels = next
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cw = w / PaintMath.W
        val ch = h / PaintMath.H

        for (y in 0 until PaintMath.H) {
            val top = y * ch
            val bottom = (y + 1) * ch
            for (x in 0 until PaintMath.W) {
                cellPaint.color = paletteColors[PaintMath.get(pixels, x, y)]
                canvas.drawRect(x * cw, top, (x + 1) * cw, bottom, cellPaint)
            }
        }
        if (cw >= 5f) {
            for (x in 1 until PaintMath.W) {
                val px = x * cw
                canvas.drawLine(px, 0f, px, h, gridPaint)
            }
            for (y in 1 until PaintMath.H) {
                val py = y * ch
                canvas.drawLine(0f, py, w, py, gridPaint)
            }
        }
        canvas.drawRect(1f, 1f, w - 1f, h - 1f, borderPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cw = (width.toFloat() / PaintMath.W).coerceAtLeast(1f)
        val ch = (height.toFloat() / PaintMath.H).coerceAtLeast(1f)
        val gx = (event.x / cw).toInt().coerceIn(0, PaintMath.W - 1)
        val gy = (event.y / ch).toInt().coerceIn(0, PaintMath.H - 1)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = gx
                lastY = gy
                onTapCell(gx, gy, true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (gx != lastX || gy != lastY) {
                    lastX = gx
                    lastY = gy
                    onTapCell(gx, gy, false)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lastX = -1
                lastY = -1
                onStrokeEnd()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
