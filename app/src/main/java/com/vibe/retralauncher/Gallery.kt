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

/** Photos and videos on the phone, shown as two-tone dithered pixel art in the theme colors; videos play here. */
class GalleryActivity : LcdScreen() {
    override val screenTitle = "Gallery"
    override val scrolls = false

    private class Photo(val id: Long, val orientation: Int, val added: Long, val video: Boolean = false, val duration: Long = 0) {
        val uri: Uri get() = ContentUris.withAppendedId(
            if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val key: Long get() = if (video) -id - 1 else id // image and video ids can collide
    }

    private var photos: List<Photo> = emptyList()
    private var viewing: Int? = null
    private var colors = false
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<Long, Bitmap>(400) // 48x48 tiles, about 9 KB each
    private var playing = false

    private val permissions =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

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
            add(Lcd.text(this, t("Gallery needs access to your photos and videos. Nothing leaves the phone."), 15f, p.dim))
            add(Lcd.keyRow(this, p, listOf(t("Allow photos"))) { requestPermissions(permissions, 1) })
            return
        }
        if (photos.isEmpty()) { add(Lcd.text(this, t("No photos or videos yet"), 16f, p.dim)); return }
        viewing?.let { viewer(it); return }
        root.addView(GridView(this).apply {
            numColumns = 3
            val gap = Lcd.dp(this@GalleryActivity, 4)
            horizontalSpacing = gap; verticalSpacing = gap
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            adapter = Tiles()
            setOnItemClickListener { _, _, pos, _ -> viewing = pos; playing = false; render() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Lcd.dp(this@GalleryActivity, 8) })
    }

    private fun viewer(i: Int) {
        val photo = photos[i]
        val mime = if (photo.video) "video/*" else "image/*"
        val area = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Lcd.dp(this@GalleryActivity, 8) }
        if (photo.video && playing) {
            // in colour: dithering every frame is more than a phone wants to do
            root.addView(android.widget.VideoView(this).apply {
                setVideoURI(photo.uri)
                setOnPreparedListener { start() }
                setOnCompletionListener { playing = false; render() }
                setOnClickListener { if (isPlaying) pause() else start() }
                contentDescription = t("Video {0} of {1}, tap to pause", i + 1, photos.size)
            }, area)
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = if (photo.video) t("Video {0} of {1}", i + 1, photos.size) else t("Photo {0} of {1}", i + 1, photos.size)
        }
        if (!(photo.video && playing)) root.addView(image, area)
        val length = if (photo.video) t(" · video {0}:{1}", photo.duration / 60000, "%02d".format(photo.duration / 1000 % 60)) else ""
        add(Lcd.text(this, "${i + 1} / ${photos.size}$length", 14f, p.dim).apply { centered = true })
        add(Lcd.keyRow(this, p, listOf("<", if (photo.video) (if (playing) t("Stop") else t("Play")) else if (colors) "LCD" else t("Colors"), ">")) { key ->
            when (key) {
                "<" -> { viewing = (i - 1 + photos.size) % photos.size; playing = false }
                ">" -> { viewing = (i + 1) % photos.size; playing = false }
                t("Play"), t("Stop") -> playing = !playing
                else -> colors = !colors
            }
            render()
        })
        add(Lcd.keyRow(this, p, listOf(t("Share"), t("Open"), t("Grid")), 16f) { key ->
            when (key) {
                t("Share") -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime)
                    .putExtra(Intent.EXTRA_STREAM, photo.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), t("Share")))
                t("Open") -> runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(photo.uri, mime)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
                else -> { viewing = null; playing = false; render() }
            }
        })
        if (photo.video && playing) return
        val pal = p
        val wantColors = colors
        pool.execute {
            val big = runCatching { load(photo, 1024) }.getOrNull() ?: return@execute
            val shown = if (wantColors && !photo.video) BitmapDrawable(resources, big) else crisp(pixelate(big, 120, null, pal, photo.video))
            main.post { if (viewing == i) image.setImageDrawable(shown) }
        }
    }

    override fun onBackPressed() {
        if (viewing != null) { viewing = null; playing = false; render() } else super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (allowed()) photos = query()
        render()
    }

    private inner class Tiles : BaseAdapter() {
        override fun getCount() = photos.size
        override fun getItem(position: Int) = photos[position]
        override fun getItemId(position: Int) = photos[position].key

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val photo = photos[position]
            val v = (convertView as? ImageView) ?: ImageView(this@GalleryActivity).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                val side = (parent as GridView).columnWidth.takeIf { it > 0 } ?: Lcd.dp(context, 100)
                layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side)
            }
            v.tag = photo.key
            v.contentDescription = if (photo.video) t("Video {0}", position + 1) else t("Photo {0}", position + 1)
            val hit = cache.get(photo.key)
            if (hit != null) { v.background = null; v.setImageDrawable(crisp(hit)); return v }
            v.setImageDrawable(null)
            v.setBackgroundColor(p.dim)
            val pal = p
            // shortcut: tiles scrolled past still decode; fine for a few thousand photos, add cancellation if it lags.
            pool.execute {
                val tile = runCatching { pixelate(load(photo, 256), 48, 48, pal, photo.video) }.getOrNull() ?: return@execute
                cache.put(photo.key, tile)
                main.post { if (v.tag == photo.key) { v.background = null; v.setImageDrawable(crisp(tile)) } }
            }
            return v
        }
    }

    /** Photos alone are enough: a phone can grant images and not videos (Android 13+). */
    private fun allowed() = checkSelfPermission(permissions[0]) == PackageManager.PERMISSION_GRANTED

    private fun query(): List<Photo> {
        val out = ArrayList<Photo>()
        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.ORIENTATION, MediaStore.Images.Media.DATE_ADDED),
            null, null, null
        )?.use { c -> while (c.moveToNext()) out.add(Photo(c.getLong(0), c.getInt(1), c.getLong(2))) }
        runCatching {
            contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DURATION),
                null, null, null
            )?.use { c -> while (c.moveToNext()) out.add(Photo(c.getLong(0), 0, c.getLong(1), video = true, duration = c.getLong(2))) }
        }
        return out.sortedByDescending { it.added }
    }

    /** Thumbnail-sized bitmap, upright, about [size] pixels on its long side. */
    @Suppress("DEPRECATION") // Video.Thumbnails: the only way before Android 10
    private fun load(photo: Photo, size: Int): Bitmap {
        if (Build.VERSION.SDK_INT >= 29) return contentResolver.loadThumbnail(photo.uri, Size(size, size), null)
        if (photo.video) return MediaStore.Video.Thumbnails.getThumbnail(contentResolver, photo.id, MediaStore.Video.Thumbnails.MINI_KIND, null)!!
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

    /**
     * Scales [src] to [w] pixels wide (cropped square when [h] is given) and dithers it to the palette's two colors;
     * a [video] gets a play mark in the middle.
     */
    private fun pixelate(src: Bitmap, w: Int, h: Int?, pal: ThemeManager.Palette, video: Boolean = false): Bitmap {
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
        if (video) {
            // a solid play triangle with a light outline, so it reads on any picture
            val s = maxOf(6, minOf(w, height) / 4); val cx = w / 2 - s / 3; val cy = height / 2
            for (dx in -1..s + 1) for (dy in -s / 2 - 1..s / 2 + 1) {
                val x = cx + dx; val y = cy + dy
                if (x !in 0 until w || y !in 0 until height) continue
                val inside = dx in 0..s && kotlin.math.abs(dy) * 2 <= s - dx
                val edge = dx in -1..s + 1 && kotlin.math.abs(dy) * 2 <= s - dx + 2
                if (inside) out[y * w + x] = dark else if (edge) out[y * w + x] = light
            }
        }
        return Bitmap.createBitmap(out, w, height, Bitmap.Config.ARGB_8888)
    }

    private fun luma(c: Int) = Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114

    /** Nearest-neighbour scaling, so pixel art stays sharp. */
    private fun crisp(b: Bitmap) = BitmapDrawable(resources, b).apply { paint.isFilterBitmap = false }
}
