package com.vibe.retralauncher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

object RatioPrefs {
    private const val PREFS = "ratio_prefs"
    private const val KEY_COLUMNS = "tiles_columns"
    private const val KEY_HIDDEN = "hidden_apps"
    private const val KEY_CAT_ORDER = "category_order"
    private const val KEY_ROOT_ORDER = "root_order"
    private const val KEY_DOCK = "dock_packages"
    private const val PREFS_CATS = "ratio_app_categories"
    private const val PREFS_COLLAPSED = "ratio_collapsed_cats"

    val DEFAULT_ROOT_ORDER = listOf(
        "screen_time", "media", "weather", "today", "notes", "toggles", "suggestions", "pomodoro", "pins"
    )

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun tilesColumns(c: Context): Int = prefs(c).getInt(KEY_COLUMNS, 4).coerceIn(3, 5)
    fun setTilesColumns(c: Context, cols: Int) = prefs(c).edit().putInt(KEY_COLUMNS, cols.coerceIn(3, 5)).apply()

    fun doubleTapLock(c: Context): Boolean = prefs(c).getBoolean("double_tap_lock", false)
    fun setDoubleTapLock(c: Context, on: Boolean) = prefs(c).edit().putBoolean("double_tap_lock", on).apply()

    fun hiddenApps(c: Context): Set<String> = prefs(c).getStringSet(KEY_HIDDEN, emptySet()) ?: emptySet()
    fun hideApp(c: Context, pkg: String) {
        val s = hiddenApps(c).toMutableSet(); s.add(pkg)
        prefs(c).edit().putStringSet(KEY_HIDDEN, s).apply()
    }
    fun unhideApp(c: Context, pkg: String) {
        val s = hiddenApps(c).toMutableSet(); s.remove(pkg)
        prefs(c).edit().putStringSet(KEY_HIDDEN, s).apply()
    }

    fun customCategories(c: Context): Map<String, String> =
        c.getSharedPreferences(PREFS_CATS, Context.MODE_PRIVATE).all.mapValues { it.value.toString() }

    fun setAppCategory(c: Context, pkg: String, category: String?) {
        val e = c.getSharedPreferences(PREFS_CATS, Context.MODE_PRIVATE).edit()
        if (category.isNullOrBlank()) e.remove(pkg) else e.putString(pkg, category)
        e.apply()
    }

    fun isCategoryExpanded(c: Context, cat: String): Boolean =
        !c.getSharedPreferences(PREFS_COLLAPSED, Context.MODE_PRIVATE).getBoolean(cat, false)

    fun setCategoryExpanded(c: Context, cat: String, expanded: Boolean) {
        c.getSharedPreferences(PREFS_COLLAPSED, Context.MODE_PRIVATE).edit().putBoolean(cat, !expanded).apply()
    }

    fun setAllCategoriesExpanded(c: Context, categories: List<String>, expanded: Boolean) {
        val e = c.getSharedPreferences(PREFS_COLLAPSED, Context.MODE_PRIVATE).edit()
        categories.forEach { e.putBoolean(it, !expanded) }
        e.apply()
    }

    fun categoryOrder(c: Context): List<String> = runCatching {
        val a = JSONArray(prefs(c).getString(KEY_CAT_ORDER, "[]") ?: "[]")
        (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    fun setCategoryOrder(c: Context, order: List<String>) {
        prefs(c).edit().putString(KEY_CAT_ORDER, JSONArray(order).toString()).apply()
    }

    fun rootOrder(c: Context): List<String> {
        val saved = runCatching {
            val a = JSONArray(prefs(c).getString(KEY_ROOT_ORDER, "[]") ?: "[]")
            (0 until a.length()).map { a.getString(it) }
        }.getOrDefault(emptyList())
        return (saved + DEFAULT_ROOT_ORDER).distinct().filter { it in DEFAULT_ROOT_ORDER }
    }

    fun setRootOrder(c: Context, order: List<String>) {
        prefs(c).edit().putString(KEY_ROOT_ORDER, JSONArray(order).toString()).apply()
    }

    fun isSectionVisible(c: Context, key: String): Boolean {
        val default = when (key) {
            "pomodoro" -> false // opt-in on Home, or auto-shown when running!
            else -> true
        }
        return prefs(c).getBoolean("show_$key", default)
    }

    fun setSectionVisible(c: Context, key: String, visible: Boolean) {
        prefs(c).edit().putBoolean("show_$key", visible).apply()
    }

    fun sectionLabel(key: String): String = when (key) {
        "screen_time" -> "Screen time"
        "media" -> "Now playing"
        "weather" -> "Weather"
        "today" -> "Today"
        "notes" -> "Notes"
        "toggles" -> "Quick toggles"
        "suggestions" -> "Suggested apps"
        "pomodoro" -> "Pomodoro timer"
        "pins" -> "Pinned apps"
        else -> key
    }

    fun dockPackages(c: Context): List<String> {
        val raw = prefs(c).getString(KEY_DOCK, null) ?: return emptyList()
        return raw.split('|').filter { it.isNotEmpty() }
    }

    fun saveDockPackages(c: Context, list: List<String>) {
        prefs(c).edit().putString(KEY_DOCK, list.take(DockMath.MAX_DOCK).joinToString("|")).apply()
    }

    fun resolvedDock(c: Context, apps: List<AppInfo>): List<AppInfo> {
        val byPkg = apps.associateBy { it.pkg }
        if (prefs(c).contains(KEY_DOCK)) {
            return dockPackages(c).mapNotNull { byPkg[it] }
        }
        if (apps.isEmpty()) return emptyList()
        val defaults = listOf("liliput.chats", "liliput.messages", "liliput.notes", "liliput.calendar")
        val seeded = defaults.mapNotNull { byPkg[it] }.take(4).ifEmpty { apps.take(4) }
        saveDockPackages(c, seeded.map { it.pkg })
        return seeded
    }

    fun appCategory(c: Context, app: AppInfo, custom: Map<String, String>): String {
        custom[app.pkg]?.let { return it }
        return AppCategorizer.categorize(app.systemCategory, app.label, app.pkg)
    }
}

object RatioMedia {
    enum class Source { RADIO, SYSTEM }

    data class NowPlaying(
        val title: String,
        val artist: String,
        val isPlaying: Boolean,
        val source: Source,
        val controller: MediaController? = null
    )

    fun current(c: Context): NowPlaying? {
        RadioService.playing?.let { station ->
            val track = RadioService.track
            return NowPlaying(track ?: station, if (track != null) station else c.t("Radio"), true, Source.RADIO)
        }
        if (NotifyService.enabled(c)) {
            runCatching {
                val msm = c.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
                val controllers = msm.getActiveSessions(ComponentName(c, NotifyService::class.java))
                val active = controllers.firstOrNull {
                    val st = it.playbackState?.state
                    st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_PAUSED
                } ?: controllers.firstOrNull()
                if (active != null) {
                    val meta = active.metadata
                    val title = meta?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
                    if (!title.isNullOrBlank()) {
                        val artist = meta.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
                        val playing = active.playbackState?.state == PlaybackState.STATE_PLAYING
                        return NowPlaying(title, artist, playing, Source.SYSTEM, active)
                    }
                }
            }
        }
        return null
    }

    fun addListener(l: () -> Unit) {
        RadioService.addListener(l)
    }

    fun removeListener(l: () -> Unit) {
        RadioService.removeListener(l)
    }

    fun togglePlay(c: Context, np: NowPlaying) {
        when (np.source) {
            Source.RADIO -> c.startService(Intent(c, RadioService::class.java).setAction(RadioService.STOP))
            Source.SYSTEM -> np.controller?.transportControls?.let {
                if (np.isPlaying) it.pause() else it.play()
            }
        }
    }

    fun prev(c: Context, np: NowPlaying) {
        when (np.source) {
            Source.RADIO -> {}
            Source.SYSTEM -> np.controller?.transportControls?.skipToPrevious()
        }
    }

    fun next(c: Context, np: NowPlaying) {
        when (np.source) {
            Source.RADIO -> {}
            Source.SYSTEM -> np.controller?.transportControls?.skipToNext()
        }
    }
}

object RatioToggles {
    @Volatile
    var flashOn: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun isWifiOn(c: Context): Boolean = runCatching {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wm.isWifiEnabled
    }.getOrDefault(false)

    fun toggleWifi(c: Context) {
        val intent = if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_WIFI)
        else Intent(Settings.ACTION_WIFI_SETTINGS)
        runCatching { c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    @SuppressLint("MissingPermission")
    fun isBluetoothOn(c: Context): Boolean = runCatching {
        val bm = c.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bm.adapter?.isEnabled == true
    }.getOrDefault(false)

    fun toggleBluetooth(c: Context) {
        runCatching { c.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun toggleFlash(c: Context, done: () -> Unit) {
        runCatching {
            val cm = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            flashOn = !flashOn
            cm.setTorchMode(id, flashOn)
            done()
        }
    }

    fun isDndOn(c: Context): Boolean =
        if (NotifyService.connected()) NotifyService.dndOn() else false

    fun toggleDnd(c: Context, done: () -> Unit) {
        if (NotifyService.connected()) {
            NotifyService.setDnd(!NotifyService.dndOn())
            Handler(Looper.getMainLooper()).postDelayed(done, 200)
        } else {
            val intent = if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_VOLUME)
            else Intent(Settings.ACTION_SETTINGS)
            runCatching { c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

object BadgeCounts {
    fun snapshot(c: Context): Map<String, Int> = BadgeMath.resolve(
        activeNotifsByPkg = NotifyService.countsByPackage(c),
        unreadChatsByPkg = ChatStore.unreadByPackage(c),
        totalUnreadChats = ChatStore.unreadCount(c),
        unreadFreenetMessages = MessagesCache.unreadCount(c),
        missedFreenetCalls = CallLog.unreadMissedCount(c)
    )

    fun addListener(l: () -> Unit) {
        NotifyService.addListener(l)
        ChatStore.addListener(l)
        MessagesCache.addListener(l)
        CallLog.addListener(l)
    }

    fun removeListener(l: () -> Unit) {
        NotifyService.removeListener(l)
        ChatStore.removeListener(l)
        MessagesCache.removeListener(l)
        CallLog.removeListener(l)
    }
}

object RatioAppTiles {
    private val iconCache = android.util.LruCache<String, android.graphics.Bitmap>(256)

    fun buildBadgePill(
        context: Context,
        p: ThemeManager.Palette,
        count: Int,
        strokeColor: Int = p.card
    ): TextView {
        val label = BadgeMath.formatCount(count)
        val retro = ThemeManager.retro(context)
        return TextView(context).apply {
            text = label
            minWidth = Lcd.dp(context, 16)
            minHeight = Lcd.dp(context, 16)
            val padH = Lcd.dp(context, if (label.length > 1) 4 else 2)
            setPadding(padH, 0, padH, 0)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(p.onAccent)
            typeface = if (retro) LcdTextView.font(context) else LcdTextView.interSemibold(context)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (retro) 11f else 9.5f)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Lcd.dpF(context, 8f)
                setColor(p.accent)
                setStroke(Lcd.dp(context, 1), strokeColor)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    /** Draws an icon without its transparent margin, so it is as big as the edge-to-edge [Glyphs]. */
    private fun trimmedIcon(icon: android.graphics.drawable.Drawable, sizePx: Int): android.graphics.Bitmap {
        fun draw(side: Int, bounds: IconFit.Bounds) =
            android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888).also {
                icon.setBounds(bounds.left, bounds.top, bounds.left + bounds.side, bounds.top + bounds.side)
                icon.draw(android.graphics.Canvas(it))
            }
        val n = IconFit.PROBE
        val probe = draw(n, IconFit.Bounds(0, 0, n))
        val pixels = IntArray(n * n).also { probe.getPixels(it, 0, n, 0, 0, n, n) }
        return draw(sizePx, IconFit.fit(pixels, sizePx))
    }

    fun buildIconView(context: Context, app: AppInfo, p: ThemeManager.Palette, sizeDp: Int): View {
        val pm = context.packageManager
        val retro = ThemeManager.retro(context)
        val themed = ThemeManager.themedIcons(context)
        val sizePx = Lcd.dp(context, sizeDp)
        val key = "${app.pkg}|$themed|${p.fg}|$sizePx"
        val icon = if (retro) null else iconCache.get(key) ?: runCatching {
            val raw = pm.getApplicationIcon(app.pkg).mutate()
            val mono = if (themed && Build.VERSION.SDK_INT >= 33) (raw as? android.graphics.drawable.AdaptiveIconDrawable)?.monochrome else null
            val drawn = mono?.mutate()?.apply { setTint(p.fg) } ?: raw.apply {
                if (themed) colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
            }
            trimmedIcon(drawn, sizePx)
        }.getOrNull()?.also { iconCache.put(key, it) }
        val view: View = if (icon != null) {
            ImageView(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setImageBitmap(icon)
            }
        } else {
            GlyphView(context).apply {
                set(Glyphs.forApp(app.label, app.pkg), p.fg)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        view.layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        return view
    }

    fun buildTile(
        activity: Activity,
        app: AppInfo,
        p: ThemeManager.Palette,
        allCategories: List<String>,
        badgeCount: Int = 0,
        onOpen: () -> Unit = {},
        onChanged: () -> Unit
    ): View = tile(activity, app.label, buildIconView(activity, app, p, 24), p, badgeCount).apply {
        setOnClickListener {
            Sounds.key(activity)
            Launch.open(activity, app)
            onOpen()
        }
        setOnLongClickListener {
            showMenu(activity, app, allCategories, onChanged)
            true
        }
    }

    /** A Home folder: its first four icons in the place of one. */
    fun buildFolderTile(activity: Activity, name: String, apps: List<AppInfo>, p: ThemeManager.Palette, badgeCount: Int): View {
        val icons = GridLayout(activity).apply { columnCount = 2 }
        apps.take(4).forEach { app ->
            icons.addView(buildIconView(activity, app, p, 11), GridLayout.LayoutParams().apply {
                width = Lcd.dp(activity, 11); height = width
                rightMargin = Lcd.dp(activity, 1); bottomMargin = rightMargin
            })
        }
        return tile(activity, name, icons, p, badgeCount).apply {
            contentDescription = activity.t("Folder {0}", contentDescription)
        }
    }

    private fun tile(activity: Activity, label: String, icon: View, p: ThemeManager.Palette, badgeCount: Int): LinearLayout {
        val outer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Lcd.tileBg(activity, p, 10f)
            setPadding(Lcd.dp(activity, 4), Lcd.dp(activity, 9), Lcd.dp(activity, 4), Lcd.dp(activity, 11))
            clipChildren = false
            clipToPadding = false
            contentDescription = if (badgeCount > 0) "$label ($badgeCount)" else label
        }
        val iconWrap = android.widget.FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
        }
        iconWrap.addView(icon, android.widget.FrameLayout.LayoutParams(
            Lcd.dp(activity, 24), Lcd.dp(activity, 24), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ))
        if (badgeCount > 0) {
            iconWrap.addView(
                buildBadgePill(activity, p, badgeCount, p.card),
                android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                )
            )
        }
        outer.addView(iconWrap, LinearLayout.LayoutParams(Lcd.dp(activity, 40), Lcd.dp(activity, 28)))
        outer.addView(TextView(activity).apply {
            text = label
            setTextColor(p.fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = LcdTextView.interLight(activity)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Lcd.dp(activity, 6), 0, 0)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return outer
    }

    fun showMenu(activity: Activity, app: AppInfo, allCategories: List<String>, onChanged: () -> Unit) {
        val builtIn = app.pkg.startsWith("liliput.")
        val system = !builtIn && runCatching {
            (activity.packageManager.getApplicationInfo(app.pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0
        }.getOrDefault(true)
        val dock = RatioPrefs.dockPackages(activity)
        val inDock = app.pkg in dock
        val pinned = app.pkg in ThemeManager.pins(activity)

        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += (if (inDock) activity.t("Remove from dock") else activity.t("Add to dock")) to {
            val next = if (inDock) DockMath.remove(dock, app.pkg) else DockMath.add(dock, app.pkg)
            if (!inDock && next.size == dock.size) {
                Toast.makeText(activity, activity.t("Dock is full ({0})", DockMath.MAX_DOCK), Toast.LENGTH_SHORT).show()
            } else {
                RatioPrefs.saveDockPackages(activity, next)
            }
            onChanged()
        }
        items += activity.t("Move to category…") to { pickCategory(activity, app, allCategories, onChanged) }
        if (!builtIn) {
            val limit = AppTimers.getLimit(activity, app.pkg)
            items += (if (limit != null) activity.t("App timer ({0}m)", limit) else activity.t("Set app timer")) to {
                pickTimer(activity, app, onChanged)
            }
            items += (if (Focus.isGuarded(activity, app.pkg)) activity.t("Focus: no code") else activity.t("Focus: ask a code")) to {
                Focus.toggle(activity, app.pkg); onChanged()
            }
        }
        items += (if (pinned) activity.t("Remove from Home") else activity.t("Add to Home")) to {
            if (!ThemeManager.togglePin(activity, app.pkg) && !pinned) {
                Toast.makeText(activity, activity.t("Home is full ({0})", ThemeManager.MAX_PINS), Toast.LENGTH_SHORT).show()
            }
            onChanged()
        }
        if (pinned) items += activity.t("Move to folder…") to { HomeFolders.move(activity, app, onChanged) }
        if (app.pkg.startsWith(WebApps.PREFIX)) {
            items += activity.t("Remove web app") to { WebApps.remove(activity, app.pkg); onChanged() }
        } else if (app.pkg.startsWith(Shortcuts.PREFIX)) {
            items += activity.t("Remove shortcut") to { Shortcuts.remove(activity, app.pkg); onChanged() }
        } else if (!builtIn) {
            items += activity.t("Hide app") to {
                RatioPrefs.hideApp(activity, app.pkg)
                Toast.makeText(activity, activity.t("{0} hidden", app.label), Toast.LENGTH_SHORT).show()
                onChanged()
            }
            items += activity.t("App info") to {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
            }
            if (!system) {
                items += activity.t("Uninstall") to {
                    activity.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
                }
            }
        }

        AlertDialog.Builder(activity)
            .setTitle(app.label)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun pickCategory(activity: Activity, app: AppInfo, categories: List<String>, onChanged: () -> Unit) {
        val list = (categories + AppCategorizer.DEFAULT_ORDER).distinct()
        val names = list.map { activity.t(it) } + activity.t("+ New category") + activity.t("Reset to auto")
        AlertDialog.Builder(activity)
            .setTitle(activity.t("Move {0} to", app.label))
            .setItems(names.toTypedArray()) { _, which ->
                when (which) {
                    list.size + 1 -> { RatioPrefs.setAppCategory(activity, app.pkg, null); onChanged() }
                    list.size -> {
                        val field = EditText(activity).apply { hint = activity.t("Category name") }
                        AlertDialog.Builder(activity)
                            .setTitle(activity.t("New category"))
                            .setView(field)
                            .setPositiveButton(activity.t("Save")) { _, _ ->
                                val name = field.text.toString().trim()
                                if (name.isNotEmpty()) {
                                    RatioPrefs.setAppCategory(activity, app.pkg, name)
                                    onChanged()
                                }
                            }
                            .setNegativeButton(activity.t("Cancel"), null)
                            .show()
                    }
                    else -> {
                        RatioPrefs.setAppCategory(activity, app.pkg, list[which])
                        onChanged()
                    }
                }
            }
            .show()
    }

    private fun pickTimer(activity: Activity, app: AppInfo, onChanged: () -> Unit) {
        val opts = listOf("15 min" to 15, "30 min" to 30, activity.t("1 hour") to 60, activity.t("2 hours") to 120, activity.t("Remove limit") to 0)
        AlertDialog.Builder(activity)
            .setTitle(activity.t("Daily limit: {0}", app.label))
            .setItems(opts.map { it.first }.toTypedArray()) { _, i ->
                val min = opts[i].second
                if (min == 0) AppTimers.removeLimit(activity, app.pkg)
                else AppTimers.setLimit(activity, app.pkg, min)
                onChanged()
            }
            .show()
    }
}
