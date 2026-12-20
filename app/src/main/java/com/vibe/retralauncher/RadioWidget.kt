package com.vibe.retralauncher

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

/** Home-screen widget showing the Radio station and track currently playing. */
class RadioWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences("radio", Context.MODE_PRIVATE)
        val station = RadioService.playing ?: prefs.getString("playing", null)
        val track = if (RadioService.playing != null) RadioService.track else prefs.getString("track", null)

        val openPending = PendingIntent.getActivity(
            context,
            0,
            Intent(context, RadioActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPending = PendingIntent.getService(
            context,
            1,
            Intent(context, RadioService::class.java).setAction(RadioService.STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        appWidgetIds.forEach { appWidgetId ->
            val views = RemoteViews(context.packageName, R.layout.widget_radio)
            views.setTextViewText(R.id.station_text, station ?: context.t("Radio"))
            views.setTextViewText(R.id.track_text, track ?: if (station != null) context.t("Radio") else context.t("Nothing"))
            views.setTextViewText(R.id.stop_btn, context.t("Stop"))
            views.setViewVisibility(R.id.stop_btn, if (station != null) View.VISIBLE else View.GONE)
            views.setOnClickPendingIntent(R.id.widget_root, openPending)
            views.setOnClickPendingIntent(R.id.stop_btn, stopPending)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    companion object {
        fun updateAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(context, RadioWidget::class.java))
            if (ids.isEmpty()) return
            RadioWidget().onUpdate(context, mgr, ids)
        }
    }
}
