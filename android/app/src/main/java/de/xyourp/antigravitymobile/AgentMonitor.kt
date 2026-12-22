package de.xyourp.antigravitymobile

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.xyourp.antigravitymobile.data.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Process-lifetime monitor that:
 *  1. Listens for server-pushed `agent_event` frames (working / prompt / input_needed / complete / error).
 *  2. Raises interactive heads-up notifications with direct option buttons & WeChat-style RemoteInput reply.
 *  3. Drives Android 16 Live Updates (status-bar capsule) + optional keep-alive foreground service.
 */
object AgentMonitor {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var started = false

    @Volatile var lastLiveTitle: String = "Antigravity 已连接"
    @Volatile var lastLiveText: String = "正在监听智能体任务与回复提醒"
    @Volatile var lastLiveChip: String = "空闲"

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        ensureChannels(app)
        val repo = (app as AntigravityApp).repository

        // Auto-start keep-alive foreground service if user enabled it in Settings.
        scope.launch {
            if (repo.keepAliveEnabled.first()) {
                AgentKeepAliveService.start(app)
            }
        }

        // Reflect WebSocket connection state on the live capsule when keep-alive is active.
        repo.socket.connected.onEach { isConn ->
            if (AgentKeepAliveService.isRunning) {
                if (isConn) {
                    updateLiveCapsule(app, "Antigravity 已连接", "等待任务或提问提醒", "空闲")
                } else {
                    updateLiveCapsule(app, "Antigravity 重连中", "正在重新连接电脑桥接服务…", "离线")
                }
            }
        }.launchIn(scope)

        repo.socket.events.onEach { msg ->
            if (msg.event == "agent_event") {
                val obj = msg.data?.jsonObject ?: return@onEach
                val kind = obj["kind"]?.jsonPrimitive?.content ?: return@onEach
                val message = obj["message"]?.jsonPrimitive?.content ?: ""
                val promptObj = runCatching { obj["prompt"]?.jsonObject }.getOrNull()
                notifyAgentEvent(app, kind, message, promptObj)
            }
        }.launchIn(scope)

        startQuotaWatch(app, repo)
    }

    /** PendingIntent that opens the app, optionally deep-linking to a tab. */
    private fun openAppIntent(ctx: Context, tab: String?, requestCode: Int): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (tab != null) intent.putExtra(MainActivity.EXTRA_OPEN_TAB, tab)
        return PendingIntent.getActivity(
            ctx,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /**
     * Build the ongoing Live Status notification (supports Android 16 Live Updates capsule
     * via `setRequestPromotedOngoing(true)` + `setShortCriticalText(shortChip)` on API 36+,
     * with clean fallback on Android 10–15).
     */
    fun buildLiveStatusNotification(
        ctx: Context,
        title: String,
        text: String,
        shortChip: String,
    ): Notification {
        ensureChannels(ctx)
        val builder = NotificationCompat.Builder(ctx, CHANNEL_LIVE)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent(ctx, "Chat", LIVE_STATUS_ID))
            .addAction(
                AgentActionReceiver.directReplyAction(
                    context = ctx,
                    notifId = LIVE_STATUS_ID,
                    actionLabel = "发消息",
                    hint = "发送指令给 Antigravity…",
                )
            )

        // Android 16 (API 36) Live Updates promotion (shows as a status-bar capsule / island).
        if (Build.VERSION.SDK_INT >= 36) {
            val extras = Bundle().apply {
                putBoolean("android.requestPromotedOngoing", true)
                putCharSequence("android.shortCriticalText", shortChip.take(7))
            }
            builder.addExtras(extras)
        }
        return builder.build()
    }

    fun updateLiveCapsule(ctx: Context, title: String, text: String, chip: String) {
        lastLiveTitle = title
        lastLiveText = text
        lastLiveChip = chip
        if (!AgentKeepAliveService.isRunning) return
        val notif = buildLiveStatusNotification(ctx, title, text, chip)
        runCatching { NotificationManagerCompat.from(ctx).notify(LIVE_STATUS_ID, notif) }
    }

    private fun notifyAgentEvent(ctx: Context, kind: String, message: String, promptObj: JsonObject?) {
        if (kind == "working") {
            updateLiveCapsule(ctx, "Antigravity 运行中", message.ifBlank { "智能体正在执行任务…" }, "运行中")
            return
        }

        val (title, id, chip) = when (kind) {
            "prompt" -> Triple("Antigravity 需要你选择", ALERT_INPUT_ID, "待选择")
            "input_needed" -> Triple("Antigravity 需要你的确认", ALERT_INPUT_ID, "待确认")
            "complete" -> Triple("智能体已完成任务", ALERT_DONE_ID, "已完成")
            "error" -> Triple("Antigravity 遇到错误", ALERT_ERROR_ID, "出错")
            else -> return
        }

        val displayMsg = message.ifBlank { title }
        updateLiveCapsule(ctx, title, displayMsg, chip)

        val builder = NotificationCompat.Builder(ctx, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle(title)
            .setContentText(displayMsg)
            .setStyle(NotificationCompat.BigTextStyle().bigText(displayMsg))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(
                if (kind == "input_needed" || kind == "prompt") NotificationCompat.CATEGORY_MESSAGE
                else NotificationCompat.CATEGORY_STATUS
            )
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(ctx, if (kind == "error") null else "Chat", id))

        if (Build.VERSION.SDK_INT >= 36 && (kind == "prompt" || kind == "input_needed")) {
            builder.addExtras(Bundle().apply { putCharSequence("android.shortCriticalText", chip) })
        }

        when (kind) {
            "prompt" -> {
                val options = runCatching { promptObj?.get("options")?.jsonArray }.getOrNull().orEmpty()
                val otherXpath = runCatching { promptObj?.get("otherXpath")?.jsonPrimitive?.content }.getOrNull()
                val submitXpath = runCatching { promptObj?.get("submitXpath")?.jsonPrimitive?.content }.getOrNull()
                // Show up to 2 direct option buttons + 1 inline RemoteInput reply button (Android supports 3 actions).
                options.take(2).forEachIndexed { idx, elem ->
                    val o = runCatching { elem.jsonObject }.getOrNull() ?: return@forEachIndexed
                    val label = runCatching { o["label"]?.jsonPrimitive?.content }.getOrNull()?.take(18).orEmpty()
                    val xpath = runCatching { o["xpath"]?.jsonPrimitive?.content }.getOrNull().orEmpty()
                    if (label.isNotBlank() && xpath.isNotBlank()) {
                        builder.addAction(0, label, AgentActionReceiver.pickOptionIntent(ctx, id, idx, label, xpath))
                    }
                }
                builder.addAction(
                    AgentActionReceiver.directReplyAction(
                        context = ctx,
                        notifId = id,
                        actionLabel = "直接回复",
                        hint = "输入自定义回复…",
                        otherXpath = otherXpath,
                        submitXpath = submitXpath,
                    )
                )
            }
            "input_needed" -> {
                builder.addAction(0, "同意", AgentActionReceiver.pendingIntent(ctx, AgentActionReceiver.ACTION_APPROVE, id))
                builder.addAction(0, "拒绝", AgentActionReceiver.pendingIntent(ctx, AgentActionReceiver.ACTION_REJECT, id))
                builder.addAction(
                    AgentActionReceiver.directReplyAction(
                        context = ctx,
                        notifId = id,
                        actionLabel = "回复",
                        hint = "直接回复消息…",
                    )
                )
            }
            "complete" -> {
                builder.addAction(
                    AgentActionReceiver.directReplyAction(
                        context = ctx,
                        notifId = id,
                        actionLabel = "继续发消息",
                        hint = "输入下一条指令…",
                    )
                )
            }
        }
        runCatching { NotificationManagerCompat.from(ctx).notify(id, builder.build()) }
    }

    /** Poll model quota periodically and alert when a provider crosses below 10%. */
    private fun startQuotaWatch(ctx: Context, repo: AppRepository) {
        scope.launch {
            val alerted = mutableSetOf<String>()
            while (true) {
                runCatching { repo.api.quota(background = true) }.getOrNull()?.let { q ->
                    if (q.available) {
                        q.models.forEach { m ->
                            val key = m.name
                            if (m.remainingPercent <= 10 && key !in alerted) {
                                alerted.add(key)
                                notifyLowQuota(ctx, m.name, m.remainingPercent)
                            } else if (m.remainingPercent > 15) {
                                alerted.remove(key)
                            }
                        }
                    }
                }
                delay(10 * 60 * 1000L)
            }
        }
    }

    private fun notifyLowQuota(ctx: Context, modelName: String, remaining: Int) {
        val text = "$modelName 仅剩 $remaining% 配额"
        val n = NotificationCompat.Builder(ctx, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("模型配额不足")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(ctx, null, ALERT_QUOTA_ID + modelName.hashCode()))
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(ALERT_QUOTA_ID + modelName.hashCode(), n) }
    }

    private fun ensureChannels(ctx: Context) {
        val mgr = NotificationManagerCompat.from(ctx)
        mgr.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ALERTS, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName("智能体交互提醒")
                .setDescription("在智能体提问、需要确认、完成任务或出错时发送可交互通知")
                .build()
        )
        mgr.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_LIVE, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("实时状态与实况胶囊")
                .setDescription("后台保活连接并在支持 Android 16 的系统上显示实况胶囊状态")
                .setVibrationEnabled(false)
                .setSound(null, null)
                .build()
        )
    }

    const val CHANNEL_ALERTS = "agent_alerts"
    const val CHANNEL_LIVE = "agent_live_status"
    const val LIVE_STATUS_ID = 4099
    const val ALERT_INPUT_ID = 4101
    const val ALERT_DONE_ID = 4102
    const val ALERT_ERROR_ID = 4103
    const val ALERT_QUOTA_ID = 4200
}
