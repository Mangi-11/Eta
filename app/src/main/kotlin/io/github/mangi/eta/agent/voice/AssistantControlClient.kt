package io.github.mangi.eta.agent.voice

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.mangi.eta.config.AssistantControlProtocol
import io.github.mangi.eta.config.PowerAssistantTarget

/**
 * 将设置页已提交的电源键助理目标与自动接管开关实时推送到 system_server，
 * 避免依赖单向 RemotePreferences 推送在热更新或框架异常时失步。
 */
internal object AssistantControlClient {
    private val mainHandler = Handler(Looper.getMainLooper())

    enum class SyncStatus {
        APPLIED,
        UNAVAILABLE,
        REJECTED,
    }

    fun syncSelection(
        context: Context,
        target: PowerAssistantTarget,
        autoConfig: Boolean,
        onResult: ((SyncStatus) -> Unit)? = null,
    ) {
        val appContext = context.applicationContext
        val intent = Intent(AssistantControlProtocol.ACTION_SYNC_SELECTION)
            .setPackage(AssistantControlProtocol.RECEIVER_PACKAGE)
            .putExtra(
                AssistantControlProtocol.EXTRA_PROTOCOL_VERSION,
                AssistantControlProtocol.VERSION,
            )
            .putExtra(AssistantControlProtocol.EXTRA_TARGET, target.persistedValue)
            .putExtra(AssistantControlProtocol.EXTRA_AUTO_CONFIG, autoConfig)

        val resultReceiver = if (onResult == null) {
            null
        } else {
            object : BroadcastReceiver() {
                override fun onReceive(receiverContext: Context, resultIntent: Intent?) {
                    onResult(resultCode.toSyncStatus())
                }
            }
        }

        try {
            // Android 14 起广播默认不附带发送者 UID，system_server 后端必须核验发送者身份。
            val options = BroadcastOptions.makeBasic()
                .setShareIdentityEnabled(true)
                .toBundle()
            appContext.sendOrderedBroadcast(
                intent,
                null,
                options,
                resultReceiver,
                mainHandler,
                AssistantControlProtocol.RESULT_UNAVAILABLE,
                null,
                null,
            )
        } catch (_: RuntimeException) {
            if (onResult != null) {
                mainHandler.post { onResult(SyncStatus.UNAVAILABLE) }
            }
        }
    }

    private fun Int.toSyncStatus(): SyncStatus = when (this) {
        AssistantControlProtocol.RESULT_APPLIED -> SyncStatus.APPLIED
        AssistantControlProtocol.RESULT_REJECTED -> SyncStatus.REJECTED
        else -> SyncStatus.UNAVAILABLE
    }
}
