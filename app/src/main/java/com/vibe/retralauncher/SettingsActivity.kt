package com.vibe.retralauncher

import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast

/** Settings, rebuilt on every change so every view always uses the current palette. */
class SettingsActivity : LcdScreen() {
    override val screenTitle = "Settings"
    private var wallpaper = 1
    private var updateStatus: String? = null // "checking…" / "downloading…" next to Check for updates

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra("update", false)) root.post { checkUpdate() } // from Home's notice
    }

    override fun build() {
        val screen = Lcd.box(this, p, t("Screen"))
        screen.addView(Lcd.row(this, p, t("Language"), I18n.currentLabel(this) + " >") { askLanguage() })
        val retro = ThemeManager.retro(this)
        screen.addView(Lcd.row(this, p, t("Retro mode"), if (retro) t("ON") else t("OFF")) {
            ThemeManager.saveRetro(this, !retro); render()
        })
        if (!retro) {
            val themed = ThemeManager.themedIcons(this)
            screen.addView(Lcd.row(this, p, t("App icons"), (if (themed) t("One color") else t("Colored")) + " >") {
                ThemeManager.saveThemedIcons(this, !themed); render()
            })
            screen.addView(Lcd.row(this, p, t("Clock style"), RatioClockPrefs.style(this).displayName + " >") {
                startActivity(Intent(this, ClockPickerActivity::class.java))
            })
            screen.addView(Lcd.row(this, p, t("Root widgets"), t("Order & visibility >")) {
                startActivity(Intent(this, RootWidgetsActivity::class.java))
            })
            screen.addView(Lcd.row(this, p, t("Tile columns"), "${RatioPrefs.tilesColumns(this)} >") {
                val opts = listOf(t("3 columns") to 3, t("4 columns") to 4, t("5 columns") to 5)
                AlertDialog.Builder(this).setTitle(t("Tile columns"))
                    .setItems(opts.map { it.first }.toTypedArray()) { _, i ->
                        RatioPrefs.setTilesColumns(this, opts[i].second); render()
                    }.show()
            })
            val hiddenCount = RatioPrefs.hiddenApps(this).size
            screen.addView(Lcd.row(this, p, t("Hidden apps"), "$hiddenCount >") {
                val hidden = RatioPrefs.hiddenApps(this).sorted()
                if (hidden.isEmpty()) {
                    Toast.makeText(this, t("No hidden apps"), Toast.LENGTH_SHORT).show()
                } else {
                    AlertDialog.Builder(this).setTitle(t("Tap to unhide"))
                        .setItems(hidden.toTypedArray()) { _, i ->
                            RatioPrefs.unhideApp(this, hidden[i]); render()
                        }.show()
                }
            })
        }
        screen.addView(Lcd.row(this, p, t("Theme"), t(ThemeManager.themes[ThemeManager.themeIndex(this)].name) + " >") {
            val names = ThemeManager.themes.map { t(it.name) }.toTypedArray()
            AlertDialog.Builder(this).setSingleChoiceItems(names, ThemeManager.themeIndex(this)) { d, i ->
                ThemeManager.saveTheme(this, i); d.dismiss(); render()
            }.show()
        })
        screen.addView(Lcd.text(this, t("Colors"), 17f, p.fg).apply { setPadding(0, Lcd.dp(this@SettingsActivity, 6), 0, 0) })
        val mode = ThemeManager.mode(this)
        screen.addView(Lcd.keyRow(this, p, ThemeManager.modes.mapIndexed { i, m ->
            val label = t(m)
            if (i == mode) "[$label]" else label
        }, 15f) { key ->
            val idx = ThemeManager.modes.indexOfFirst { t(it) == key.trim('[', ']') }
            if (idx >= 0) ThemeManager.saveMode(this, idx)
            render()
        })
        val c = ThemeManager.contrast(this)
        screen.addView(Lcd.row(this, p, t("Contrast"), "$c"))
        screen.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Lcd.key(this@SettingsActivity, p, "-") { ThemeManager.saveContrast(this@SettingsActivity, c - 1); render() })
            addView(Lcd.text(this@SettingsActivity, "#".repeat(c * 2).padEnd(10, '.'), 22f, p.fg).apply { centered = true },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Lcd.key(this@SettingsActivity, p, "+") { ThemeManager.saveContrast(this@SettingsActivity, c + 1); render() })
        })
        val hide = ThemeManager.hideBar(this)
        screen.addView(Lcd.row(this, p, t("Hide the notification bar"), if (hide) t("ON") else t("OFF")) {
            ThemeManager.saveHideBar(this, !hide); render()
        })
        screen.addView(Lcd.row(this, p, t("Key sounds"), if (Sounds.on(this)) t("ON") else t("OFF")) {
            val next = !Sounds.on(this)
            Sounds.setOn(this, next)
            if (next) Sounds.toggle(this, true)
            render()
        })
        if (Sounds.on(this)) {
            screen.addView(Lcd.row(this, p, t("Sound level"), t(Sounds.levelName(this)) + " >") {
                val next = (Sounds.levelIndex(this) + 1) % Sounds.levels.size
                Sounds.setLevel(this, next)
                Sounds.key(this)
                render()
            })
        }
        screen.addView(Lcd.keyRow(this, p, listOf(t("Chime"), t("Focus")), 14f) { label ->
            val res = when (label) {
                t("Focus") -> R.raw.liliput_focus_done
                else -> R.raw.liliput_soft_chime
            }
            Sounds.preview(this, res)
        })
        add(screen)

        val lock = Lcd.box(this, p, t("Lock screen"))
        val wallpapers = Wallpapers.names(this)
        val wallpaperName = wallpapers[wallpaper % wallpapers.size]
        lock.addView(Lcd.row(this, p, t("Wallpaper"), t(wallpaperName) + " >") {
            wallpaper = (wallpaper + 1) % wallpapers.size; render()
        })
        val art = Wallpapers.art(this, wallpaperName, p)
        lock.addView(ImageView(this).apply {
            setImageDrawable(BitmapDrawable(resources, art).apply { isFilterBitmap = false })
            background = Lcd.border(this@SettingsActivity, p)
            contentDescription = t("Wallpaper preview")
        }, LinearLayout.LayoutParams(Lcd.dp(this, 90), Lcd.dp(this, 90) * art.height / art.width).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = Lcd.dp(this@SettingsActivity, 4)
        })
        lock.addView(Lcd.keyRow(this, p, listOf(t("Set lock screen"), t("Lock + home")), 15f) { key ->
            Toast.makeText(this, t("Setting wallpaper…"), Toast.LENGTH_SHORT).show()
            Wallpapers.apply(this, wallpaperName, p, key == t("Lock + home")) { r ->
                Toast.makeText(this, if (r.isSuccess) t("Wallpaper set") else t("Could not set wallpaper"), Toast.LENGTH_SHORT).show()
            }
        })
        add(lock)

        val pins = ThemeManager.pins(this).size
        val home = Lcd.box(this, p, t("Home"))
        val homeRight = if (pins == 0) t("first {0}", ThemeManager.DEFAULT_HOME) else t("{0} apps", pins)
        home.addView(Lcd.row(this, p, t("Pages and apps"), t("{0} pages", ThemeManager.pages(this).size) + ", " + homeRight + " >") {
            startActivity(Intent(this, HomeAppsActivity::class.java))
        })
        home.addView(Lcd.row(this, p, t("Add all Liliput apps"), "${MiniApps.all.size} >") {
            val added = ThemeManager.pinAll(this, MiniApps.packages())
            Toast.makeText(this, if (added > 0) t("Added {0} to Home", added) else t("Already on Home, or Home is full"), Toast.LENGTH_SHORT).show()
            render()
        })
        home.addView(Lcd.row(this, p, t("Focus"), t("{0} with code", Focus.guarded(this).size) + " >") {
            startActivity(Intent(this, FocusAppsActivity::class.java))
        })
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val lock = RatioPrefs.doubleTapLock(this)
            home.addView(Lcd.row(this, p, t("Double tap turns the screen off"), if (lock) t("ON") else t("OFF")) {
                RatioPrefs.setDoubleTapLock(this, !lock); render()
                if (!lock && !FocusWatchService.enabled(this)) FocusWatchService.askForLock(this)
            })
        }
        home.addView(Lcd.row(this, p, t("Weather city"), (Weather.city(this) ?: t("not set")) + " >") { askCity() })
        home.addView(Lcd.row(this, p, t("Temperature"), "°" + Weather.unit(this) + " >") {
            Weather.setFahrenheit(this, !Weather.fahrenheit(this)); render()
        })
        add(home)

        val phone = Lcd.box(this, p, t("Your phone"))
        phone.addView(Lcd.row(this, p, t("Home app"), t("Change >")) {
            try {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (e: Exception) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), t("Choose launcher")))
            }
        })
        phone.addView(Lcd.row(this, p, t("Wellbeing & Detox"), ">") { startActivity(Intent(this, WellbeingActivity::class.java)) })
        phone.addView(Lcd.row(this, p, t("Permissions"), ">") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
        })
        phone.addView(Lcd.row(this, p, t("System settings"), ">") { startActivity(Intent(Settings.ACTION_SETTINGS)) })
        add(phone)

        val identity = Lcd.box(this, p, t("Identity"))
        identity.addView(Lcd.row(this, p, t("Freenet number"), (MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: t("none")) + " >") {
            startActivity(Intent(this, IdentityActivity::class.java))
        })
        add(identity)

        val backup = Lcd.box(this, p, t("Backup"))
        backup.addView(Lcd.row(this, p, t("Export data"), ">") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, Backup.fileName()), REQ_EXPORT)
        })
        backup.addView(Lcd.row(this, p, t("Import data"), ">") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"), REQ_IMPORT)
        })
        backup.addView(Lcd.text(this, t("Settings, Home, mini-app data and presets in one file. " +
            "It is not encrypted: keep it somewhere private."), 13f, p.dim))
        add(backup)

        add(NativeApps.buildBox(this, p))

        val about = Lcd.box(this, p, t("About"))
        about.addView(Lcd.brandBadge(this, p, "v${BuildConfig.VERSION_NAME}"))
        about.addView(Lcd.row(this, p, t("Check for updates"), (updateStatus ?: "") + " >") { if (updateStatus == null) checkUpdate() })
        about.addView(Lcd.row(this, p, t("Welcome guide"), ">") { startActivity(Intent(this, WelcomeActivity::class.java)) })
        listOf(t("Source code") to "https://github.com/scobru/liliput",
            t("About me") to "https://scobru.github.io/",
            t("Buy me a coffee") to "https://buymeacoffee.com/scobru").forEach { (label, url) ->
            about.addView(Lcd.row(this, p, label, ">") {
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                catch (e: android.content.ActivityNotFoundException) { Toast.makeText(this, url, Toast.LENGTH_LONG).show() }
            })
        }
        about.addView(Lcd.text(this, t("Liliput is free and open source. Donations keep it going."), 13f, p.dim))
        add(about)
    }

    /** GitHub's latest release: up to date, or download and hand it to Android's installer after a confirm. */
    private fun checkUpdate() {
        updateStatus = t("checking…"); render()
        Updater.check { r ->
            if (isDestroyed) return@check
            updateStatus = null
            r.onFailure { toast(t("Could not check for updates: {0}", it.message)) }.onSuccess { rel ->
                if (rel == null) toast(t("Liliput is up to date (v{0})", BuildConfig.VERSION_NAME.removePrefix("v")))
                else AlertDialog.Builder(this)
                    .setMessage(t("Update to {0}? It downloads about {1} MB from GitHub.", rel.tag, maxOf(1L, rel.size / 1_048_576)))
                    .setPositiveButton(t("Update")) { _, _ -> install(rel) }
                    .setNegativeButton(t("Cancel"), null).show()
            }
            render()
        }
    }

    private fun install(rel: Updater.Release) {
        if (!Updater.canInstall(this)) return toast(t("Allow Liliput to install apps, then try again"))
        updateStatus = t("downloading…"); render()
        Updater.install(this, rel) { res ->
            if (isDestroyed) return@install
            updateStatus = null
            res.onFailure { toast(t("Update failed: {0}", it.message)) }
            render()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    @Deprecated("Activity result API needs AndroidX; the platform callback is enough here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_EXPORT -> Net.async({ Backup.export(this, uri) }) { r ->
                Toast.makeText(this, if (r.isSuccess) t("Exported") else t("Export failed: {0}", r.exceptionOrNull()?.message), Toast.LENGTH_LONG).show()
            }
            REQ_IMPORT -> AlertDialog.Builder(this)
                .setMessage(t("Replace Liliput's settings and data with this backup?"))
                .setPositiveButton(t("Import")) { _, _ ->
                    Net.async({ Backup.import(this, uri) }) { r ->
                        Toast.makeText(this, if (r.isSuccess) t("Imported") else t("Import failed: {0}", r.exceptionOrNull()?.message),
                            Toast.LENGTH_LONG).show()
                        render()
                    }
                }
                .setNegativeButton(t("Cancel"), null).show()
        }
    }

    companion object {
        private const val REQ_EXPORT = 41
        private const val REQ_IMPORT = 42
    }

    private fun askLanguage() {
        val opts = I18n.options(this)
        val cur = I18n.preference(this)
        val checked = opts.indexOfFirst { it.first == cur }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(t("Language"))
            .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), checked) { d, i ->
                I18n.setPreference(this, opts[i].first)
                d.dismiss()
                render()
            }
            .setNegativeButton(t("Cancel"), null)
            .show()
    }

    private fun askCity() {
        val field = Lcd.input(this, ThemeManager.themes[7], t("City, e.g. Milan")) // Paper: readable on the default dialog
        AlertDialog.Builder(this)
            .setTitle(t("Weather city"))
            .setView(field)
            .setPositiveButton(t("Save")) { _, _ ->
                val name = field.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                Weather.setCity(this, name) { r ->
                    Toast.makeText(this, r.getOrNull()?.let { t("Weather for {0}", it) } ?: t("City not found or offline"), Toast.LENGTH_SHORT).show()
                    render()
                }
            }
            .setNeutralButton(t("Remove")) { _, _ -> Weather.clearCity(this); render() }
            .setNegativeButton(t("Cancel"), null)
            .show()
    }
}

/** Toggle visibility and reorder sections on Ratio Modern Home (Root). */
class RootWidgetsActivity : LcdScreen() {
    override val screenTitle = "Root widgets"

    override fun build() {
        add(Lcd.text(this, t("Tap to show or hide. Use ^ / v to reorder sections on Modern Home."), 13f, p.dim))
        val order = RatioPrefs.rootOrder(this)
        val box = Lcd.box(this, p, t("Sections"))
        order.forEachIndexed { idx, key ->
            val visible = RatioPrefs.isSectionVisible(this, key)
            val row = Lcd.row(this, p, (if (visible) "[x] " else "[ ] ") + t(RatioPrefs.sectionLabel(key)), "") {
                RatioPrefs.setSectionVisible(this, key, !visible); render()
            }
            listOf("^" to -1, "v" to 1).forEach { (arrow, delta) ->
                row.addView(Lcd.key(this, p, arrow, 15f) {
                    val j = idx + delta
                    if (j in order.indices) {
                        val next = order.toMutableList()
                        val tmp = next[idx]; next[idx] = next[j]; next[j] = tmp
                        RatioPrefs.setRootOrder(this, next)
                        render()
                    }
                }, LinearLayout.LayoutParams(Lcd.dp(this, 38), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = Lcd.dp(this@RootWidgetsActivity, 4)
                })
            }
            box.addView(row)
        }
        add(box)
    }
}
