package com.vibe.retralauncher

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import kotlin.math.hypot
import kotlin.random.Random

/** Pixel-art lock screen wallpapers drawn at low resolution in the theme colors, then scaled up crisp. */
object Wallpapers {
    val names = listOf("Plain", "Grid", "Skyline", "Moon", "Globe", "Custom")
    private const val PIXEL = 12 // screen pixels per art pixel

    fun hasCustom(context: Context): Boolean =
        !context.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString("paint_pixels", null).isNullOrEmpty()

    fun saveCustom(context: Context, pixels: IntArray) {
        context.getSharedPreferences("mini_apps", Context.MODE_PRIVATE)
            .edit().putString("paint_pixels", PaintMath.encode(pixels)).apply()
    }

    fun loadCustom(context: Context): IntArray =
        PaintMath.decode(context.getSharedPreferences("mini_apps", Context.MODE_PRIVATE).getString("paint_pixels", null))

    /** Art-resolution bitmap (about screen / 12). */
    fun art(context: Context, name: String, p: ThemeManager.Palette): Bitmap {
        if (name == "Custom" && hasCustom(context)) return customArt(context, p)
        val dm = context.resources.displayMetrics
        val w = maxOf(60, minOf(dm.widthPixels, dm.heightPixels) / PIXEL)
        val h = maxOf(120, maxOf(dm.widthPixels, dm.heightPixels) / PIXEL)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(p.bg)
        val ink = Paint().apply { color = p.fg; isAntiAlias = false }
        val paper = Paint().apply { color = p.bg; isAntiAlias = false }
        when (name) {
            "Grid" -> grid(c, w, h, ink, paper)
            "Skyline" -> skyline(c, w, h, ink, paper)
            "Moon" -> moon(bmp, w, h, p.fg)
            "Globe" -> globe(c, w, h, ink)
        }
        return bmp
    }

    fun customArt(context: Context, p: ThemeManager.Palette, pixels: IntArray = loadCustom(context)): Bitmap {
        val bmp = Bitmap.createBitmap(PaintMath.W, PaintMath.H, Bitmap.Config.ARGB_8888)
        val colors = intArrayOf(p.bg, p.fg, p.accent, p.dim)
        val row = IntArray(PaintMath.W)
        for (y in 0 until PaintMath.H) {
            for (x in 0 until PaintMath.W) row[x] = colors[PaintMath.get(pixels, x, y)]
            bmp.setPixels(row, 0, PaintMath.W, 0, y, PaintMath.W, 1)
        }
        return bmp
    }

    /** The wallpaper last set with "Lock + home"; Liliput draws it under its own Home screen. */
    private fun homeName(context: Context): String =
        context.getSharedPreferences("wallpaper", Context.MODE_PRIVATE).getString("home", "Plain")!!

    /** Home background: the home wallpaper with faint ink, so the text drawn over it stays readable. */
    fun homeBackground(context: Context, p: ThemeManager.Palette): Drawable {
        val faint = p.copy(
            fg = ThemeManager.blend(p.fg, p.bg, 0.8f),
            accent = ThemeManager.blend(p.accent, p.bg, 0.8f),
            dim = ThemeManager.blend(p.dim, p.bg, 0.8f)
        )
        return BitmapDrawable(context.resources, art(context, homeName(context), faint))
            .apply { paint.isFilterBitmap = false }
    }

    /** Sets the wallpaper (lock screen, optionally home too) off the main thread. */
    fun apply(context: Context, name: String, p: ThemeManager.Palette, alsoHome: Boolean, done: (Result<Unit>) -> Unit) {
        val app = context.applicationContext
        Net.async({
            val small = art(app, name, p)
            val dm = app.resources.displayMetrics
            val targetW = if (name == "Custom") maxOf(small.width * PIXEL, dm.widthPixels) else small.width * PIXEL
            val targetH = if (name == "Custom") maxOf(small.height * PIXEL, dm.heightPixels) else small.height * PIXEL
            val big = Bitmap.createScaledBitmap(small, targetW, targetH, false)
            val flags = WallpaperManager.FLAG_LOCK or if (alsoHome) WallpaperManager.FLAG_SYSTEM else 0
            WallpaperManager.getInstance(app).setBitmap(big, null, true, flags)
            if (alsoHome) app.getSharedPreferences("wallpaper", Context.MODE_PRIVATE).edit().putString("home", name).apply()
            Unit
        }, done)
    }

    private fun grid(c: Canvas, w: Int, h: Int, ink: Paint, paper: Paint) {
        val horizon = h * 0.68f
        val cx = w / 2f
        val r = w * 0.24f
        c.drawCircle(cx, horizon - r * 0.35f, r, ink)
        var y = horizon - r * 0.55f
        var gap = 1f
        while (y < horizon) { c.drawRect(0f, y, w.toFloat(), y + gap, paper); y += gap + 3; gap += 0.6f }
        c.drawRect(0f, horizon, w.toFloat(), h.toFloat(), paper)
        c.drawRect(0f, horizon, w.toFloat(), horizon + 1, ink)
        var step = 2f
        y = horizon + step
        while (y < h) { c.drawRect(0f, y, w.toFloat(), y + 1, ink); step *= 1.35f; y += step }
        for (i in -8..8) {
            val bottomX = cx + i * w / 6f
            c.drawLine(cx + i * 2f, horizon, bottomX, h.toFloat(), ink)
        }
    }

    private fun skyline(c: Canvas, w: Int, h: Int, ink: Paint, paper: Paint) {
        val rnd = Random(7)
        c.drawCircle(w * 0.78f, h * 0.5f, w * 0.06f, ink)
        c.drawCircle(w * 0.81f, h * 0.49f, w * 0.06f, paper)
        var x = 0
        while (x < w) {
            val bw = 5 + rnd.nextInt(6)
            val top = (h * (0.62f + rnd.nextFloat() * 0.2f)).toInt()
            c.drawRect(x.toFloat(), top.toFloat(), (x + bw - 1).toFloat(), h.toFloat(), ink)
            if (rnd.nextInt(3) == 0) c.drawRect(x + bw / 2f, top - 5f, x + bw / 2f + 1, top.toFloat(), ink)
            var wy = top + 2
            while (wy < h - 1) {
                var wx = x + 1
                while (wx < x + bw - 2) {
                    if (rnd.nextInt(3) == 0) c.drawPoint(wx.toFloat(), wy.toFloat(), paper)
                    wx += 2
                }
                wy += 3
            }
            x += bw
        }
    }

    private fun moon(bmp: Bitmap, w: Int, h: Int, ink: Int) {
        val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
        val cx = w / 2f
        val cy = h * 0.66f
        val r = w * 0.3f
        for (y in 0 until h) for (x in 0 until w) {
            val d = hypot(x - cx, y - cy)
            if (d > r) continue
            // Lit from the upper left; brightness 0..1 dithered against a 4x4 Bayer matrix.
            val light = 1f - hypot(x - (cx - r * 0.4f), y - (cy - r * 0.4f)) / (r * 1.8f)
            if (light * 16 > bayer[(y % 4) * 4 + (x % 4)]) bmp.setPixel(x, y, ink)
        }
        var y = (cy + r + 4).toInt()
        while (y < h) { for (x in 0 until w) bmp.setPixel(x, y, ink); y += 4 }
    }

    private fun globe(c: Canvas, w: Int, h: Int, ink: Paint) {
        val line = Paint(ink).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
        val cx = w / 2f
        val cy = h * 0.68f
        val r = w * 0.32f
        c.drawCircle(cx, cy, r, line)
        for (k in 1..3) {
            val rx = r * k / 4f
            c.drawOval(RectF(cx - rx, cy - r, cx + rx, cy + r), line)
        }
        for (k in -3..3) {
            val y = cy + r * k / 4f
            val half = kotlin.math.sqrt((r * r - (y - cy) * (y - cy)).coerceAtLeast(0f))
            c.drawLine(cx - half, y, cx + half, y, line)
        }
    }
}
