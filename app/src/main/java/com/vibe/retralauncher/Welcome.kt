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
        val what = Lcd.box(this, p, "What is Liliput")
        what.addView(Lcd.wrapped(this, "A home screen for a calmer phone: a pixel screen like an old handset, your apps as " +
            "small glyphs, and built-in apps (phone, clock, notes, music, radio and more) that work without any account. " +
            "Focus puts a code in front of the apps that eat your time.", p.fg, 15f))
        add(what)

        val freenet = Lcd.box(this, p, "And Freenet?")
        freenet.addView(Lcd.wrapped(this, "Freenet is a network of computers like yours, with no company or server in the " +
            "middle. A Freenet node on this phone lets Liliput read Radica (a social network), send encrypted Messages, keep " +
            "Orto notes and calendar, save an encrypted backup and open Freenet sites. It is optional: everything else works " +
            "without it.", p.fg, 15f))
        add(freenet)

        val steps = Lcd.box(this, p, "First steps")
        val home = isHome()
        val node = packageManager.getLaunchIntentForPackage(FreenetActivity.NODE_APP) != null
        val number = MessagesKey.number(this) != null
        steps.addView(Lcd.row(this, p, "1 Make Liliput your home", if (home) "done" else "do >") {
            try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) } catch (e: Exception) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), "Choose launcher"))
            }
        })
        steps.addView(Lcd.row(this, p, "2 Install the Freenet node", if (node) "done" else "do >") {
            startActivity(Intent(this, FreenetActivity::class.java))
        })
        steps.addView(Lcd.text(this, "Freenet, Install Node; then start it in the Node app", 13f, p.dim))
        steps.addView(Lcd.row(this, p, "3 Create your identity", if (number) "done" else "do >") {
            startActivity(Intent(this, IdentityActivity::class.java))
        })
        steps.addView(Lcd.text(this, "Your number on Freenet; copy its key somewhere safe", 13f, p.dim))
        steps.addView(Lcd.row(this, p, "4 Lock distracting apps", if (Focus.guarded(this).isNotEmpty()) "done" else "do >") {
            startActivity(Intent(this, FocusAppsActivity::class.java))
        })
        steps.addView(Lcd.text(this, "A bar on Home fills while you keep them closed", 13f, p.dim))
        add(steps)

        add(Lcd.keyRow(this, p, listOf("Start"), 20f) { finish() })
        add(Lcd.text(this, "This guide stays in Settings, About", 13f, p.dim))
    }

    private fun isHome() = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
        ?.activityInfo?.packageName == packageName
}
