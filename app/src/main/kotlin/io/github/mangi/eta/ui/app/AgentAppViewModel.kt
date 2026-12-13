package io.github.mangi.eta.ui.app

import android.app.Application
import android.os.Bundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.mangi.eta.data.model.StartupConversationMode
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.state.AgentAppState
import io.github.mangi.eta.ui.state.AgentConversationStore
import io.github.mangi.eta.ui.state.AgentMemoryStore
import io.github.mangi.eta.ui.state.AgentSkillsStore
import io.github.mangi.eta.ui.state.PermissionHealthStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Activity 级状态所有者；配置变更只重建 UI，不替换正在运行的 Agent 会话。
 *
 * 初始会话区分两类场景：
 * - 真冷启动（`SavedStateHandle` 无会话快照）：遵循用户的 [StartupConversationMode] 选项；
 * - 后台进程回收重建（系统带回 `SavedStateHandle`）：优先还原回收前的会话或空白新对话，避免中途丢现场。
 */
internal class AgentAppViewModel(
    application: Application,
    savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {
    val state = AgentAppState(
        context = application,
        scope = viewModelScope,
        initialConversations = AgentConversationStore.load(
            context = application,
            initialSelection = resolveStartupConversationSelection(
                savedSession = savedStateHandle.get<Bundle>(KEY_SESSION_STATE),
                startupMode = resolveStartupConversationMode(),
            ),
        ),
    )
    val skills = AgentSkillsStore(application, viewModelScope)
    val memory = AgentMemoryStore(application, viewModelScope)
    val permissionHealth = PermissionHealthStore(application, viewModelScope)
    private val terminalHost = TerminalSessionHost.get(application)
    val terminalStore = terminalHost.terminal
    val consoleStore = terminalHost.console

    init {
        savedStateHandle.setSavedStateProvider(KEY_SESSION_STATE) {
            Bundle().apply {
                putString(
                    KEY_SELECTED_CONVERSATION_ID,
                    state.conversationPaneState.selectedConversationId,
                )
            }
        }
    }

    companion object {
        internal const val KEY_SESSION_STATE = "eta_conversation_session_state"
        internal const val KEY_SELECTED_CONVERSATION_ID = "selected_conversation_id"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val application = checkNotNull(this[APPLICATION_KEY])
                AgentAppViewModel(
                    application = application,
                    savedStateHandle = createSavedStateHandle(),
                )
            }
        }
    }
}

private fun resolveStartupConversationMode(): StartupConversationMode =
    RuntimeConfigRepository.cachedStartupConversationMode()
        ?: runBlocking(Dispatchers.IO) { RuntimeConfigRepository.startupConversationMode() }

internal fun resolveStartupConversationSelection(
    savedSession: Bundle?,
    startupMode: StartupConversationMode,
): AgentConversationStore.InitialSelection {
    if (savedSession != null) {
        val restoredId = savedSession
            .getString(AgentAppViewModel.KEY_SELECTED_CONVERSATION_ID)
            ?.takeIf(String::isNotBlank)
        return if (restoredId != null) {
            AgentConversationStore.InitialSelection.Specific(restoredId)
        } else {
            AgentConversationStore.InitialSelection.Blank
        }
    }
    return when (startupMode) {
        StartupConversationMode.NEW_CONVERSATION -> AgentConversationStore.InitialSelection.Blank
        StartupConversationMode.RESUME_LAST -> AgentConversationStore.InitialSelection.Persisted
    }
}
