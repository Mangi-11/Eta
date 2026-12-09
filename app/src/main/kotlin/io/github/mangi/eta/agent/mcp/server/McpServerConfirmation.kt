package io.github.mangi.eta.agent.mcp.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.mangi.eta.R
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** 敏感分级的每次调用都要手机主人在通知上确认；超时视为拒绝。 */
internal object McpServerConfirmation {
    enum class Outcome { ALLOWED, DENIED, UNAVAILABLE }

    private enum class Decision { ALLOW, DENY, ALLOW_TIER }

    private const val CHANNEL = "eta_mcp_confirm"
    private const val TIMEOUT_SECONDS = 30L
    private const val TIER_GRANT_MS = 10 * 60 * 1000L
    private const val NOTIFICATION_ID_BASE = 21_000
    internal const val ACTION_DECIDE = "io.github.mangi.eta.action.MCP_CONFIRM_DECIDE"
    internal const val EXTRA_REQUEST_ID = "request_id"
    internal const val EXTRA_DECISION = "decision"

    private val requestIds = AtomicInteger()
    private val pending = ConcurrentHashMap<Int, CompletableFuture<Decision>>()
    private val tierGrants = ConcurrentHashMap<McpExposureTier, Long>()

    fun request(context: Context, clientName: String, toolName: String, tier: McpExposureTier): Outcome {
        val now = SystemClock.elapsedRealtime()
        if ((tierGrants[tier] ?: 0L) > now) return Outcome.ALLOWED
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return Outcome.UNAVAILABLE
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.mcp_host_confirm_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val requestId = requestIds.incrementAndGet()
        val notificationId = NOTIFICATION_ID_BASE + (requestId % 1000)
        val future = CompletableFuture<Decision>()
        pending[requestId] = future
        try {
            fun action(label: Int, decision: Decision) = Notification.Action.Builder(
                null,
                context.getString(label),
                PendingIntent.getBroadcast(
                    context,
                    requestId * 4 + decision.ordinal,
                    Intent(context, McpServerActionReceiver::class.java)
                        .setAction(ACTION_DECIDE)
                        .putExtra(EXTRA_REQUEST_ID, requestId)
                        .putExtra(EXTRA_DECISION, decision.name),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            ).build()
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.mcp_host_confirm_title, clientName, toolName))
                .setContentText(context.getString(R.string.mcp_host_confirm_text, context.getString(tierTitle(tier)), TIMEOUT_SECONDS))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setOngoing(true)
                .setTimeoutAfter(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))
                .addAction(action(R.string.mcp_host_confirm_deny, Decision.DENY))
                .addAction(action(R.string.mcp_host_confirm_allow_tier, Decision.ALLOW_TIER))
                .addAction(action(R.string.mcp_host_confirm_allow, Decision.ALLOW))
                .build()
            manager.notify(notificationId, notification)
            val decision = try {
                future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                Decision.DENY
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                Decision.DENY
            }
            return when (decision) {
                Decision.ALLOW -> Outcome.ALLOWED
                Decision.ALLOW_TIER -> {
                    tierGrants[tier] = SystemClock.elapsedRealtime() + TIER_GRANT_MS
                    Outcome.ALLOWED
                }
                Decision.DENY -> Outcome.DENIED
            }
        } finally {
            pending.remove(requestId)
            manager.cancel(notificationId)
        }
    }

    fun hasPending(): Boolean = pending.isNotEmpty()

    fun resolve(requestId: Int, decision: String?) {
        val parsed = Decision.entries.firstOrNull { it.name == decision } ?: Decision.DENY
        pending[requestId]?.complete(parsed)
    }

    /** 服务停止或配置变化时撤销所有临时授权，并拒绝仍在等待的确认。 */
    fun reset() {
        tierGrants.clear()
        pending.values.forEach { it.complete(Decision.DENY) }
    }

    fun tierTitle(tier: McpExposureTier): Int = when (tier) {
        McpExposureTier.BASIC -> R.string.mcp_tier_basic
        McpExposureTier.DEVICE_CONTROL -> R.string.mcp_tier_device_control
        McpExposureTier.SCREEN -> R.string.mcp_tier_screen
        McpExposureTier.PERSONAL -> R.string.mcp_tier_personal
        McpExposureTier.CREDENTIALS -> R.string.mcp_tier_credentials
        McpExposureTier.SYSTEM_MODIFY -> R.string.mcp_tier_system_modify
        McpExposureTier.TERMINAL -> R.string.mcp_tier_terminal
        McpExposureTier.WEB -> R.string.mcp_tier_web
    }
}

/** 确认通知与"停止服务"动作的接收端；不导出，只接受本应用的 PendingIntent。 */
internal class McpServerActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            McpServerConfirmation.ACTION_DECIDE -> McpServerConfirmation.resolve(
                intent.getIntExtra(McpServerConfirmation.EXTRA_REQUEST_ID, -1),
                intent.getStringExtra(McpServerConfirmation.EXTRA_DECISION),
            )
            EtaMcpServerHost.ACTION_STOP -> EtaMcpServerHost.disable(context)
        }
    }
}
