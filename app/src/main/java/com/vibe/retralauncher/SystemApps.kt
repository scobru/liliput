package com.vibe.retralauncher

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.text.format.DateFormat
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Calls and texts go through the system: Liliput only picks the number. */
object Calls {
    /** Calls right away with CALL_PHONE; without it opens the system dialer on the number and asks for next time. */
    fun call(activity: Activity, number: String) {
        if (number.isBlank()) return
        val uri = Uri.fromParts("tel", number, null)
        if (activity.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
            open(activity, Intent(Intent.ACTION_CALL, uri))
        } else {
            open(activity, Intent(Intent.ACTION_DIAL, uri))
            activity.requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 7)
        }
    }

    fun text(activity: Activity, number: String) = open(activity, Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)))

    fun open(activity: Activity, intent: Intent) {
        runCatching { activity.startActivity(intent) }
            .onFailure { Toast.makeText(activity, activity.t("No app for this"), Toast.LENGTH_SHORT).show() }
    }

    fun allowed(context: Context, permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun time(context: Context, date: Date): String =
        if (DateFormat.is24HourFormat(context)) SimpleDateFormat("HH:mm", I18n.locale(context)).format(date)
        else SimpleDateFormat("h:mma", Locale.US).format(date).lowercase().dropLast(1)
}

/**
 * The phone's own apps where Liliput once had a mini app (Phone, Contacts, Clock, Timer, Calculator, Gallery, Music):
 * opening them, and swapping the retired mini apps on Home and in the dock for them, once.
 */
object SystemApps {
    fun alarms(c: Context) = open(c, Intent(AlarmClock.ACTION_SHOW_ALARMS))

    fun timers(c: Context) = open(c, Intent(if (Build.VERSION.SDK_INT >= 26) AlarmClock.ACTION_SHOW_TIMERS else AlarmClock.ACTION_SHOW_ALARMS))

    private fun open(c: Context, intent: Intent) {
        runCatching { c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Toast.makeText(c, c.t("No app for this"), Toast.LENGTH_SHORT).show() }
    }

    /** The package of the phone's app that takes over the retired mini app [key], or null (Torch, Converter, Currency, Paint, Melody). */
    private fun replacement(c: Context, key: String): String? {
        when (key) { // merged into another mini app
            "liliput.insights" -> return "liliput.wellbeing"
            "liliput.days" -> return "liliput.calendar"
        }
        fun main(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)
        val intent = when (key) {
            "liliput.phone" -> Intent(Intent.ACTION_DIAL)
            "liliput.contacts" -> main(Intent.CATEGORY_APP_CONTACTS)
            "liliput.clock", "liliput.timer" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            "liliput.calculator" -> main(Intent.CATEGORY_APP_CALCULATOR)
            "liliput.gallery" -> main(Intent.CATEGORY_APP_GALLERY)
            "liliput.music" -> main(Intent.CATEGORY_APP_MUSIC)
            else -> return null
        }
        val pkg = runCatching { c.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }.getOrNull()
        return pkg?.takeIf { it != "android" && it != c.packageName } // "android": no default yet, only the chooser
    }

    /** Once per install and per batch of retired apps (v3: Liliput Run, Insights, Notifications, Days): Home and the dock lose the retired mini apps, the phone's own apps take their place. */
    fun migrate(c: Context) {
        val prefs = c.getSharedPreferences("system_apps", Context.MODE_PRIVATE)
        if (prefs.getBoolean("retired_v3", false)) return
        val swap = { k: String -> replacement(c, k) }
        val home = ThemeManager.home(c)
        if (HomeMath.apps(home).any { it in RetiredMath.KEYS }) {
            ThemeManager.saveHome(c, home.zip(RetiredMath.swap(home.map { it.apps }, swap)) { item, apps -> item.copy(apps = apps) })
        }
        val dock = RatioPrefs.dockPackages(c)
        if (dock.any { it in RetiredMath.KEYS }) RatioPrefs.saveDockPackages(c, RetiredMath.swap(listOf(dock), swap).first())
        prefs.edit().putBoolean("retired_v3", true).apply()
    }
}
