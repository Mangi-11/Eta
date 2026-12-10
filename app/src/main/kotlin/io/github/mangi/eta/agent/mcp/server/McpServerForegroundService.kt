package io.github.mangi.eta.agent.mcp.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.ui.MainActivity

/**
 * 本地 MCP 服务的独立前台宿主：常驻展示监听地址与「停止服务」入口，
 * 与一次性 Agent 对话和终端任务（[io.github.mangi.eta.agent.runtime.AgentExecutionService]）解耦，
 * 避免显示为“1 项任务正在运行”或在用户停止对话任务时误关 MCP 服务。
 */
internal class McpServerForegroundService : Service() {
    private var foregroundActive = false
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        instance = this
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.mcp_host_title),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        ensureForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ensureForeground()
        refreshOrStop()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        foregroundActive = false
        EtaMcpServerHost.onForegroundDestroyed(applicationContext)
        super.onDestroy()
    }

    private fun ensureForeground() {
        if (foregroundActive) return
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(this, EtaMcpServerHost.status.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
            foregroundActive = true
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.warn("MCP foreground service start failed: type=${failure.safeLogType()}")
            EtaMcpServerHost.onForegroundRejected(applicationContext)
            stopSelf()
        }
    }

    private fun refreshOrStop() {
        val status = EtaMcpServerHost.status.value
        if (!status.running) {
            if (foregroundActive) {
                foregroundActive = false
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            // 启动在 IO 线程：退出前台后若已有新的 startForegroundService，无条件 stopSelf 会让系统判定未及时 startForeground 而崩溃；
            // 按 startId 停止时有新启动就保留服务，由随后的 onStartCommand 重新进入前台
            stopSelf(lastStartId)
        } else if (foregroundActive) {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(this, status))
        }
    }

    companion object {
        internal const val CHANNEL_ID = "eta_mcp_server_foreground"
        internal const val NOTIFICATION_ID = 21_989
        private const val BRAND_COLOR = 0xFF4285F4.toInt()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instance: McpServerForegroundService? = null

        fun start(context: Context): Boolean = try {
            context.applicationContext.startForegroundService(
                Intent(context, McpServerForegroundService::class.java),
            )
            true
        } catch (failure: RuntimeException) {
            AndroidAgentLogger.warn("MCP foreground service rejected: type=${failure.safeLogType()}")
            false
        }

        fun refresh() {
            mainHandler.post { instance?.refreshOrStop() }
        }

        internal fun buildNotification(context: Context, status: EtaMcpServerHost.Status): Notification {
            val port = status.port ?: McpServerHostSettingsRepository.settings.value.port
            val endpointUrl = status.lanAddresses.firstOrNull()
                ?.let { "http://$it:$port/mcp" }
                ?: "http://127.0.0.1:$port/mcp"
            val openIntent = Intent(context, MainActivity::class.java)
                .setAction(MainActivity.ACTION_OPEN_MCP_SERVER_HOST)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            val openPending = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val stopPending = PendingIntent.getBroadcast(
                context,
                NOTIFICATION_ID,
                Intent(context, McpServerActionReceiver::class.java).setAction(EtaMcpServerHost.ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(BRAND_COLOR)
                .setContentTitle(context.getString(R.string.mcp_host_fg_title))
                .setContentText(endpointUrl)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(
                    Notification.Action.Builder(
                        null,
                        context.getString(R.string.mcp_host_action_stop),
                        stopPending,
                    ).build(),
                )
                .build()
        }
    }
}
