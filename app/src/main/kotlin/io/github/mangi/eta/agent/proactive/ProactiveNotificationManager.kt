package io.github.mangi.eta.agent.proactive

import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.github.mangi.eta.data.model.PersonalAssistantSession
import io.github.mangi.eta.ui.MainActivity

/** 已提交的主动结果通过固定助理会话链接打开。 */
internal object ProactiveNotificationManager {
    private const val CHANNEL = "eta_proactive_assistant"

    fun deliver(
        context: Context, event: ProactiveMergeEvent, origin: ProactiveTurnOrigin, label: String, summary: String,
    ): Boolean = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching false
        if (!manager.areNotificationsEnabled()) return@runCatching false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.route_personal_assistant), NotificationManager.IMPORTANCE_DEFAULT))
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return@runCatching false
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_PERSONAL_ASSISTANT)
            .putExtra(MainActivity.EXTRA_CONVERSATION_ID, PersonalAssistantSession.CONVERSATION_ID)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(context, 32, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(event.messageId, 1, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(when (origin) {
                ProactiveTurnOrigin.FEED -> context.getString(R.string.assistant_feed_title)
                ProactiveTurnOrigin.HEARTBEAT -> context.getString(R.string.assistant_heartbeat_title)
                else -> label
            })
            .setContentText(summary.take(220))
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary.take(1200)))
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .build())
        true
    }.getOrDefault(false)
}
