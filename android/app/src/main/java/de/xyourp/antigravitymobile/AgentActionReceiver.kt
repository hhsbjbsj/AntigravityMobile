package de.xyourp.antigravitymobile

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles interactive notification actions without opening the app:
 *  - Approve / Reject pending tool calls
 *  - Tap a multiple-choice option directly from the notification
 *  - Inline text reply via RemoteInput (WeChat-style quick reply from banner/shade)
 */
class AgentActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val repo = (context.applicationContext as AntigravityApp).repository
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, AgentMonitor.ALERT_INPUT_ID)
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_APPROVE -> {
                        runCatching { repo.api.respondApproval("approve") }
                        NotificationManagerCompat.from(context).cancel(notifId)
                        AgentMonitor.updateLiveCapsule(context, "运行中", "已同意执行", "运行中")
                    }
                    ACTION_REJECT -> {
                        runCatching { repo.api.respondApproval("reject") }
                        NotificationManagerCompat.from(context).cancel(notifId)
                        AgentMonitor.updateLiveCapsule(context, "已拒绝", "已拒绝该操作", "空闲")
                    }
                    ACTION_PICK_OPTION -> {
                        val xpath = intent.getStringExtra(EXTRA_OPTION_XPATH).orEmpty()
                        val label = intent.getStringExtra(EXTRA_OPTION_LABEL).orEmpty()
                        if (xpath.isNotBlank()) {
                            runCatching { repo.api.answerPrompt(kind = "option", optionXpath = xpath) }
                        }
                        NotificationManagerCompat.from(context).cancel(notifId)
                        AgentMonitor.updateLiveCapsule(context, "已选择：$label", "智能体继续处理中…", "运行中")
                    }
                    ACTION_REPLY -> {
                        val results = RemoteInput.getResultsFromIntent(intent)
                        val replyText = results?.getCharSequence(KEY_REPLY_TEXT)?.toString()?.trim().orEmpty()
                        if (replyText.isNotBlank()) {
                            val otherXpath = intent.getStringExtra(EXTRA_OTHER_XPATH)
                            val submitXpath = intent.getStringExtra(EXTRA_SUBMIT_XPATH)
                            val ok = runCatching {
                                if (!otherXpath.isNullOrBlank()) {
                                    repo.api.answerPrompt(
                                        kind = "other",
                                        otherXpath = otherXpath,
                                        text = replyText,
                                        submitXpath = submitXpath,
                                    ).success
                                } else {
                                    repo.api.cdpInject(replyText, submit = true).success
                                }
                            }.getOrDefault(false)

                            // Replace the inline-reply spinner with a clean confirmation.
                            val confirm = NotificationCompat.Builder(context, AgentMonitor.CHANNEL_ALERTS)
                                .setSmallIcon(R.drawable.ic_stat_agent)
                                .setContentTitle(if (ok) "已发送给 Antigravity" else "发送失败，请打开 App 重试")
                                .setContentText(replyText)
                                .setAutoCancel(true)
                                .setTimeoutAfter(3500L)
                                .build()
                            runCatching { NotificationManagerCompat.from(context).notify(notifId, confirm) }
                            if (ok) {
                                AgentMonitor.updateLiveCapsule(context, "运行中", "已回复：$replyText", "运行中")
                            }
                        }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_APPROVE = "de.xyourp.antigravitymobile.APPROVE"
        const val ACTION_REJECT = "de.xyourp.antigravitymobile.REJECT"
        const val ACTION_PICK_OPTION = "de.xyourp.antigravitymobile.PICK_OPTION"
        const val ACTION_REPLY = "de.xyourp.antigravitymobile.DIRECT_REPLY"

        const val KEY_REPLY_TEXT = "reply_text"
        const val EXTRA_NOTIF_ID = "notif_id"
        const val EXTRA_OPTION_XPATH = "option_xpath"
        const val EXTRA_OPTION_LABEL = "option_label"
        const val EXTRA_OTHER_XPATH = "other_xpath"
        const val EXTRA_SUBMIT_XPATH = "submit_xpath"

        fun pendingIntent(context: Context, action: String, notifId: Int = AgentMonitor.ALERT_INPUT_ID): PendingIntent {
            val intent = Intent(context, AgentActionReceiver::class.java)
                .setAction(action)
                .putExtra(EXTRA_NOTIF_ID, notifId)
            return PendingIntent.getBroadcast(
                context,
                (action + notifId).hashCode(),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        fun pickOptionIntent(
            context: Context,
            notifId: Int,
            index: Int,
            label: String,
            xpath: String,
        ): PendingIntent {
            val intent = Intent(context, AgentActionReceiver::class.java)
                .setAction(ACTION_PICK_OPTION)
                .putExtra(EXTRA_NOTIF_ID, notifId)
                .putExtra(EXTRA_OPTION_LABEL, label)
                .putExtra(EXTRA_OPTION_XPATH, xpath)
            return PendingIntent.getBroadcast(
                context,
                ("opt_${notifId}_$index").hashCode(),
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        fun directReplyAction(
            context: Context,
            notifId: Int,
            actionLabel: String = "直接回复",
            hint: String = "输入回复内容发送给 Antigravity…",
            otherXpath: String? = null,
            submitXpath: String? = null,
        ): NotificationCompat.Action {
            val remoteInput = RemoteInput.Builder(KEY_REPLY_TEXT)
                .setLabel(hint)
                .build()
            val intent = Intent(context, AgentActionReceiver::class.java)
                .setAction(ACTION_REPLY)
                .putExtra(EXTRA_NOTIF_ID, notifId)
                .apply {
                    if (!otherXpath.isNullOrBlank()) putExtra(EXTRA_OTHER_XPATH, otherXpath)
                    if (!submitXpath.isNullOrBlank()) putExtra(EXTRA_SUBMIT_XPATH, submitXpath)
                }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(context, ("reply_$notifId").hashCode(), intent, flags)
            return NotificationCompat.Action.Builder(0, actionLabel, pi)
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(true)
                .build()
        }
    }
}
