package com.vibe.retralauncher

import android.content.Context
import android.content.Intent

data class AppInfo(
    val label: String,
    val launch: Intent,
    val pkg: String
)

object AppLoader {
    fun load(context: Context): List<AppInfo> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0)
            .mapNotNull { resolveInfo ->
                val launch = pm.getLaunchIntentForPackage(resolveInfo.activityInfo.packageName)
                    ?: return@mapNotNull null
                AppInfo(
                    label = resolveInfo.loadLabel(pm).toString(),
                    launch = launch,
                    pkg = resolveInfo.activityInfo.packageName
                )
            }
            .plus(MiniApps.infos(context))
            .plus(Shortcuts.infos(context))
            .plus(WebApps.infos(context))
            .sortedBy { it.label.lowercase() }
    }
}
