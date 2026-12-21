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
        add(Lcd.brandBadge(this, p, t("A calmer home screen")))

        val what = Lcd.box(this, p, t("What is Liliput"))
        what.addView(Lcd.wrapped(this, t("A home screen for a calmer phone: clean rounded cards (or retro terminal mode with " +
            "pixel glyphs), and built-in apps (notes, checklist, habits, calendar, radio and more) that work without any account. " +
            "Focus puts a code in front of the apps that eat your time."), p.fg, 15f))
        add(what)

        val freenet = Lcd.box(this, p, t("And Freenet?"))
        freenet.addView(Lcd.wrapped(this, t("Think of Freenet as a peer-to-peer internet and your own personal cloud: " +
            "a network of computers like yours, with no company or server in the middle. A Freenet node on this phone " +
            "lets Liliput read Radica (a social network), send encrypted Messages, keep Orto notes and calendar, save an " +
            "encrypted backup and open Freenet sites. It is optional: everything else works without it."), p.fg, 15f))
        add(freenet)

        val plain = Lcd.box(this, p, t("In plain words"))
        listOf(
            t("Freenet") to t("Think of it like a P2P internet and your own cloud: no company runs it, and your encrypted data belongs only to you."),
            t("Viso") to t("Think of it like \"Sign in with Google\": one identity you control to log into Freenet apps with your personas."),
            t("Orto") to t("Think of it like Google Workspace: your private notes, checklists, habits and calendar, synced on Freenet."),
            t("Radica") to t("Think of it like Instagram or Facebook: a social feed for posts, profiles and people you follow."),
            t("Messages & Calls") to t("Think of them like WhatsApp: encrypted chats and voice or video calls using your Freenet number."),
            t("Identity & Key") to t("Your Freenet number is like your phone number or username; its secret key is your master password - keep a backup safe.")
        ).forEachIndexed { i, (name, desc) ->
            plain.addView(Lcd.text(this, name, 15f, p.fg).apply {
                if (i > 0) setPadding(0, Lcd.dp(this@WelcomeActivity, 8), 0, 0)
            })
            plain.addView(Lcd.wrapped(this, desc, p.dim, 14f))
        }
        add(plain)

        val steps = Lcd.box(this, p, t("First steps"))
        val home = isHome()
        val usage = UsageHelper.hasPermission(this)
        val node = NodeService.running || FreenetNode.recentlyUp()
        val number = MessagesKey.number(this) != null
        steps.addView(Lcd.row(this, p, t("1 Make Liliput your home"), if (home) t("done") else t("do >")) {
            try { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) } catch (e: Exception) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), t("Choose launcher")))
            }
        })
        steps.addView(Lcd.row(this, p, t("2 Screen time & Wellbeing"), if (usage) t("done") else t("allow >")) {
            if (usage) startActivity(Intent(this, WellbeingActivity::class.java))
            else UsageHelper.requestPermission(this)
        })
        steps.addView(Lcd.row(this, p, t("3 Start the Freenet node"), if (node) t("done") else t("do >")) {
            startActivity(Intent(this, FreenetActivity::class.java))
        })
        steps.addView(Lcd.text(this, t("Freenet, Node, Start: the node runs inside Liliput"), 13f, p.dim))
        steps.addView(Lcd.row(this, p, t("4 Create your identity"), if (number) t("done") else t("do >")) {
            startActivity(Intent(this, IdentityActivity::class.java))
        })
        steps.addView(Lcd.text(this, t("Your number on Freenet; copy its key somewhere safe"), 13f, p.dim))
        steps.addView(Lcd.row(this, p, t("5 Lock distracting apps"), if (Focus.guarded(this).isNotEmpty()) t("done") else t("do >")) {
            startActivity(Intent(this, FocusAppsActivity::class.java))
        })
        steps.addView(Lcd.text(this, t("A bar on Home fills while you keep them closed"), 13f, p.dim))
        add(steps)

        add(Lcd.keyRow(this, p, listOf(t("Start")), 20f) { finish() })
        add(Lcd.text(this, t("This guide stays in Settings, About"), 13f, p.dim))
    }

    private fun isHome() = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
        ?.activityInfo?.packageName == packageName
}
