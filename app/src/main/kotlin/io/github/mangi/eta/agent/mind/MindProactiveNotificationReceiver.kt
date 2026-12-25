package io.github.mangi.eta.agent.mind

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 接收主动来信系统通知的划除（负反馈回收）与「不用盯这事了」（停止跟进该课题）广播。
 */
class MindProactiveNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val dispatchId = intent.getStringExtra(EXTRA_DISPATCH_ID)?.trim().orEmpty()
        if (dispatchId.isEmpty()) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                when (action) {
                    ACTION_SWIPE_DISMISS -> {
                        MindPulseCoordinator.dismissDispatch(appContext, dispatchId)
                    }
                    ACTION_MUTE_TOPIC -> {
                        MindPulseCoordinator.muteDispatchTopic(appContext, dispatchId)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                AndroidAgentLogger.warn(
                    "Agent mind notification action failed: type=${failure.safeLogType()}",
                )
            } finally {
                runCatching { pendingResult.finish() }
            }
        }
    }

    internal companion object {
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        const val ACTION_SWIPE_DISMISS = "io.github.mangi.eta.agent.mind.ACTION_SWIPE_DISMISS"
        const val ACTION_MUTE_TOPIC = "io.github.mangi.eta.agent.mind.ACTION_MUTE_TOPIC"
        const val EXTRA_DISPATCH_ID = "extra_dispatch_id"
    }
}
