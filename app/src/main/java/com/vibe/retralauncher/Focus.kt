package com.vibe.retralauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import kotlin.random.Random

/** Opens apps, putting a code screen in front of the ones marked for Focus. */
object Launch {
    fun open(activity: Activity, app: AppInfo) {
        if (Focus.isGuarded(activity, app.pkg)) {
            activity.startActivity(Intent(activity, FocusActivity::class.java).putExtra("pkg", app.pkg))
            return
        }
        try {
            activity.startActivity(app.launch)
        } catch (e: Exception) {
            Toast.makeText(activity, "Cannot open " + app.label, Toast.LENGTH_SHORT).show()
        }
    }
}

object Focus {
    private fun prefs(context: Context) = context.getSharedPreferences("focus", Context.MODE_PRIVATE)

    fun guarded(context: Context): Set<String> = prefs(context).getStringSet("apps", emptySet())!!
    fun isGuarded(context: Context, pkg: String) = pkg in guarded(context)

    fun toggle(context: Context, pkg: String) {
        val set = guarded(context).toMutableSet()
        if (!set.remove(pkg)) set.add(pkg)
        prefs(context).edit().putStringSet("apps", set).apply()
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
        top.addView(Lcd.text(this, "TYPE THIS CODE", 12f, p.dim).apply { centered = true; setPadding(0, Lcd.dp(this@FocusActivity, 30), 0, 0) }, fill())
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
                    try { startActivity(target.launch) } catch (e: Exception) {
                        Toast.makeText(this, "Cannot open " + target.label, Toast.LENGTH_SHORT).show()
                    }
                    finish()
                } else if (typed.length == 4) {
                    Toast.makeText(this, "Wrong code", Toast.LENGTH_SHORT).show()
                    typed = ""
                    entry.setText(entryText())
                }
            })
        }
        add(Lcd.row(this, p, "NOT NOW", "") { finish() })
    }

    private fun entryText() = (0 until 4).joinToString(" ") { typed.getOrNull(it)?.toString() ?: "_" }

    private fun fill() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}

/** Pick which apps ask for a code before opening. */
class FocusAppsActivity : LcdScreen() {
    override val screenTitle = "Focus"
    private var apps: List<AppInfo> = emptyList()

    override fun build() {
        add(Lcd.text(this, "Marked apps ask you to type a code before they open. Only from this launcher.", 14f, p.dim))
        if (apps.isEmpty()) {
            Net.async({ AppLoader.load(this) }) { r -> apps = r.getOrDefault(emptyList()).filter { !it.pkg.startsWith("liliput.") }; if (apps.isNotEmpty()) render() }
            return
        }
        val guarded = Focus.guarded(this)
        val box = Lcd.box(this, p, "${guarded.size} with a code")
        apps.forEach { app ->
            box.addView(Lcd.row(this, p, (if (app.pkg in guarded) "[x] " else "[ ] ") + app.label, "") {
                Focus.toggle(this, app.pkg); render()
            })
        }
        add(box)
    }

    override fun headerRight() = "${Focus.guarded(this).size} on"
}

/** Reorder or remove the apps pinned to Home. */
class HomeAppsActivity : LcdScreen() {
    override val screenTitle = "Home apps"
    private var apps: Map<String, AppInfo> = emptyMap()

    override fun build() {
        if (apps.isEmpty()) {
            Net.async({ AppLoader.load(this) }) { r -> apps = r.getOrDefault(emptyList()).associateBy { it.pkg }; render() }
        }
        val pins = ThemeManager.pins(this)
        add(Lcd.row(this, p, "+ Add apps", "${pins.size}/${ThemeManager.MAX_PINS} >") {
            startActivity(Intent(this, AppListActivity::class.java))
        })
        val box = Lcd.box(this, p, if (pins.isEmpty()) "No pins: Home shows the first ${ThemeManager.MAX_PINS} apps" else "Order on Home")
        pins.forEach { pkg ->
            val label = apps[pkg]?.label ?: pkg
            val row = Lcd.row(this, p, label.take(18), "")
            listOf("^" to -1, "v" to 1, "x" to 0).forEach { (k, d) ->
                row.addView(Lcd.key(this, p, k, 16f) {
                    if (d == 0) ThemeManager.togglePin(this, pkg) else ThemeManager.movePin(this, pkg, d)
                    render()
                }, LinearLayout.LayoutParams(Lcd.dp(this, 40), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = Lcd.dp(this@HomeAppsActivity, 4)
                })
            }
            box.addView(row)
        }
        add(box)
    }
}
