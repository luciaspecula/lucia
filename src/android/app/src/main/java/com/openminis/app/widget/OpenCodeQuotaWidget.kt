package com.openminis.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import com.openminis.app.MainActivity
import com.openminis.app.R
import com.openminis.app.data.OpenCodeUsageClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * [T-widget-opencode-quota] 1×1 home-screen widget: Go quota (three vertical
 * stripes behind two centred numbers — hours to access and remaining percent)
 * drawn into one bitmap via [OpenCodeWidgetRenderer].
 *
 * Data: the app's own usage endpoint ([OpenCodeUsageClient], key
 * `OPENCODE_GO_KEY`). Refresh: system `updatePeriodMillis` (30 min, the
 * platform minimum), on add, and on resize. Tapping opens the app. Never
 * throws on a failed/absent key: shows the "—" state instead.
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

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        val app = context.applicationContext
        scope.launch { publish(app, intArrayOf(appWidgetId)) }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private const val FALLBACK_SIZE_DP = 56f

        private suspend fun publish(context: Context, ids: IntArray) {
            val usage = runCatching { OpenCodeUsageClient.fetch(context) }.getOrNull()
            val manager = AppWidgetManager.getInstance(context)
            val density = context.resources.displayMetrics.density
            val now = System.currentTimeMillis()
            for (id in ids) {
                runCatching {
                    val options = manager.getAppWidgetOptions(id)
                    val widthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
                    val heightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
                    val wDp = if (widthDp > 0) widthDp.toFloat() else FALLBACK_SIZE_DP
                    val hDp = if (heightDp > 0) heightDp.toFloat() else FALLBACK_SIZE_DP
                    val bitmap = OpenCodeWidgetRenderer.render(
                        usage = usage,
                        widthPx = (wDp * density).toInt().coerceAtLeast(1),
                        heightPx = (hDp * density).toInt().coerceAtLeast(1),
                        density = density,
                        nowMs = now,
                    )
                    val views = RemoteViews(context.packageName, R.layout.widget_opencode_quota)
                    views.setImageViewBitmap(R.id.widget_image, bitmap)

                    val launch = Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                    val pending = PendingIntent.getActivity(
                        context,
                        id,
                        launch,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                    views.setOnClickPendingIntent(R.id.widget_image, pending)
                    manager.updateAppWidget(id, views)
                }
            }
        }
    }
}
