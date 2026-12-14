package com.vibe.retralauncher

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.concurrent.Executors

/** Photos on the phone, shown as two-tone dithered pixel art in the theme colors. */
class GalleryActivity : LcdScreen() {
    override val screenTitle = "Gallery"
    override val scrolls = false

    private class Photo(val id: Long, val orientation: Int) {
        val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
    }

    private var photos: List<Photo> = emptyList()
    private var viewing: Int? = null
    private var colors = false
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<Long, Bitmap>(400) // 48x48 tiles, about 9 KB each

    private val permission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    override fun headerRight() = if (photos.isEmpty()) "" else "${photos.size}"

    override fun onResume() {
        if (allowed()) photos = query()
        super.onResume()
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    override fun build() {
        if (!allowed()) {
            add(Lcd.text(this, "Gallery needs access to your photos. Nothing leaves the phone.", 15f, p.dim))
            add(Lcd.keyRow(this, p, listOf("Allow photos")) { requestPermissions(arrayOf(permission), 1) })
            return
        }
        if (photos.isEmpty()) { add(Lcd.text(this, "No photos yet", 16f, p.dim)); return }
        viewing?.let { viewer(it); return }
        root.addView(GridView(this).apply {
            numColumns = 3
            val gap = Lcd.dp(this@GalleryActivity, 4)
            horizontalSpacing = gap; verticalSpacing = gap
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            adapter = Tiles()
            setOnItemClickListener { _, _, pos, _ -> viewing = pos; render() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Lcd.dp(this@GalleryActivity, 8) })
    }

    private fun viewer(i: Int) {
        val photo = photos[i]
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Photo ${i + 1} of ${photos.size}"
        }
        root.addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Lcd.dp(this@GalleryActivity, 8) })
        add(Lcd.text(this, "${i + 1} / ${photos.size}", 14f, p.dim).apply { centered = true })
        add(Lcd.keyRow(this, p, listOf("<", if (colors) "LCD" else "Colors", ">")) { key ->
            when (key) {
                "<" -> viewing = (i - 1 + photos.size) % photos.size
                ">" -> viewing = (i + 1) % photos.size
                else -> colors = !colors
            }
            render()
        })
        add(Lcd.keyRow(this, p, listOf("Share", "Open", "Grid"), 16f) { key ->
            when (key) {
                "Share" -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*")
                    .putExtra(Intent.EXTRA_STREAM, photo.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
                "Open" -> runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(photo.uri, "image/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
                else -> { viewing = null; render() }
            }
        })
        val pal = p
        val wantColors = colors
        pool.execute {
            val big = runCatching { load(photo, 1024) }.getOrNull() ?: return@execute
            val shown = if (wantColors) BitmapDrawable(resources, big) else crisp(pixelate(big, 120, null, pal))
            main.post { if (viewing == i) image.setImageDrawable(shown) }
        }
    }

    override fun onBackPressed() {
        if (viewing != null) { viewing = null; render() } else super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (allowed()) photos = query()
        render()
    }

    private inner class Tiles : BaseAdapter() {
        override fun getCount() = photos.size
        override fun getItem(position: Int) = photos[position]
        override fun getItemId(position: Int) = photos[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val photo = photos[position]
            val v = (convertView as? ImageView) ?: ImageView(this@GalleryActivity).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                val side = (parent as GridView).columnWidth.takeIf { it > 0 } ?: Lcd.dp(context, 100)
                layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side)
            }
            v.tag = photo.id
            v.contentDescription = "Photo ${position + 1}"
            val hit = cache.get(photo.id)
            if (hit != null) { v.background = null; v.setImageDrawable(crisp(hit)); return v }
            v.setImageDrawable(null)
            v.setBackgroundColor(p.dim)
            val pal = p
            // shortcut: tiles scrolled past still decode; fine for a few thousand photos, add cancellation if it lags.
            pool.execute {
                val tile = runCatching { pixelate(load(photo, 256), 48, 48, pal) }.getOrNull() ?: return@execute
                cache.put(photo.id, tile)
                main.post { if (v.tag == photo.id) { v.background = null; v.setImageDrawable(crisp(tile)) } }
            }
            return v
        }
    }

    private fun allowed() = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun query(): List<Photo> {
        val out = ArrayList<Photo>()
        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.ORIENTATION),
            null, null, MediaStore.Images.Media.DATE_ADDED + " DESC"
        )?.use { c -> while (c.moveToNext()) out.add(Photo(c.getLong(0), c.getInt(1))) }
        return out
    }

    /** Thumbnail-sized bitmap, upright, about [size] pixels on its long side. */
    private fun load(photo: Photo, size: Int): Bitmap {
        if (Build.VERSION.SDK_INT >= 29) return contentResolver.loadThumbnail(photo.uri, Size(size, size), null)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(photo.uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        val bmp = contentResolver.openInputStream(photo.uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }!!
        if (photo.orientation == 0) return bmp
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(photo.orientation.toFloat()) }, true)
    }

    /** Scales [src] to [w] pixels wide (cropped square when [h] is given) and dithers it to the palette's two colors. */
    private fun pixelate(src: Bitmap, w: Int, h: Int?, pal: ThemeManager.Palette): Bitmap {
        val cropped = if (h == null) src else {
            val side = minOf(src.width, src.height)
            Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        }
        val height = h ?: maxOf(1, w * cropped.height / cropped.width)
        val small = Bitmap.createScaledBitmap(cropped, w, height, true)
        val px = IntArray(w * height)
        small.getPixels(px, 0, w, 0, 0, w, height)
        val lum = IntArray(px.size) { (Color.red(px[it]) * 299 + Color.green(px[it]) * 587 + Color.blue(px[it]) * 114) / 1000 }
        val ink = Dither.ink(lum, w, height)
        val darkIsFg = luma(pal.fg) < luma(pal.bg)
        val dark = if (darkIsFg) pal.fg else pal.bg
        val light = if (darkIsFg) pal.bg else pal.fg
        val out = IntArray(px.size) { if (ink[it]) dark else light }
        return Bitmap.createBitmap(out, w, height, Bitmap.Config.ARGB_8888)
    }

    private fun luma(c: Int) = Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114

    /** Nearest-neighbour scaling, so pixel art stays sharp. */
    private fun crisp(b: Bitmap) = BitmapDrawable(resources, b).apply { paint.isFilterBitmap = false }
}
