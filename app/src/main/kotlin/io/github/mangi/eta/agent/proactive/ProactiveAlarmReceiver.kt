package io.github.mangi.eta.agent.proactive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.mangi.eta.core.AndroidAgentLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 广播只负责在系统豁免窗口内移交到前台租约，长任务由独立作用域持有。 */
internal class ProactiveAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ProactiveAlarmScheduler.ACTION_FIRE) return
        val result = goAsync()
        val app = context.applicationContext
        scope.launch {
            try { ProactiveAlarmScheduler.fire(app) }
            catch (failure: Exception) { AndroidAgentLogger.warn("Proactive alarm failed: type=${failure.javaClass.simpleName}") }
            finally { result.finish() }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
