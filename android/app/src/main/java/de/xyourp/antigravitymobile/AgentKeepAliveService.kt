package de.xyourp.antigravitymobile

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat

/**
 * Optional lightweight Foreground Service that keeps the bridge WebSocket alive
 * while the phone is locked or in another app, and publishes an Android 16
 * Live Updates status capsule (falling back to a clean ongoing notification on
 * Android 10–15).
 */
class AgentKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val statusTitle = intent?.getStringExtra(EXTRA_TITLE) ?: AgentMonitor.lastLiveTitle
        val statusText = intent?.getStringExtra(EXTRA_TEXT) ?: AgentMonitor.lastLiveText
        val shortChip = intent?.getStringExtra(EXTRA_CHIP) ?: AgentMonitor.lastLiveChip

        val notif = AgentMonitor.buildLiveStatusNotification(
            ctx = this,
            title = statusTitle,
            text = statusText,
            shortChip = shortChip,
        )

        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, AgentMonitor.LIVE_STATUS_ID, notif, fgType)
        }

        isRunning = true
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "de.xyourp.antigravitymobile.KEEPALIVE_START"
        const val ACTION_STOP = "de.xyourp.antigravitymobile.KEEPALIVE_STOP"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_CHIP = "chip"

        @Volatile var isRunning: Boolean = false

        fun start(context: Context, title: String? = null, text: String? = null, chip: String? = null) {
            val i = Intent(context, AgentKeepAliveService::class.java).apply {
                action = ACTION_START
                if (title != null) putExtra(EXTRA_TITLE, title)
                if (text != null) putExtra(EXTRA_TEXT, text)
                if (chip != null) putExtra(EXTRA_CHIP, chip)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                val i = Intent(context, AgentKeepAliveService::class.java).setAction(ACTION_STOP)
                context.startService(i)
            }
            isRunning = false
        }
    }
}
