package io.github.mangi.eta.ui.state

import io.github.mangi.eta.agent.model.AgentComposerDirectives
import io.github.mangi.eta.ui.model.AgentChatUiState
import io.github.mangi.eta.ui.model.QueuedMessageUi

/**
 * 会话内排队发送（Queue）与插话发送（Steer）的纯状态转换器。
 *
 * - 排队发送追加到队尾，等待当前回合自然结束后按 FIFO 顺序自动发出。
 * - 插话发送优先向当前运行中的 Run 注入 steering 补充指令（不中断工具与请求、保留缓存）；
 *   在 IPC 提交期间暂时带着 [QueuedMessageUi.immediateInterrupt] 占住队首，被接纳后移除，
 *   若当前 Run 已结束或不可接纳则退回队首等待收尾后发出。
 * - 用户主动点击停止按钮时保留队列不自动发出，防止想停下时后续排队指令继续跑起来。
 */
internal object AgentMessageQueueReducer {

    /**
     * 判断排队项是否可在活跃 Run 期间直接通过 `MSG_STEER` 插话发送。
     * 包含图片、显式 Skill 或需完整展开的记忆/会话上下文时，降级至队首等待当前回合收尾后发出。
     */
    fun canSteerInActiveRun(item: QueuedMessageUi): Boolean {
        if (item.pendingImages.isNotEmpty()) return false
        val directives = AgentComposerDirectives(
            explicitSkillIds = item.explicitSkills.map { it.skillId },
            contextReferences = item.contextReferences,
        )
        return !directives.hasHeavyExpansion
    }

    fun enqueue(
        state: AgentChatUiState,
        item: QueuedMessageUi,
    ): AgentChatUiState {
        val nextQueue = if (item.immediateInterrupt) {
            listOf(item) + state.queuedMessages.map { it.copy(immediateInterrupt = false) }
        } else {
            state.queuedMessages + item
        }
        return state.copy(
            input = "",
            pendingImages = emptyList(),
            pendingFileReferences = emptyList(),
            messageEdit = null,
            queuedMessages = nextQueue,
        )
    }

    /** 将条目置顶到队首并清除插话标记，用于不支持运行时 Steer（如含图片）时等待当前 Run 结束后优先发送。 */
    fun promoteToQueueHead(
        state: AgentChatUiState,
        id: String,
    ): AgentChatUiState {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return state
        val rest = state.queuedMessages
            .filterNot { it.id == id }
            .map { it.copy(immediateInterrupt = false) }
        return state.copy(
            queuedMessages = listOf(target.copy(immediateInterrupt = false)) + rest,
        )
    }

    /** 将刚入队且无法立即 Steer 的条目置顶到队首（清除草稿，不中断当前运行）。 */
    fun enqueueAtHead(
        state: AgentChatUiState,
        item: QueuedMessageUi,
    ): AgentChatUiState {
        val normalized = item.copy(immediateInterrupt = false)
        val rest = state.queuedMessages.map { it.copy(immediateInterrupt = false) }
        return state.copy(
            input = "",
            pendingImages = emptyList(),
            pendingFileReferences = emptyList(),
            messageEdit = null,
            queuedMessages = listOf(normalized) + rest,
        )
    }

    /**
     * 将队列中的指定消息提升为立即插话。
     *
     * - 若当前仍在流式运行（非压缩）：将其移至队首并标记 [QueuedMessageUi.immediateInterrupt]，等待当前运行取消后自动发出。
     * - 若当前已空闲：直接从队列弹出并返回，由调用方立即发起新运行。
     */
    fun promoteToInterrupt(
        state: AgentChatUiState,
        id: String,
    ): Pair<AgentChatUiState, QueuedMessageUi?> {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return state to null
        val rest = state.queuedMessages
            .filterNot { it.id == id }
            .map { it.copy(immediateInterrupt = false) }
        return if (state.isStreaming && !state.isCompacting) {
            val promoted = target.copy(immediateInterrupt = true)
            state.copy(queuedMessages = listOf(promoted) + rest) to promoted
        } else {
            state.copy(queuedMessages = rest) to target.copy(immediateInterrupt = false)
        }
    }

    /**
     * 将排队中的消息撤回输入框继续编辑；若输入框已有未发送草稿则保留并合并，不覆盖用户正在输入的内容。
     */
    fun recallToDraft(
        state: AgentChatUiState,
        currentInputText: String,
        id: String,
    ): AgentChatUiState? {
        val target = state.queuedMessages.firstOrNull { it.id == id } ?: return null
        val rest = state.queuedMessages.filterNot { it.id == id }
        val mergedInput = when {
            currentInputText.isBlank() -> target.content
            target.content.isBlank() -> currentInputText
            else -> currentInputText.trimEnd() + "\n" + target.content
        }
        val mergedImages = (state.pendingImages + target.pendingImages).distinctBy { it.id }
        val mergedFiles = (state.pendingFileReferences + target.pendingFileReferences).distinctBy { it.id }
        return state.copy(
            input = mergedInput,
            pendingImages = mergedImages,
            pendingFileReferences = mergedFiles,
            queuedMessages = rest,
            inputSyncVersion = state.inputSyncVersion + 1,
            focusInputOnSync = true,
        )
    }

    fun remove(
        state: AgentChatUiState,
        id: String,
    ): AgentChatUiState {
        if (state.queuedMessages.none { it.id == id }) return state
        return state.copy(
            queuedMessages = state.queuedMessages.filterNot { it.id == id },
        )
    }

    fun clearInterruptFlags(state: AgentChatUiState): AgentChatUiState {
        if (state.queuedMessages.none { it.immediateInterrupt }) return state
        return state.copy(
            queuedMessages = state.queuedMessages.map { it.copy(immediateInterrupt = false) },
        )
    }

    fun clearInterruptFlag(state: AgentChatUiState, id: String): AgentChatUiState {
        if (state.queuedMessages.none { it.id == id && it.immediateInterrupt }) return state
        return state.copy(
            queuedMessages = state.queuedMessages.map { item ->
                if (item.id == id && item.immediateInterrupt) item.copy(immediateInterrupt = false) else item
            },
        )
    }

    /**
     * 当前运行收尾后决定是否自动弹出下一条排队消息：
     * - 队首为 [QueuedMessageUi.immediateInterrupt] 时，无论本次是否因取消结束，都立即弹出执行。
     * - 用户主动点击停止按钮（[stoppedByUser]）时，保留剩余队列，不自动发出。
     * - 其余情况（正常结束）弹出队首第一条消息自动发出。
     */
    fun pollNextToSendAfterRun(
        state: AgentChatUiState,
        stoppedByUser: Boolean,
    ): Pair<AgentChatUiState, QueuedMessageUi?> {
        val first = state.queuedMessages.firstOrNull() ?: return state to null
        if (!first.immediateInterrupt && stoppedByUser) {
            return clearInterruptFlags(state) to null
        }
        val remaining = state.queuedMessages.drop(1)
        return state.copy(queuedMessages = remaining) to first.copy(immediateInterrupt = false)
    }
}
