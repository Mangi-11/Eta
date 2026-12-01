package io.github.mangi.eta.agent.device

import io.github.mangi.eta.data.repository.AssistantScheduleRepository
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.github.mangi.eta.data.repository.NotificationHistoryRepository

class AgentNotificationHistoryService : NotificationListenerService() {
    private val repository by lazy { NotificationHistoryRepository(this) }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        record(sbn)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connectedService = this
        AssistantScheduleRepository.notificationListenerConnected = true
        currentNotifications()?.forEach(::record)
    }

    override fun onListenerDisconnected() {
        if (connectedService === this) {
            connectedService = null
            AssistantScheduleRepository.notificationListenerConnected = false
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (connectedService === this) {
            connectedService = null
            AssistantScheduleRepository.notificationListenerConnected = false
        }
        super.onDestroy()
    }

    private fun record(sbn: StatusBarNotification) {
        val extras = sbn.notification.extras
        repository.record(
            key = sbn.key,
            packageName = sbn.packageName,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            postedAt = sbn.postTime,
        )
    }

    companion object {
        @Volatile
        private var connectedService: AgentNotificationHistoryService? = null

        internal fun currentNotifications(): Array<StatusBarNotification>? {
            val service = connectedService ?: return null
            return try {
                service.activeNotifications
            } catch (_: RuntimeException) {
                null
            }
        }

        /** 应用重启或覆盖安装后恢复已授权的通知监听。 */
        internal fun requestRebindIfNeeded(context: Context) {
            if (AssistantScheduleRepository.notificationListenerConnected) return
            runCatching {
                if (isEnabled(context)) {
                    NotificationListenerService.requestRebind(ComponentName(context, AgentNotificationHistoryService::class.java))
                }
            }
        }

        fun isEnabled(context: Context): Boolean {
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
                ?: return false
            return manager.isNotificationListenerAccessGranted(
                ComponentName(context, AgentNotificationHistoryService::class.java),
            )
        }
    }
}
