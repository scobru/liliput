package com.vibe.retralauncher

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import kotlin.math.abs

/** Turns any app icon into a 1-bit pixel-art glyph in a single ink color. */
object PixelIcon {
    private const val N = 24

    fun make(src: Drawable, ink: Int, res: Resources): BitmapDrawable {
        val bmp = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888)
        src.setBounds(0, 0, N, N)
        src.draw(Canvas(bmp))
        val px = IntArray(N * N)
        bmp.getPixels(px, 0, N, 0, 0, N, N)
        val out = toInk(px, N, ink)
        bmp.setPixels(out, 0, N, 0, 0, N, N)
        return BitmapDrawable(res, bmp).apply {
            setFilterBitmap(false)
            setAntiAlias(false)
        }
    }

    /**
     * Icons usually are a glyph on a solid plate: estimate the plate luminance from a ring
     * just inside the edge and ink every pixel that differs from it. Falls back to the
     * plain silhouette when that leaves almost nothing.
     */
    fun toInk(px: IntArray, n: Int, ink: Int): IntArray {
        val lum = FloatArray(px.size) { luminance(px[it]) }
        val opaque = BooleanArray(px.size) { Color.alpha(px[it]) > 128 }
        val lo = n / 8
        val hi = n - 1 - lo
        val ring = px.indices.filter { i ->
            val x = i % n; val y = i / n
            opaque[i] && x in lo..hi && y in lo..hi && (x == lo || y == lo || x == hi || y == hi)
        }.map { lum[it] }.sorted()
        if (ring.size >= n) {
            val plate = ring[ring.size / 2]
            val out = IntArray(px.size) { if (opaque[it] && abs(lum[it] - plate) > 0.18f) ink else 0 }
            if (out.count { it != 0 } >= px.size / 25) return out
        }
        return IntArray(px.size) { if (opaque[it]) ink else 0 }
    }

    private fun luminance(c: Int): Float =
        (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
}
