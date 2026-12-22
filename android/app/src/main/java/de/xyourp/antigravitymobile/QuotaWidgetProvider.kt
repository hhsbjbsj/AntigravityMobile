package de.xyourp.antigravitymobile

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import de.xyourp.antigravitymobile.ui.usage.formatCompactTokens
import de.xyourp.antigravitymobile.ui.usage.formatUsd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 4x2 Home Screen Widget showing live Gemini & Claude/GPT remaining quotas,
 * today's token/USD usage, and one-tap refresh / launch into Chat.
 */
class QuotaWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refreshAsync(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, QuotaWidgetProvider::class.java))
            if (ids.isNotEmpty()) refreshAsync(context, mgr, ids)
        }
    }

    private fun refreshAsync(context: Context, mgr: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repo = (context.applicationContext as AntigravityApp).repository
                val dash = runCatching { repo.api.dashboard() }.getOrNull()
                val views = buildViews(context, dash)
                for (id in ids) {
                    mgr.updateAppWidget(id, views)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "de.xyourp.antigravitymobile.WIDGET_REFRESH"

        fun triggerUpdate(context: Context) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, QuotaWidgetProvider::class.java))
                if (ids.isEmpty()) return
                val intent = Intent(context, QuotaWidgetProvider::class.java).setAction(ACTION_REFRESH)
                context.sendBroadcast(intent)
            }
        }

        private fun colorForRemaining(pct: Int): Int = when {
            pct >= 70 -> Color.parseColor("#4ADE80")
            pct >= 30 -> Color.parseColor("#FBBF24")
            else -> Color.parseColor("#F87171")
        }

        private fun buildViews(
            context: Context,
            dash: de.xyourp.antigravitymobile.net.DashboardResponse?,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_quota)

            // Tap card -> open app to Chat tab
            val openIntent = Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_TAB, "Chat")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val openPi = PendingIntent.getActivity(
                context, 9001, openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPi)

            // Tap refresh -> update widget in background
            val refreshIntent = Intent(context, QuotaWidgetProvider::class.java).setAction(ACTION_REFRESH)
            val refreshPi = PendingIntent.getBroadcast(
                context, 9002, refreshIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_refresh, refreshPi)

            if (dash == null) {
                views.setTextViewText(R.id.widget_status, "离线")
                views.setTextViewText(R.id.widget_footer, "未连接到电脑桥接服务 · 点击重连")
                return views
            }

            views.setTextViewText(R.id.widget_status, AgentMonitor.lastLiveChip)
            val q1 = dash.quotaBuckets.getOrNull(0)
            val q2 = dash.quotaBuckets.getOrNull(1)

            if (q1 != null) {
                views.setTextViewText(R.id.widget_q1_label, q1.name)
                views.setTextViewText(R.id.widget_q1_val, "${q1.remainingPercent}%")
                views.setTextColor(R.id.widget_q1_val, colorForRemaining(q1.remainingPercent))
                views.setProgressBar(R.id.widget_q1_bar, 100, q1.remainingPercent, false)
            }
            if (q2 != null) {
                views.setTextViewText(R.id.widget_q2_label, q2.name)
                views.setTextViewText(R.id.widget_q2_val, "${q2.remainingPercent}%")
                views.setTextColor(R.id.widget_q2_val, colorForRemaining(q2.remainingPercent))
                views.setProgressBar(R.id.widget_q2_bar, 100, q2.remainingPercent, false)
            }

            val ov = dash.overview
            val footer = "今日 ${formatCompactTokens(ov.todayTokens)} (${formatUsd(ov.todayCostUsd)}) · 缓存 ${ov.cacheHitRate}%"
            views.setTextViewText(R.id.widget_footer, footer)
            return views
        }
    }
}
