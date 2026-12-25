package io.github.mangi.eta.agent.mind

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.mind.ProactiveDispatchItem
import io.github.mangi.eta.ui.MainActivity

/**
 * 主动心智进展的系统通知投递与生命周期撤回管理。
 *
 * - 使用独立渠道 [CHANNEL_PROACTIVE_MIND]（默认重要度，不抢占高优告警）；
 * - 锁屏使用 `VISIBILITY_PRIVATE` + 脱敏公开版通知，绝不在锁屏暴露个人研究内容；
 * - 配置 `setTimeoutAfter` 过期自撤回与 `setDeleteIntent` 划走负反馈校准；
 * - 提供 `[打开细聊]`（直达 AI 先开口会话）与 `[不用盯这事了]` 两个克制操作按钮。
 */
internal object MindProactiveNotificationManager {
    const val CHANNEL_PROACTIVE_MIND = "eta_proactive_mind"
    private const val BRAND_COLOR = 0xFF4285F4.toInt()
    private const val DEFAULT_TIMEOUT_AFTER_MS = 12L * 60 * 60 * 1_000L

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_PROACTIVE_MIND,
            context.getString(R.string.mind_notif_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.mind_notif_channel_desc)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
    }

    fun notifyDispatch(
        context: Context,
        item: ProactiveDispatchItem,
    ): Boolean {
        if (!Prefs.isMindEnabled() || !Prefs.isMindProactiveNotificationsEnabled()) return false
        val appContext = context.applicationContext
        ensureChannel(appContext)
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false

        val archiveKey = item.archiveConversationKey?.takeIf { it.isNotBlank() } ?: return false
        val openPendingIntent = buildOpenConversationPendingIntent(appContext, item.id, archiveKey)
        val swipeDismissIntent = buildReceiverPendingIntent(
            context = appContext,
            action = MindProactiveNotificationReceiver.ACTION_SWIPE_DISMISS,
            dispatchId = item.id,
        )
        val muteTopicIntent = buildReceiverPendingIntent(
            context = appContext,
            action = MindProactiveNotificationReceiver.ACTION_MUTE_TOPIC,
            dispatchId = item.id,
        )

        val publicTitle = appContext.getString(R.string.mind_notif_public_title)
        val publicBody = appContext.getString(R.string.mind_notif_public_body)
        val publicNotification = Notification.Builder(appContext, CHANNEL_PROACTIVE_MIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(publicTitle)
            .setContentText(publicBody)
            .setAutoCancel(true)
            .build()

        val cleanTitle = item.title.trim().ifBlank { publicTitle }.take(72)
        val cleanPreview = item.preview.trim().ifBlank { publicBody }.take(400)

        val notification = Notification.Builder(appContext, CHANNEL_PROACTIVE_MIND)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(cleanTitle)
            .setContentText(cleanPreview)
            .setStyle(Notification.BigTextStyle().bigText(cleanPreview))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicNotification)
            .setTimeoutAfter(DEFAULT_TIMEOUT_AFTER_MS)
            .setContentIntent(openPendingIntent)
            .setDeleteIntent(swipeDismissIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    appContext.getString(R.string.mind_notif_action_open),
                    openPendingIntent,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    null,
                    appContext.getString(R.string.mind_notif_action_mute),
                    muteTopicIntent,
                ).build(),
            )
            .setAutoCancel(true)
            .build()

        return runCatching {
            manager.notify(notificationIdFor(item.id), notification)
            true
        }.getOrElse { failure ->
            AndroidAgentLogger.warn("Agent mind proactive notify failed: type=${failure.safeLogType()}")
            false
        }
    }

    fun cancelNotification(context: Context, dispatchId: String) {
        if (dispatchId.isBlank()) return
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(notificationIdFor(dispatchId)) }
    }

    private fun buildOpenConversationPendingIntent(
        context: Context,
        dispatchId: String,
        archiveConversationKey: String,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_ARCHIVED_CONVERSATION
            putExtra(MainActivity.EXTRA_HANDOFF_SOURCE, AgentRuntimeWire.ETA_MIND_PULSE_HANDOFF_SOURCE)
            putExtra(MainActivity.EXTRA_CONVERSATION_KEY, archiveConversationKey)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        return PendingIntent.getActivity(
            context,
            ("mind_open:$dispatchId".hashCode() and 0x7FFFFFFF),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildReceiverPendingIntent(
        context: Context,
        action: String,
        dispatchId: String,
    ): PendingIntent {
        val intent = Intent(context, MindProactiveNotificationReceiver::class.java).apply {
            this.action = action
            putExtra(MindProactiveNotificationReceiver.EXTRA_DISPATCH_ID, dispatchId)
        }
        return PendingIntent.getBroadcast(
            context,
            ("$action:$dispatchId".hashCode() and 0x7FFFFFFF),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    internal fun notificationIdFor(dispatchId: String): Int =
        41_000 + (dispatchId.hashCode() and 0x1FFF)
}
