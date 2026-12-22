package com.vibe.retralauncher

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.Toast
import kotlin.random.Random

/** Opens apps, enforcing Detox Mode, App Timers, Focus Hours and Focus code locks. */
object Launch {
    fun open(activity: Activity, app: AppInfo) {
        if (!DetoxMode.isAppAllowed(activity, app.pkg)) {
            Toast.makeText(activity, "Blocked — Detox mode active", Toast.LENGTH_SHORT).show()
            return
        }
        if (AppTimers.isLimitReached(activity, app.pkg)) {
            Toast.makeText(activity, "Daily limit reached for ${app.label}", Toast.LENGTH_SHORT).show()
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

/** Long-press menu for an app: pin, Focus code, app info, uninstall. */
object AppMenu {
    fun show(activity: Activity, app: AppInfo, changed: () -> Unit) {
        val builtIn = app.pkg.startsWith("liliput.")
        val system = !builtIn && runCatching {
            (activity.packageManager.getApplicationInfo(app.pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
        }.getOrDefault(true)
        val pinned = app.pkg in ThemeManager.pins(activity)
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += (if (pinned) activity.t("Remove from Home") else activity.t("Add to Home")) to {
            if (!ThemeManager.togglePin(activity, app.pkg) && !pinned) {
                Toast.makeText(activity, activity.t("Home is full ({0})", ThemeManager.MAX_PINS), Toast.LENGTH_SHORT).show()
            }
            changed()
        }
        if (pinned) items += activity.t("Move to page…") to { HomePages.choose(activity, app.pkg, changed) }
        if (app.pkg.startsWith(WebApps.PREFIX)) {
            items += activity.t("Remove web app") to { WebApps.remove(activity, app.pkg); changed() }
        } else if (app.pkg.startsWith(Shortcuts.PREFIX)) {
            items += activity.t("Remove shortcut") to { Shortcuts.remove(activity, app.pkg); changed() }
        } else if (!builtIn) {
            items += (if (Focus.isGuarded(activity, app.pkg)) activity.t("Focus: no code") else activity.t("Focus: ask a code")) to {
                Focus.toggle(activity, app.pkg); changed()
            }
            items += activity.t("App info") to {
                activity.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + app.pkg)))
            }
            // System apps can only be disabled from App info, not uninstalled.
            if (!system) items += activity.t("Uninstall") to {
                activity.startActivity(Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + app.pkg)))
            }
        }
        android.app.AlertDialog.Builder(activity)
            .setTitle(app.label)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }
}

/** Moving Home items (apps and widgets) between pages. */
object HomePages {
    /** Long-press menu of a Home widget. */
    fun menu(activity: Activity, item: String, name: String, changed: () -> Unit) {
        val items = listOf<Pair<String, () -> Unit>>(
            activity.t("Move to page…") to { choose(activity, item, changed) },
            activity.t("Move up") to { ThemeManager.movePin(activity, item, -1); changed() },
            activity.t("Move down") to { ThemeManager.movePin(activity, item, 1); changed() },
            activity.t("Remove from Home") to { ThemeManager.savePages(activity, PageMath.remove(ThemeManager.pages(activity), item)); changed() }
        )
        android.app.AlertDialog.Builder(activity).setTitle(name)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    /** Page picker: every page, plus a new one at the end. */
    fun choose(activity: Activity, item: String, changed: () -> Unit) {
        val pages = ThemeManager.pages(activity)
        val here = PageMath.pageOf(pages, item)
        val names = pages.indices.map { activity.t("Page {0}", it + 1) + if (it == here) activity.t(" (here)") else "" } + activity.t("New page")
        android.app.AlertDialog.Builder(activity).setTitle(activity.t("Move to"))
            .setItems(names.toTypedArray()) { _, i -> if (i != here) { ThemeManager.moveToPage(activity, item, i); changed() } }.show()
    }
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
        if (Focus.guarded(this).isEmpty() || !isApp(pkg, event.className?.toString() ?: return)) return
        if (!Focus.gate.front(pkg, Focus.isGuarded(this, pkg))) return
        startActivity(Intent(this, FocusActivity::class.java).putExtra("pkg", pkg).putExtra("watch", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    /** A screen of an app the user can open: not a keyboard, a dialog, the recent apps or a permission prompt. */
    private fun isApp(pkg: String, cls: String) = runCatching {
        packageManager.getActivityInfo(ComponentName(pkg, cls), 0)
        packageManager.getLaunchIntentForPackage(pkg) != null
    }.getOrDefault(false)

    override fun onInterrupt() {}

    companion object {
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

/** Home pages: reorder, move between pages or remove apps and widgets. */
class HomeAppsActivity : LcdScreen() {
    override val screenTitle = "Home pages"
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
        val pages = ThemeManager.pages(this)
        val gone = PageMath.WIDGETS.filter { PageMath.pageOf(pages, it) < 0 }
        if (gone.isNotEmpty()) add(Lcd.row(this, p, t("+ Restore widgets"), "${gone.size} >") {
            ThemeManager.savePages(this, listOf(gone + pages[0]) + pages.drop(1)); render()
        })
        pages.forEachIndexed { i, page ->
            val caption = t("Page {0}", i + 1) + if (i == 0 && pins.isEmpty()) t(": no pins, shows the first {0} apps", ThemeManager.DEFAULT_HOME) else ""
            val box = Lcd.box(this, p, caption)
            if (page.isEmpty()) box.addView(Lcd.row(this, p, t("Empty"), ""))
            page.forEach { item ->
                val label = when (item) { "w:strip" -> "[${t("Time, steps, alarm")}]"; "w:today" -> "[${t("Today")}]"; "w:weather" -> "[${t("Weather")}]"; else -> apps[item]?.label ?: item }
                // tap the name to move it to another page
                val row = Lcd.row(this, p, label.take(18), "") { HomePages.choose(this, item) { render() } }
                listOf("^" to -1, "v" to 1, "x" to 0).forEach { (k, d) ->
                    row.addView(Lcd.key(this, p, k, 16f) {
                        if (d == 0) ThemeManager.savePages(this, PageMath.remove(ThemeManager.pages(this), item)) else ThemeManager.movePin(this, item, d)
                        render()
                    }, LinearLayout.LayoutParams(Lcd.dp(this, 40), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = Lcd.dp(this@HomeAppsActivity, 4)
                    })
                }
                box.addView(row)
            }
            add(box)
        }
        add(Lcd.text(this, t("Tap a name to move it to another page. On Home: swipe sideways, long-press to move."), 13f, p.dim))
    }
}
