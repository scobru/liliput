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

    override fun build() {
        val screen = Lcd.box(this, p, "Screen")
        val style = if (ThemeManager.modern(this)) 1 else 0
        screen.addView(Lcd.text(this, "Style", 17f, p.fg))
        screen.addView(Lcd.keyRow(this, p, ThemeManager.styles.mapIndexed { i, m -> if (i == style) "[$m]" else m }, 15f) { key ->
            ThemeManager.saveStyle(this, ThemeManager.styles.indexOf(key.trim('[', ']'))); render()
        })
        if (style == 1) {
            val themed = ThemeManager.themedIcons(this)
            screen.addView(Lcd.row(this, p, "App icons", (if (themed) "One color" else "Colored") + " >") {
                ThemeManager.saveThemedIcons(this, !themed); render()
            })
            screen.addView(Lcd.row(this, p, "Clock style", RatioClockPrefs.style(this).displayName + " >") {
                startActivity(Intent(this, ClockPickerActivity::class.java))
            })
            screen.addView(Lcd.row(this, p, "Root widgets", "Order & visibility >") {
                startActivity(Intent(this, RootWidgetsActivity::class.java))
            })
            screen.addView(Lcd.row(this, p, "Tile columns", "${RatioPrefs.tilesColumns(this)} >") {
                val opts = listOf("3 columns" to 3, "4 columns" to 4, "5 columns" to 5)
                AlertDialog.Builder(this).setTitle("Tile columns")
                    .setItems(opts.map { it.first }.toTypedArray()) { _, i ->
                        RatioPrefs.setTilesColumns(this, opts[i].second); render()
                    }.show()
            })
            val hiddenCount = RatioPrefs.hiddenApps(this).size
            screen.addView(Lcd.row(this, p, "Hidden apps", "$hiddenCount >") {
                val hidden = RatioPrefs.hiddenApps(this).sorted()
                if (hidden.isEmpty()) {
                    Toast.makeText(this, "No hidden apps", Toast.LENGTH_SHORT).show()
                } else {
                    AlertDialog.Builder(this).setTitle("Tap to unhide")
                        .setItems(hidden.toTypedArray()) { _, i ->
                            RatioPrefs.unhideApp(this, hidden[i]); render()
                        }.show()
                }
            })
        }
        screen.addView(Lcd.row(this, p, "Theme", ThemeManager.themes[ThemeManager.themeIndex(this)].name + " >") {
            val names = ThemeManager.themes.map { it.name }.toTypedArray()
            AlertDialog.Builder(this).setSingleChoiceItems(names, ThemeManager.themeIndex(this)) { d, i ->
                ThemeManager.saveTheme(this, i); d.dismiss(); render()
            }.show()
        })
        screen.addView(Lcd.text(this, "Colors", 17f, p.fg).apply { setPadding(0, Lcd.dp(this@SettingsActivity, 6), 0, 0) })
        val mode = ThemeManager.mode(this)
        screen.addView(Lcd.keyRow(this, p, ThemeManager.modes.mapIndexed { i, m -> if (i == mode) "[$m]" else m }, 15f) { key ->
            ThemeManager.saveMode(this, ThemeManager.modes.indexOf(key.trim('[', ']'))); render()
        })
        val c = ThemeManager.contrast(this)
        screen.addView(Lcd.row(this, p, "Contrast", "$c"))
        screen.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Lcd.key(this@SettingsActivity, p, "-") { ThemeManager.saveContrast(this@SettingsActivity, c - 1); render() })
            addView(Lcd.text(this@SettingsActivity, "#".repeat(c * 2).padEnd(10, '.'), 22f, p.fg).apply { centered = true },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Lcd.key(this@SettingsActivity, p, "+") { ThemeManager.saveContrast(this@SettingsActivity, c + 1); render() })
        })
        val hide = ThemeManager.hideBar(this)
        screen.addView(Lcd.row(this, p, "Hide the notification bar", if (hide) "ON" else "OFF") {
            ThemeManager.saveHideBar(this, !hide); render()
        })
        screen.addView(Lcd.row(this, p, "Key sounds", if (Sounds.on(this)) "ON" else "OFF") {
            val next = !Sounds.on(this)
            Sounds.setOn(this, next)
            if (next) Sounds.toggle(this, true)
            render()
        })
        if (Sounds.on(this)) {
            screen.addView(Lcd.row(this, p, "Sound level", Sounds.levelName(this) + " >") {
                val next = (Sounds.levelIndex(this) + 1) % Sounds.levels.size
                Sounds.setLevel(this, next)
                Sounds.key(this)
                render()
            })
        }
        screen.addView(Lcd.keyRow(this, p, listOf("Chime", "Focus", "Timer"), 14f) { label ->
            val res = when (label) {
                "Focus" -> R.raw.liliput_focus_done
                "Timer" -> R.raw.liliput_timer_bell
                else -> R.raw.liliput_soft_chime
            }
            Sounds.preview(this, res)
        })
        add(screen)

        val lock = Lcd.box(this, p, "Lock screen")
        lock.addView(Lcd.row(this, p, "Wallpaper", Wallpapers.names[wallpaper] + " >") {
            wallpaper = (wallpaper + 1) % Wallpapers.names.size; render()
        })
        val art = Wallpapers.art(this, Wallpapers.names[wallpaper], p)
        lock.addView(ImageView(this).apply {
            setImageDrawable(BitmapDrawable(resources, art).apply { isFilterBitmap = false })
            background = Lcd.border(this@SettingsActivity, p)
            contentDescription = "Wallpaper preview"
        }, LinearLayout.LayoutParams(Lcd.dp(this, 90), Lcd.dp(this, 90) * art.height / art.width).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = Lcd.dp(this@SettingsActivity, 4)
        })
        lock.addView(Lcd.keyRow(this, p, listOf("Set lock screen", "Lock + home"), 15f) { key ->
            Toast.makeText(this, "Setting wallpaper…", Toast.LENGTH_SHORT).show()
            Wallpapers.apply(this, Wallpapers.names[wallpaper], p, key == "Lock + home") { r ->
                Toast.makeText(this, if (r.isSuccess) "Wallpaper set" else "Could not set wallpaper", Toast.LENGTH_SHORT).show()
            }
        })
        add(lock)

        val pins = ThemeManager.pins(this).size
        val home = Lcd.box(this, p, "Home")
        home.addView(Lcd.row(this, p, "Pages and apps", "${ThemeManager.pages(this).size} pages, " + (if (pins == 0) "first ${ThemeManager.DEFAULT_HOME}" else "$pins apps") + " >") {
            startActivity(Intent(this, HomeAppsActivity::class.java))
        })
        home.addView(Lcd.row(this, p, "Add all Liliput apps", "${MiniApps.all.size} >") {
            val added = ThemeManager.pinAll(this, MiniApps.packages())
            Toast.makeText(this, if (added > 0) "Added $added to Home" else "Already on Home, or Home is full", Toast.LENGTH_SHORT).show()
            render()
        })
        home.addView(Lcd.row(this, p, "Focus", "${Focus.guarded(this).size} with code >") {
            startActivity(Intent(this, FocusAppsActivity::class.java))
        })
        home.addView(Lcd.row(this, p, "Weather city", (Weather.city(this) ?: "not set") + " >") { askCity() })
        home.addView(Lcd.row(this, p, "Temperature", "°" + Weather.unit(this) + " >") {
            Weather.setFahrenheit(this, !Weather.fahrenheit(this)); render()
        })
        add(home)

        val phone = Lcd.box(this, p, "Your phone")
        phone.addView(Lcd.row(this, p, "Home app", "Change >") {
            try {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (e: Exception) {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), "Choose launcher"))
            }
        })
        phone.addView(Lcd.row(this, p, "Insights", ">") { startActivity(Intent(this, InsightsActivity::class.java)) })
        phone.addView(Lcd.row(this, p, "Wellbeing & Detox", ">") { startActivity(Intent(this, WellbeingActivity::class.java)) })
        phone.addView(Lcd.row(this, p, "Permissions", ">") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
        })
        phone.addView(Lcd.row(this, p, "System settings", ">") { startActivity(Intent(Settings.ACTION_SETTINGS)) })
        add(phone)

        val identity = Lcd.box(this, p, "Identity")
        identity.addView(Lcd.row(this, p, "Freenet number", (MessagesKey.number(this)?.let { RadicaMath.short(it) } ?: "none") + " >") {
            startActivity(Intent(this, IdentityActivity::class.java))
        })
        add(identity)

        val backup = Lcd.box(this, p, "Backup")
        backup.addView(Lcd.row(this, p, "Export data", ">") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, Backup.fileName()), REQ_EXPORT)
        })
        backup.addView(Lcd.row(this, p, "Import data", ">") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"), REQ_IMPORT)
        })
        backup.addView(Lcd.text(this, "Settings, Home, mini-app data, alarms and presets in one file. " +
            "It is not encrypted: keep it somewhere private.", 13f, p.dim))
        add(backup)

        val about = Lcd.box(this, p, "About")
        about.addView(Lcd.brandBadge(this, p, "v${BuildConfig.VERSION_NAME}"))
        about.addView(Lcd.row(this, p, "Welcome guide", ">") { startActivity(Intent(this, WelcomeActivity::class.java)) })
        listOf("Source code" to "https://github.com/scobru/liliput",
            "About me" to "https://scobru.github.io/",
            "Buy me a coffee" to "https://buymeacoffee.com/scobru").forEach { (label, url) ->
            about.addView(Lcd.row(this, p, label, ">") {
                try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                catch (e: android.content.ActivityNotFoundException) { Toast.makeText(this, url, Toast.LENGTH_LONG).show() }
            })
        }
        about.addView(Lcd.text(this, "Liliput is free and open source. Donations keep it going.", 13f, p.dim))
        add(about)
    }

    @Deprecated("Activity result API needs AndroidX; the platform callback is enough here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_EXPORT -> Net.async({ Backup.export(this, uri) }) { r ->
                Toast.makeText(this, if (r.isSuccess) "Exported" else "Export failed: ${r.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
            }
            REQ_IMPORT -> AlertDialog.Builder(this)
                .setMessage("Replace Liliput's settings and data with this backup?")
                .setPositiveButton("Import") { _, _ ->
                    Net.async({ Backup.import(this, uri) }) { r ->
                        Toast.makeText(this, if (r.isSuccess) "Imported" else "Import failed: ${r.exceptionOrNull()?.message}",
                            Toast.LENGTH_LONG).show()
                        render()
                    }
                }
                .setNegativeButton("Cancel", null).show()
        }
    }

    companion object {
        private const val REQ_EXPORT = 41
        private const val REQ_IMPORT = 42
    }

    private fun askCity() {
        val field = Lcd.input(this, ThemeManager.themes[7], "City, e.g. Milan") // Paper: readable on the default dialog
        AlertDialog.Builder(this)
            .setTitle("Weather city")
            .setView(field)
            .setPositiveButton("Save") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                Weather.setCity(this, name) { r ->
                    Toast.makeText(this, r.getOrNull()?.let { "Weather for $it" } ?: "City not found or offline", Toast.LENGTH_SHORT).show()
                    render()
                }
            }
            .setNeutralButton("Remove") { _, _ -> Weather.clearCity(this); render() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

/** Toggle visibility and reorder sections on Ratio Modern Home (Root). */
class RootWidgetsActivity : LcdScreen() {
    override val screenTitle = "Root widgets"

    override fun build() {
        add(Lcd.text(this, "Tap to show or hide. Use ^ / v to reorder sections on Modern Home.", 13f, p.dim))
        val order = RatioPrefs.rootOrder(this)
        val box = Lcd.box(this, p, "Sections")
        order.forEachIndexed { idx, key ->
            val visible = RatioPrefs.isSectionVisible(this, key)
            val row = Lcd.row(this, p, (if (visible) "[x] " else "[ ] ") + RatioPrefs.sectionLabel(key), "") {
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
