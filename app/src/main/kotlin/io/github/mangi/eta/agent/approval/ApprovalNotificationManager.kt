package io.github.mangi.eta.agent.approval

import io.github.mangi.eta.R
import io.github.mangi.eta.ui.screens.browser.AgentBrowserActivity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import io.github.mangi.eta.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 后台审批通知只显示动作摘要，并提供一次性决定。 */
internal object ApprovalNotificationManager {
    private const val CHANNEL = "eta_tool_approval"
    private const val NOTIFICATION_ID = 1

    fun show(context: Context, request: ApprovalRequest) {
        if (MainActivity.isInForeground) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val handoff = request.assessment.requiresHumanHandoff
        val link = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        link.action = MainActivity.ACTION_OPEN_PERSONAL_ASSISTANT
        request.conversationId?.let {
            link.action = MainActivity.ACTION_OPEN_CONVERSATION_ID
            link.putExtra(MainActivity.EXTRA_CONVERSATION_ID, it)
        }
        val open = PendingIntent.getActivity(context, request.id.hashCode(), link,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = if (handoff) context.getString(R.string.assistant_approval_handoff) else {
            context.getString(R.string.assistant_approval_notification_title,
                context.getString(request.assessment.riskClass.labelRes))
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(request.argumentsPreview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(request.argumentsPreview))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setContentIntent(open)
            .setTimeoutAfter(request.timeoutMs)
            .apply {
                request.handoffSessionKey?.let { key ->
                    val browser = AgentBrowserActivity.createIntent(context, key).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addAction(0, context.getString(R.string.assistant_approval_open_browser), PendingIntent.getActivity(context, request.id.hashCode(), browser,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                }
            }
            .addAction(0, context.getString(if (handoff) R.string.assistant_approval_handoff_done else R.string.assistant_approval_once), decisionIntent(context, request,
                if (handoff) ApprovalDecision.HANDOFF_COMPLETED else ApprovalDecision.ALLOW_ONCE))
            .addAction(0, context.getString(if (handoff) R.string.action_cancel else R.string.assistant_approval_deny), decisionIntent(context, request,
                if (handoff) ApprovalDecision.HANDOFF_CANCELLED else ApprovalDecision.DENY))
            .build()
        runCatching {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.assistant_approval_notification_channel), NotificationManager.IMPORTANCE_HIGH))
            manager.notify(request.id, NOTIFICATION_ID, notification)
        }
    }

    fun dismiss(context: Context, id: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(id, NOTIFICATION_ID)
    }

    private fun decisionIntent(context: Context, request: ApprovalRequest, decision: ApprovalDecision): PendingIntent {
        val intent = Intent(context, ApprovalDecisionReceiver::class.java)
            .setData(Uri.Builder().scheme("eta-approval").authority(request.id).appendPath(decision.name).build())
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }
}

internal class ApprovalDecisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.authority ?: return
        val decision = intent.data?.lastPathSegment?.let { raw ->
            ApprovalDecision.entries.firstOrNull { it.name == raw }
        } ?: return
        val result = goAsync()
        scope.launch {
            try { RuntimeToolApprovals.get(context).resolve(id, decision) } finally { result.finish() }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
