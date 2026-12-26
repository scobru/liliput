package com.vibe.retralauncher

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import kotlin.random.Random

/** Opens apps, enforcing Detox Mode, App Timers, Focus Hours and Focus code locks. */
object Launch {
    fun open(activity: Activity, app: AppInfo) {
        if (!DetoxMode.isAppAllowed(activity, app.pkg)) {
            Toast.makeText(activity, activity.t("Blocked: Detox mode is on"), Toast.LENGTH_SHORT).show()
            return
        }
        if (AppTimers.isLimitReached(activity, app.pkg)) {
            Toast.makeText(activity, activity.t("Daily limit reached for {0}", app.label), Toast.LENGTH_SHORT).show()
            return
        }
        val focusGate = Focus.isGuarded(activity, app.pkg) ||
            (FocusHours.isActiveNow(activity) && !app.pkg.startsWith("liliput.") && app.pkg !in DetoxMode.allowedApps(activity))
        if (focusGate) {
            activity.startActivity(Intent(activity, FocusActivity::class.java).putExtra("pkg", app.pkg))
            return
        }
        try {
            if (!app.pkg.startsWith("liliput.")) ChatStore.markPackageRead(activity.applicationContext, app.pkg)
            activity.startActivity(app.launch)
        } catch (e: Exception) {
            Toast.makeText(activity, activity.t("Cannot open {0}", app.label), Toast.LENGTH_SHORT).show()
        }
    }
}

/** Dialogs to make, fill, rename and undo Home folders. */
object HomeFolders {
    /** Puts a Home app in a folder, a new one included, or takes it out of the one it is in. */
    fun move(activity: Activity, app: AppInfo, changed: () -> Unit) {
        val home = ThemeManager.home(activity)
        val here = HomeMath.folderOf(home, app.pkg)
        fun put(name: String) {
            val now = ThemeManager.home(activity)
            save(activity, HomeMath.setFolder(now, name, content(now, name) + app.pkg), changed)
        }
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (here != null) items += activity.t("Out of \"{0}\"", here) to {
            save(activity, HomeMath.setFolder(home, here, content(home, here) - app.pkg), changed)
        }
        home.mapNotNull { it.folder }.filter { it != here }.forEach { items += it to { put(it) } }
        items += activity.t("+ New folder") to { askName(activity, activity.t("New folder"), "") { put(it) } }
        AlertDialog.Builder(activity).setTitle(activity.t("Move to folder"))
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    fun create(activity: Activity, apps: List<AppInfo>, changed: () -> Unit) =
        askName(activity, activity.t("New folder"), "") { choose(activity, it, apps, changed) }

    fun menu(activity: Activity, name: String, apps: List<AppInfo>, changed: () -> Unit) {
        val items = listOf<Pair<String, () -> Unit>>(
            activity.t("Choose apps") to { choose(activity, name, apps, changed) },
            activity.t("Rename") to {
                askName(activity, activity.t("Rename"), name) { new ->
                    val home = ThemeManager.home(activity)
                    if (new != name && home.any { it.folder == new }) toast(activity, activity.t("There is already a folder \"{0}\"", new))
                    else save(activity, HomeMath.rename(home, name, new), changed)
                }
            },
            activity.t("Undo the folder (apps stay on Home)") to {
                save(activity, HomeMath.setFolder(ThemeManager.home(activity), name, emptyList()), changed)
            },
        )
        AlertDialog.Builder(activity).setTitle(name)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    /** Tick list of every app: the ticked ones become the folder's content. */
    private fun choose(activity: Activity, name: String, apps: List<AppInfo>, changed: () -> Unit) {
        val before = content(ThemeManager.home(activity), name)
        val picked = before.toMutableList()
        AlertDialog.Builder(activity).setTitle(name)
            .setMultiChoiceItems(apps.map { it.label }.toTypedArray(), BooleanArray(apps.size) { apps[it].pkg in before }) { _, i, on ->
                if (on) picked += apps[i].pkg else picked -= apps[i].pkg
            }
            .setPositiveButton(activity.t("Save")) { _, _ -> save(activity, HomeMath.setFolder(ThemeManager.home(activity), name, picked), changed) }
            .setNegativeButton(activity.t("Cancel"), null).show()
    }

    private fun askName(activity: Activity, title: String, name: String, done: (String) -> Unit) {
        val field = EditText(activity).apply { hint = activity.t("Folder name"); setSingleLine(); setText(name); setSelection(name.length) }
        AlertDialog.Builder(activity).setTitle(title).setView(field)
            .setPositiveButton(activity.t("OK")) { _, _ -> field.text.toString().trim().takeIf { it.isNotEmpty() }?.let(done) }
            .setNegativeButton(activity.t("Cancel"), null).show()
    }

    private fun content(home: List<HomeItem>, name: String) = home.firstOrNull { it.folder == name }?.apps.orEmpty()

    private fun save(activity: Activity, home: List<HomeItem>, changed: () -> Unit) {
        if (HomeMath.apps(home).size > ThemeManager.MAX_PINS) return toast(activity, activity.t("Home is full ({0})", ThemeManager.MAX_PINS))
        ThemeManager.saveHome(activity, home)
        changed()
    }

    private fun toast(activity: Activity, text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}

object Focus {
    /** Shared by [FocusActivity], which unlocks, and [FocusWatchService], which checks. */
    val gate = FocusGate()

    private fun prefs(context: Context) = context.getSharedPreferences("focus", Context.MODE_PRIVATE)

    fun guarded(context: Context): Set<String> = prefs(context).getStringSet("apps", emptySet())!!
    fun isGuarded(context: Context, pkg: String) = pkg in guarded(context)

    fun toggle(context: Context, pkg: String) {
        val set = guarded(context).toMutableSet()
        if (!set.remove(pkg)) set.add(pkg)
        prefs(context).edit().putStringSet("apps", set).apply()
        since(context) // the streak starts with the first locked app
    }

    /** When the current streak began: the last time a locked app was opened (or the first lock). */
    fun since(context: Context): Long {
        val p = prefs(context)
        return p.getLong("since", 0L).takeIf { it > 0 } ?: System.currentTimeMillis().also { p.edit().putLong("since", it).apply() }
    }

    fun streak(context: Context) = System.currentTimeMillis() - since(context)
    fun best(context: Context) = maxOf(prefs(context).getLong("best", 0L), streak(context))

    /** A locked app was opened: keep the record, start again. */
    fun broke(context: Context) {
        prefs(context).edit().putLong("best", best(context)).putLong("since", System.currentTimeMillis()).apply()
    }
}

/** "Type this code" gate: a random 4-digit code must be typed before the app opens. */
class FocusActivity : LcdScreen() {
    override val screenTitle = "Focus"
    override val scrolls = false
    private val code = (1..4).map { Random.nextInt(10) }.joinToString("")
    private var typed = ""
    private var app: AppInfo? = null

    override fun build() {
        val pkg = intent.getStringExtra("pkg") ?: return finish()
        val target = app ?: AppLoader.load(this).firstOrNull { it.pkg == pkg }?.also { app = it } ?: return finish()

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(0, Lcd.dp(this@FocusActivity, 20), 0, 0)
        }
        val size = Lcd.dp(this, 36)
        top.addView(GlyphView(this).apply { set(Glyphs.forApp(target.label, target.pkg), p.fg) }, LinearLayout.LayoutParams(size, size))
        top.addView(Lcd.text(this, target.label, 20f, p.fg).apply { centered = true }, fill())
        top.addView(Lcd.text(this, t("TYPE THIS CODE"), 12f, p.dim).apply { centered = true; setPadding(0, Lcd.dp(this@FocusActivity, 30), 0, 0) }, fill())
        top.addView(Lcd.text(this, code.toCharArray().joinToString(" "), 34f, p.bg).apply {
            setBackgroundColor(p.fg)
            val pad = Lcd.dp(this@FocusActivity, 10)
            setPadding(pad, 0, pad, 0)
        })
        val entry = Lcd.text(this, entryText(), 34f, p.fg).apply { centered = true; setPadding(0, Lcd.dp(this@FocusActivity, 16), 0, 0) }
        top.addView(entry, fill())
        add(top.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) })

        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("CLR", "0", "<")).forEach { keys ->
            add(Lcd.keyRow(this, p, keys, 24f) { key ->
                typed = when (key) {
                    "CLR" -> ""
                    "<" -> typed.dropLast(1)
                    else -> (typed + key).take(4)
                }
                entry.setText(entryText())
                if (typed == code) {
                    Focus.broke(this)
                    try { startActivity(target.launch); Focus.gate.unlock(target.pkg) } catch (e: Exception) {
                        Toast.makeText(this, t("Cannot open {0}", target.label), Toast.LENGTH_SHORT).show()
                    }
                    finish()
                } else if (typed.length == 4) {
                    Toast.makeText(this, t("Wrong code"), Toast.LENGTH_SHORT).show()
                    typed = ""
                    entry.setText(entryText())
                }
            })
        }
        add(Lcd.text(this, t("Streak {0}: opening resets it", FocusMath.duration(Focus.streak(this))), 13f, p.dim).apply { centered = true; layoutParams = fill() })
        add(Lcd.row(this, p, t("NOT NOW"), "") { leave() })
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() = leave()

    /** Over an app opened from outside Liliput, closing this screen would show that app again: go Home instead. */
    private fun leave() {
        if (intent.getBooleanExtra("watch", false)) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun entryText() = (0 until 4).joinToString(" ") { typed.getOrNull(it)?.toString() ?: "_" }

    private fun fill() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

/**
 * Asks the Focus code for locked apps opened outside Liliput (recent apps, notifications, links).
 * It is told only which app is in front; it cannot read the screen (res/xml/focus_watch.xml).
 */
class FocusWatchService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        if (Focus.guarded(this).isEmpty()) return
        val guarded = Focus.isGuarded(this, pkg)
        val now = SystemClock.elapsedRealtime()
        // Before isApp: a locker may cover the app with a plain window instead of a screen of its own.
        if (!guarded && isLocker(pkg, cls)) return Focus.gate.covered(now)
        if (!isApp(pkg, cls) || !Focus.gate.front(pkg, guarded, now)) return
        startActivity(Intent(this, FocusActivity::class.java).putExtra("pkg", pkg).putExtra("watch", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    /** A screen of an app the user can open: not a keyboard, a dialog, the recent apps or a permission prompt. */
    private fun isApp(pkg: String, cls: String) = runCatching {
        packageManager.getActivityInfo(ComponentName(pkg, cls), 0)
        packageManager.getLaunchIntentForPackage(pkg) != null
    }.getOrDefault(false)

    private fun isLocker(pkg: String, cls: String) = runCatching {
        val home = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        if (pkg == packageName || pkg == home?.activityInfo?.packageName) return false // Home always counts as leaving
        if (packageManager.getLaunchIntentForPackage(pkg) == null) return false // the system's own windows
        val info = packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES)
        FocusGate.isLocker(info.requestedPermissions.orEmpty().toList(), info.services.orEmpty().mapNotNull { it.permission }) ||
            // Lock screens stay out of the recent apps; this also catches the lockers built into some phones.
            packageManager.getActivityInfo(ComponentName(pkg, cls), 0).flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0
    }.getOrDefault(false)

    override fun onInterrupt() {}

    override fun onServiceConnected() { instance = this }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        private var instance: FocusWatchService? = null

        /** Turns the screen off as the power key does, so the fingerprint still unlocks it. */
        fun lockScreen(a: Activity) {
            if (Build.VERSION.SDK_INT < 28) return
            val on = instance ?: return askForLock(a)
            on.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }

        /** Android lets only an accessibility service turn the screen off: explains it and leads to the switch. */
        fun askForLock(a: Activity) {
            android.app.AlertDialog.Builder(a)
                .setMessage(a.t("To turn the screen off, Liliput needs \"Liliput Focus\" turned on in Accessibility."))
                .setPositiveButton(a.t("Open")) { _, _ -> a.startActivity(Intent(a, FocusAppsActivity::class.java)) }
                .setNegativeButton(a.t("Cancel"), null).show()
        }

        fun enabled(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { it.startsWith(c.packageName + "/") }
    }
}

/** Pick which apps ask for a code before opening. */
class FocusAppsActivity : LcdScreen() {
    override val screenTitle = "Focus"
    private var apps: List<AppInfo> = emptyList()

    override fun build() {
        add(Lcd.text(this, t("Marked apps ask you to type a code before they open."), 14f, p.dim))
        val watching = FocusWatchService.enabled(this)
        val watch = Lcd.box(this, p, t("Outside Liliput"))
        watch.addView(Lcd.row(this, p, t("Recent apps, notifications"), if (watching) t("on") else t("turn on >")) {
            Calls.open(this, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        if (!watching) {
            watch.addView(Lcd.wrapped(this, t("Now the code is asked only when you open an app from Liliput. To ask it everywhere, turn on " +
                "\"Liliput Focus\" in Accessibility. It only sees which app is in front, never what is on the screen."), p.dim, 13f))
            if (Build.VERSION.SDK_INT >= 33) {
                watch.addView(Lcd.wrapped(this, t("If Android says the setting is restricted: open App info, tap the three dots, " +
                    "\"Allow restricted settings\", then try again."), p.dim, 13f))
                watch.addView(Lcd.row(this, p, t("App info"), ">") {
                    Calls.open(this, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
                })
            }
        }
        add(watch)
        if (Focus.guarded(this).isNotEmpty()) {
            val ms = Focus.streak(this)
            val box = Lcd.box(this, p, t("Streak"))
            box.addView(Lcd.row(this, p, t("Level {0}", FocusMath.level(ms)), FocusMath.duration(ms)))
            box.addView(Lcd.text(this, FocusMath.bar(FocusMath.progress(ms), 16), 22f, p.fg))
            box.addView(Lcd.wrapped(this, t("Best: {0}. The bar fills while you leave marked apps closed; " +
                "each level takes longer (1h, 3h, 6h, 12h, 1d, 2d, 3d, 1 week). Opening one starts it again.", FocusMath.duration(Focus.best(this))), p.dim, 13f))
            add(box)
        }
        if (apps.isEmpty()) {
            Net.async({ AppLoader.load(this) }) { r -> apps = r.getOrDefault(emptyList()).filter { !it.pkg.startsWith("liliput.") }; if (apps.isNotEmpty()) render() }
            return
        }
        val guarded = Focus.guarded(this)
        val box = Lcd.box(this, p, t("{0} with a code", guarded.size))
        apps.forEach { app ->
            box.addView(Lcd.row(this, p, (if (app.pkg in guarded) "[x] " else "[ ] ") + app.label, "") {
                Focus.toggle(this, app.pkg); render()
            })
        }
        add(box)
    }

    override fun headerRight() = t("{0} on", Focus.guarded(this).size)
}

/** The apps pinned to Home: reorder, group in folders or remove. */
class HomeAppsActivity : LcdScreen() {
    override val screenTitle = "Pinned apps"
    private var apps: Map<String, AppInfo> = emptyMap()

    override fun build() {
        if (apps.isEmpty()) {
            Net.async({ AppLoader.load(this) }) { r -> apps = r.getOrDefault(emptyList()).associateBy { it.pkg }; render() }
        }
        val pins = ThemeManager.pins(this)
        add(Lcd.row(this, p, t("+ Add apps"), "${pins.size}/${ThemeManager.MAX_PINS} >") {
            startActivity(Intent(this, AppListActivity::class.java))
        })
        add(Lcd.row(this, p, t("+ All Liliput apps"), "${MiniApps.all.size} >") {
            val added = ThemeManager.pinAll(this, MiniApps.packages())
            Toast.makeText(this, if (added > 0) t("Added {0}", added) else t("Already on Home, or Home is full"), Toast.LENGTH_SHORT).show()
            render()
        })
        val all = apps.values.toList() // in the order of AppLoader, by name
        add(Lcd.row(this, p, t("+ New folder"), ">") { if (all.isNotEmpty()) HomeFolders.create(this, all) { render() } })
        val home = ThemeManager.home(this)
        val box = Lcd.box(this, p, t("Home"))
        if (home.isEmpty()) box.addView(Lcd.row(this, p, t("Empty"), ""))
        home.forEach { item ->
            val move = { d: Int -> ThemeManager.saveHome(this, HomeMath.shift(ThemeManager.home(this), item, d)) }
            if (item.folder == null) return@forEach box.addView(appRow(item.apps.first(), "", move))
            box.addView(keys(Lcd.row(this, p, "[${item.folder.take(14)}]", "") { HomeFolders.menu(this, item.folder, all) { render() } },
                "^" to { move(-1) }, "v" to { move(1) }))
            item.apps.forEach { app ->
                box.addView(appRow(app, "  ") { d -> ThemeManager.saveHome(this, HomeMath.shiftInFolder(ThemeManager.home(this), app, d)) })
            }
        }
        add(box)
        add(Lcd.wrapped(this, t("Tap an app to put it in a folder, tap a [folder] to change it."), p.dim, 13f))
    }

    private fun appRow(pkg: String, indent: String, move: (Int) -> Unit): LinearLayout {
        val app = apps[pkg]
        return keys(Lcd.row(this, p, indent + (app?.label ?: pkg).take(18), "") { app?.let { HomeFolders.move(this, it) { render() } } },
            "^" to { move(-1) }, "v" to { move(1) }, "x" to { ThemeManager.saveHome(this, HomeMath.remove(ThemeManager.home(this), pkg)) })
    }

    private fun keys(row: LinearLayout, vararg keys: Pair<String, () -> Unit>) = row.apply {
        keys.forEach { (label, action) ->
            addView(Lcd.key(context, p, label, 16f) { action(); render() },
                LinearLayout.LayoutParams(Lcd.dp(context, 40), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = Lcd.dp(context, 4) })
        }
    }
}
