package com.vibe.retralauncher

import android.content.Context
import android.content.Intent
import android.provider.Settings

/** First-run guide: what Liliput and Freenet are, and the first steps, each with its state. Also in Settings, About. */
class WelcomeActivity : LcdScreen() {
    override val screenTitle = "Welcome"

    companion object {
        private const val PREFS = "welcome"
        /** Opens the guide once, the first time Home starts. */
        fun once(c: Context) {
            val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean("seen", false)) return
            prefs.edit().putBoolean("seen", true).apply()
            c.startActivity(Intent(c, WelcomeActivity::class.java))
        }
    }

    override fun build() {
        add(Lcd.brandBadge(this, p, "A calmer home screen"))

        val styleIdx = if (ThemeManager.modern(this)) 1 else 0
        val look = Lcd.box(this, p, "Style")
        look.addView(Lcd.keyRow(this, p, ThemeManager.styles.mapIndexed { i, m -> if (i == styleIdx) "[$m]" else m }, 15f) { key ->
            ThemeManager.saveStyle(this, ThemeManager.styles.indexOf(key.trim('[', ']'))); render()
        })
        look.addView(Lcd.wrapped(
            this,
            if (styleIdx == 1) "Modern (Ratio): swipe sideways between Home and Apps, long-press the clock for 7 styles, long-press apps for dock and timers."
            else "Retro (8-bit LCD): pixel font and glyphs, swipe sideways for Home pages, long-press apps for Home and Focus.",
            p.dim,
            13f
        ))
        add(look)

        val steps = Lcd.box(this, p, "Get started")
        val home = isHome()
        val usage = UsageHelper.hasPermission(this)
        steps.addView(Lcd.row(this, p, "1 Make Liliput your home", if (home) "done" else "do >") {
            try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) } catch (e: Exception) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), "Choose launcher"))
            }
        })
        steps.addView(Lcd.row(this, p, "2 Screen time & Wellbeing", if (usage) "done" else "allow >") {
            if (usage) startActivity(Intent(this, WellbeingActivity::class.java))
            else UsageHelper.requestPermission(this)
        })
        steps.addView(Lcd.row(this, p, "3 Lock distracting apps", if (Focus.guarded(this).isNotEmpty()) "done" else "do >") {
            startActivity(Intent(this, FocusAppsActivity::class.java))
        })
        steps.addView(Lcd.text(this, "Built-in phone, clock, notes, music and radio work offline with no account.", 13f, p.dim))
        add(steps)

        val freenet = Lcd.box(this, p, "Optional · Freenet")
        val node = NodeService.running || FreenetNode.recentlyUp()
        val number = MessagesKey.number(this) != null
        freenet.addView(Lcd.wrapped(
            this,
            "Freenet is a peer-to-peer network with no central servers (optional — everything else works without it):\n" +
                "• Viso: your decentralized identity and personas, used to sign in across apps.\n" +
                "• Radica: plain-text social feed, encrypted Messages and peer-to-peer Calls.\n" +
                "• Orto: encrypted vault that syncs your Notes, Checklist, Habits and Calendar.",
            p.dim,
            13f
        ))
        freenet.addView(Lcd.row(this, p, "Start the Freenet node", if (node) "done" else "do >") {
            startActivity(Intent(this, FreenetActivity::class.java))
        })
        freenet.addView(Lcd.row(this, p, "Create your identity", if (number) "done" else "do >") {
            startActivity(Intent(this, IdentityActivity::class.java))
        })
        freenet.addView(Lcd.row(this, p, "Viso personas", ">") {
            startActivity(Intent(this, VisoActivity::class.java))
        })
        add(freenet)

        add(Lcd.keyRow(this, p, listOf("Start"), 20f) { finish() })
        add(Lcd.text(this, "This guide stays in Settings, About", 13f, p.dim))
    }

    private fun isHome() = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
        ?.activityInfo?.packageName == packageName
}
