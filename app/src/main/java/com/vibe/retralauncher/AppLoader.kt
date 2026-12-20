package com.vibe.retralauncher

import android.content.Context
import android.content.Intent

data class AppInfo(
    val label: String,
    val launch: Intent,
    val pkg: String,
    val systemCategory: Int = -1
)

object AppLoader {
    @Volatile private var cached: List<AppInfo>? = null
    @Volatile private var cachedLang: String? = null

    fun peek(context: Context): List<AppInfo>? =
        if (cachedLang == I18n.activeCode(context)) cached else null

    fun invalidate() {
        cached = null
        cachedLang = null
    }

    fun load(context: Context): List<AppInfo> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val loaded = pm.queryIntentActivities(main, 0)
            .mapNotNull { resolveInfo ->
                val launch = pm.getLaunchIntentForPackage(resolveInfo.activityInfo.packageName)
                    ?: return@mapNotNull null
                val sysCat = if (android.os.Build.VERSION.SDK_INT >= 26) {
                    resolveInfo.activityInfo.applicationInfo?.category ?: -1
                } else -1
                AppInfo(
                    label = resolveInfo.loadLabel(pm).toString(),
                    launch = launch,
                    pkg = resolveInfo.activityInfo.packageName,
                    systemCategory = sysCat
                )
            }
            .plus(MiniApps.infos(context))
            .plus(Shortcuts.infos(context))
            .plus(WebApps.infos(context))
            .sortedBy { it.label.lowercase() }
        cached = loaded
        cachedLang = I18n.activeCode(context)
        return loaded
    }
}
