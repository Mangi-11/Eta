package io.github.mangi.eta.agent.mcp.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.github.mangi.eta.BuildConfig
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.agent.runtime.GuiControlStatus
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import java.net.BindException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Eta MCP 服务的进程内宿主：按配置启停 HTTP 监听，持有前台执行租约，
 * 并维护外部调用共享的执行会话与调用日志。
 */
internal object EtaMcpServerHost {
    data class Status(
        val running: Boolean = false,
        val port: Int? = null,
        val lanAddresses: List<String> = emptyList(),
        val error: StatusError? = null,
    )

    enum class StatusError { FOREGROUND_REJECTED, BIND_FAILED }

    internal const val ACTION_STOP = "io.github.mangi.eta.action.MCP_SERVER_STOP"
    private const val LEASE_ID = "eta-mcp-server"
    private const val STATUS_CHANNEL = "eta_mcp_server"
    private const val GUI_NOTIFICATION_ID = 21_990
    private const val PORT_NOTIFICATION_ID = 21_991
    private const val MAX_RECORDS = 200
    private const val IDLE_CHECK_SECONDS = 5L
    /** 外部 Agent 停止 GUI 操作超过该时长后自动释放操作权并回收后台虚拟屏。 */
    private const val GUI_IDLE_RELEASE_MS = 60_000L

    private class Running(
        val server: McpHttpServer,
        val session: McpExternalSession,
        val idleChecker: ScheduledExecutorService,
        val lanEnabled: Boolean,
        val port: Int,
    )

    private val mutableStatus = MutableStateFlow(Status())
    val status: StateFlow<Status> = mutableStatus.asStateFlow()
    private val mutableRecords = MutableStateFlow<List<McpServerCallRecord>>(emptyList())
    val recentCalls: StateFlow<List<McpServerCallRecord>> = mutableRecords.asStateFlow()

    private var running: Running? = null

    /** 由设置页与主界面在前台调用；前台服务只能从用户可见的入口启动。 */
    @Synchronized
    fun applySettings(context: Context) {
        val appContext = context.applicationContext
        McpServerHostSettingsRepository.init(appContext)
        val settings = McpServerHostSettingsRepository.settings.value
        val current = running
        if (!settings.enabled) {
            stopLocked(appContext)
            return
        }
        if (current != null && current.lanEnabled == settings.lanEnabled && current.port == settings.port) {
            mutableStatus.value = mutableStatus.value.copy(lanAddresses = if (settings.lanEnabled) lanAddresses() else emptyList())
            return
        }
        stopLocked(appContext)
        startLocked(appContext, settings)
    }

    fun disable(context: Context) {
        McpServerHostSettingsRepository.update(context) { it.copy(enabled = false) }
        applySettings(context)
    }

    @Synchronized
    fun regenerateToken(context: Context): String {
        McpServerConfirmation.reset()
        return McpServerHostSettingsRepository.regenerateToken(context)
    }

    private fun startLocked(context: Context, settings: McpServerHostSettings) {
        val leaseHeld = AgentExecutionService.acquire(context, LEASE_ID) {
            // 用户在执行通知上点了"停止"：同时关闭开关，避免下次回到前台又自动启动
            McpServerHostSettingsRepository.update(context) { it.copy(enabled = false) }
            synchronized(this) { stopLocked(context, releaseLease = false) }
        }
        if (!leaseHeld) {
            mutableStatus.value = Status(error = StatusError.FOREGROUND_REJECTED)
            return
        }
        McpServerHostSettingsRepository.token(context)
        val session = McpExternalSession(
            context = context,
            allowRoot = { McpServerHostSettingsRepository.settings.value.allowRoot },
            onGuiStatus = { status -> onGuiStatus(context, status) },
        )
        val bridge = McpServerToolBridge(
            context = context,
            settings = { McpServerHostSettingsRepository.settings.value },
            session = { session },
            confirm = { client, tool, tier -> McpServerConfirmation.request(context, client, tool, tier) },
            onCall = ::record,
        )
        val dispatcher = McpServerDispatcher(
            backend = bridge,
            access = McpServerAccess(
                token = McpServerHostSettingsRepository::cachedToken,
                lanEnabled = { settings.lanEnabled },
            ),
            serverVersion = BuildConfig.VERSION_NAME,
        )
        val bindAddress = InetAddress.getByName(if (settings.lanEnabled) "0.0.0.0" else "127.0.0.1")
        val server = try {
            McpHttpServer(bindAddress, settings.port, dispatcher::handle)
        } catch (_: BindException) {
            // 首选端口被占用：交给系统分配空闲端口并保存，之后优先沿用新端口
            runCatching { McpHttpServer(bindAddress, 0, dispatcher::handle) }.getOrNull()
        } catch (failure: java.io.IOException) {
            AndroidAgentLogger.warn("MCP server bind failed: type=${failure.safeLogType()}")
            null
        }
        if (server == null) {
            session.close()
            AgentExecutionService.release(LEASE_ID)
            mutableStatus.value = Status(error = StatusError.BIND_FAILED)
            return
        }
        server.start()
        if (server.port != settings.port) {
            McpServerHostSettingsRepository.update(context) { it.copy(port = server.port) }
            notifyPortChanged(context, settings.port, server.port)
        }
        val idleChecker = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "eta-mcp-gui-idle").apply { isDaemon = true }
        }
        idleChecker.scheduleWithFixedDelay(
            { session.releaseGuiIfIdle(GUI_IDLE_RELEASE_MS) },
            IDLE_CHECK_SECONDS, IDLE_CHECK_SECONDS, TimeUnit.SECONDS,
        )
        running = Running(server, session, idleChecker, settings.lanEnabled, server.port)
        mutableStatus.value = Status(
            running = true,
            port = server.port,
            lanAddresses = if (settings.lanEnabled) lanAddresses() else emptyList(),
        )
    }

    private fun stopLocked(context: Context, releaseLease: Boolean = true) {
        val current = running ?: run {
            if (mutableStatus.value.running || mutableStatus.value.error != null) mutableStatus.value = Status()
            return
        }
        running = null
        current.idleChecker.shutdownNow()
        current.server.close()
        McpServerConfirmation.reset()
        current.session.close()
        if (releaseLease) AgentExecutionService.release(LEASE_ID)
        context.getSystemService(NotificationManager::class.java).cancel(GUI_NOTIFICATION_ID)
        mutableStatus.value = Status()
    }

    private fun record(call: McpServerCallRecord) {
        mutableRecords.value = (listOf(call) + mutableRecords.value).take(MAX_RECORDS)
    }

    private fun onGuiStatus(context: Context, status: GuiControlStatus) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (status != GuiControlStatus.Acquired) {
            manager.cancel(GUI_NOTIFICATION_ID)
            return
        }
        ensureStatusChannel(context, manager)
        val stop = PendingIntent.getBroadcast(
            context, GUI_NOTIFICATION_ID,
            Intent(context, McpServerActionReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            GUI_NOTIFICATION_ID,
            Notification.Builder(context, STATUS_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.mcp_host_gui_active_title))
                .setContentText(context.getString(R.string.mcp_host_gui_active_text))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.mcp_host_action_stop), stop).build())
                .build(),
        )
    }

    private fun notifyPortChanged(context: Context, previous: Int, current: Int) {
        val manager = context.getSystemService(NotificationManager::class.java)
        ensureStatusChannel(context, manager)
        manager.notify(
            PORT_NOTIFICATION_ID,
            Notification.Builder(context, STATUS_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.mcp_host_port_changed_title))
                .setContentText(context.getString(R.string.mcp_host_port_changed_text, previous, current))
                .setAutoCancel(true)
                .build(),
        )
    }

    private fun ensureStatusChannel(context: Context, manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, context.getString(R.string.mcp_host_title), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /** 当前可供局域网访问的 IPv4 地址（私有网段与 100.64/10）。 */
    fun lanAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { McpServerAccess.isPrivateNetwork(it) }
            .mapNotNull { it.hostAddress }
            .distinct()
    }.getOrDefault(emptyList())
}
