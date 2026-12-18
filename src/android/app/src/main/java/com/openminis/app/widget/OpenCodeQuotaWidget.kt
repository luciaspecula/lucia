package com.openminis.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.openminis.app.MainActivity
import com.openminis.app.R
import com.openminis.app.data.OpenCodeUsage
import com.openminis.app.data.OpenCodeUsageClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * [T-widget-opencode-quota] Home-screen widget: OpenCode Go quota windows
 * (5-hour / week / month percentages) from the same usage endpoint the app
 * already reads ([OpenCodeUsageClient], key `OPENCODE_GO_KEY`).
 *
 * Refresh: system `updatePeriodMillis` (30 min — the platform minimum), plus
 * once when the widget is added (onEnabled). Tapping the widget opens the app.
 * Never crashes on a failed/absent key: shows the unavailable line instead.
 */
class OpenCodeQuotaWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val app = context.applicationContext
        scope.launch { publish(app, appWidgetIds) }
    }

    override fun onEnabled(context: Context) {
        val app = context.applicationContext
        val ids = AppWidgetManager.getInstance(app)
            .getAppWidgetIds(ComponentName(app, OpenCodeQuotaWidget::class.java))
        scope.launch { publish(app, ids) }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private const val OK_COLOR = 0xFFFFFFFF.toInt()
        private const val WARN_COLOR = 0xFFFF6B6B.toInt()

        private val ROWS = listOf(
            Triple(R.id.widget_rolling_bar, R.id.widget_rolling_percent, 0),
            Triple(R.id.widget_weekly_bar, R.id.widget_weekly_percent, 1),
            Triple(R.id.widget_monthly_bar, R.id.widget_monthly_percent, 2),
        )

        private suspend fun publish(context: Context, ids: IntArray) {
            val usage = runCatching { OpenCodeUsageClient.fetch(context) }.getOrNull()
            val manager = AppWidgetManager.getInstance(context)
            for (id in ids) {
                runCatching { manager.updateAppWidget(id, buildViews(context, usage)) }
            }
        }

        private fun buildViews(context: Context, usage: OpenCodeUsage?): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_opencode_quota)

            val launch = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pending = PendingIntent.getActivity(
                context,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_root, pending)

            if (usage == null) {
                for ((barId, pctId, _) in ROWS) {
                    views.setProgressBar(barId, 100, 0, false)
                    views.setTextViewText(pctId, "—")
                }
                views.setViewVisibility(R.id.widget_status, View.VISIBLE)
                views.setTextViewText(
                    R.id.widget_status,
                    context.getString(R.string.widget_opencode_unavailable),
                )
                return views
            }

            views.setViewVisibility(R.id.widget_status, View.GONE)
            val windows = listOf(usage.rolling, usage.weekly, usage.monthly)
            for ((barId, pctId, index) in ROWS) {
                val window = windows[index]
                views.setProgressBar(barId, 100, window.percent.coerceIn(0, 100), false)
                views.setTextViewText(pctId, "${window.percent}%")
                views.setTextColor(pctId, if (window.isWarning) WARN_COLOR else OK_COLOR)
            }
            return views
        }
    }
}
