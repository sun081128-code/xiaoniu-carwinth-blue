package com.example.carwithin

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import java.util.Date

class CarLifeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, views(context, null))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == EXPIRE) display(context, null)
        else super.onReceive(context, intent)
    }

    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(expiry(context))
    }

    companion object {
        internal const val FROM_WIDGET = "com.example.carwithin.extra.WIDGET"
        private const val EXPIRE = "com.example.carwithin.widget.EXPIRE"
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        private fun expiry(context: Context) = PendingIntent.getBroadcast(context, 0,
            Intent(context, CarLifeWidget::class.java).setAction(EXPIRE), FLAGS)

        private fun views(context: Context, picture: Bitmap?): RemoteViews {
            val launch = Intent(context, CarLifeShortcutActivity::class.java)
                .setAction(CarLifeShortcut.START.id)
                .putExtra(FROM_WIDGET, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            return RemoteViews(context.packageName, R.layout.carlife_widget).apply {
                setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0, launch, FLAGS))
                setViewVisibility(R.id.widget_logo, if (picture == null) View.VISIBLE else View.GONE)
                setViewVisibility(R.id.widget_picture, if (picture != null) View.VISIBLE else View.GONE)
                setImageViewBitmap(R.id.widget_picture, picture)
                val time = DateFormat.getTimeFormat(context).format(Date())
                setTextViewText(R.id.widget_action, if (picture == null) "▶  启动本机 CarLife" else "最近 $time  ·  打开 ↗")
            }
        }

        // Only the launcher receives the downsized surface. Never persist frames in app storage.
        internal fun display(context: Context, picture: Bitmap?) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, CarLifeWidget::class.java))
            if (ids.isEmpty()) return
            val alarms = context.getSystemService(AlarmManager::class.java)
            if (picture == null) alarms?.cancel(expiry(context))
            else alarms?.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 300_000, expiry(context))
            runCatching { manager.updateAppWidget(ids, views(context, picture)) }
                .onFailure { if (picture != null) manager.updateAppWidget(ids, views(context, null)) }
        }
    }
}
