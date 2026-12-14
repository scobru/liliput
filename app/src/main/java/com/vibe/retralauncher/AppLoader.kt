package com.vibe.retralauncher

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable

data class AppInfo(
    val label: String,
    val icon: Drawable,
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
                    icon = resolveInfo.loadIcon(pm),
                    launch = launch,
                    pkg = resolveInfo.activityInfo.packageName
                )
            }
            .sortedBy { it.label.lowercase() }
    }
}
