package com.cecilko.snowspeed

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Home screen widget: all-time top speed, today's top, and a start/stop button. */
class SpeedWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(context))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_STOP) {
            SpeedService.stop(context)
            refresh(context)
        } else {
            super.onReceive(context, intent)
        }
    }

    companion object {
        private const val ACTION_STOP = "com.cecilko.snowspeed.STOP"

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SpeedWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context))
        }

        fun stopIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, SpeedWidget::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )

        private fun views(context: Context): RemoteViews {
            val store = SpeedStore(context)
            val running = SpeedService.isRunning
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            // Starting goes through the app so it can ask for location permission if needed.
            val start = PendingIntent.getActivity(
                context, 1,
                Intent(context, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_START)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE
            )
            val now = SpeedService.currentSpeed()
            val detail = if (now != null) {
                context.getString(R.string.widget_now, store.whole(now))
            } else {
                context.getString(R.string.widget_today, store.precise(store.today))
            }
            return RemoteViews(context.packageName, R.layout.widget_speed).apply {
                setTextViewText(R.id.widget_best, store.precise(store.best))
                setTextViewText(R.id.widget_unit, store.unit)
                setTextViewText(R.id.widget_detail, detail)
                setTextViewText(R.id.widget_button, context.getString(if (running) R.string.stop else R.string.start))
                setInt(
                    R.id.widget_button, "setBackgroundResource",
                    if (running) R.drawable.button_stop else R.drawable.button_start
                )
                setOnClickPendingIntent(R.id.widget_button, if (running) stopIntent(context) else start)
                setOnClickPendingIntent(R.id.widget_root, open)
            }
        }
    }
}
