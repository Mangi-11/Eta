package io.github.mangi.eta.ui.state

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.model.OpenVikingSettingsUiState
import io.github.mangi.eta.ui.model.openVikingErrorText
import io.github.mangi.eta.ui.model.openVikingNumericFields
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import io.github.mangi.eta.agent.memory.openviking.OpenVikingApiException
import io.github.mangi.eta.agent.memory.openviking.OpenVikingCancellationSource
import io.github.mangi.eta.agent.memory.openviking.OpenVikingHttpClient
import io.github.mangi.eta.agent.memory.openviking.OpenVikingOutboxRepository
import io.github.mangi.eta.agent.memory.openviking.OpenVikingSyncCoordinator
import io.github.mangi.eta.agent.memory.openviking.OpenVikingSyncOutcome
import io.github.mangi.eta.agent.memory.openviking.OpenVikingSyncScheduler
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.OpenVikingSettings
import io.github.mangi.eta.data.model.OpenVikingLocalStatus
import io.github.mangi.eta.data.model.OpenVikingValidationException
import io.github.mangi.eta.data.repository.OpenVikingCredentialState
import io.github.mangi.eta.data.repository.OpenVikingSecretStore
import io.github.mangi.eta.data.repository.OpenVikingSecretsUnavailable
import io.github.mangi.eta.data.repository.OpenVikingSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class OpenVikingSettingsStore(context: Context, parentScope: CoroutineScope) {
    private val scope = CoroutineScope(parentScope.coroutineContext + Job(parentScope.coroutineContext[Job]))
    private val context = context.applicationContext
    private val requests = java.util.concurrent.CopyOnWriteArraySet<OpenVikingCancellationSource>()
    private val mutableState = MutableStateFlow(OpenVikingSettingsUiState())
    val uiState = mutableState.asStateFlow()
    private var state: OpenVikingSettingsUiState
        get() = mutableState.value
        set(value) { mutableState.value = value }

    fun start() {
        scope.launch {
            try {
                combine(
                    OpenVikingSettingsRepository.settingsFlow(),
                    SettingsDataStore.settingsFlow().map { it.memoryEnabled }.distinctUntilChanged(),
                    uiState.map { !it.dirty && !it.busy }.distinctUntilChanged(),
                ) { saved, parentEnabled, canApply -> Triple(saved, parentEnabled, canApply) }
                    .collectLatest { (saved, parentEnabled, canApply) ->
                        if (canApply && (!state.loaded || state.settings != saved)) {
                            val credential = if (!state.loaded || state.settings.secretRevision != saved.secretRevision) {
                                withContext(Dispatchers.IO) {
                                    OpenVikingSecretStore(context).credential(saved.secretRevision)
                                }
                            } else {
                                null
                            }
                            // A field can become dirty while the credential read is suspended.
                            if (!state.dirty && !state.busy) {
                                state = state.copy(
                                    settings = saved,
                                    apiKey = if (credential == null) state.apiKey
                                        else (credential as? OpenVikingCredentialState.Available)?.apiKey.orEmpty(),
                                    credentialUnavailable = credential?.let { it is OpenVikingCredentialState.Unavailable }
                                        ?: state.credentialUnavailable,
                                    loaded = true,
                                    numericDrafts = numbers(saved),
                                    parentMemoryEnabled = parentEnabled,
                                )
                            }
                        }
                        state = state.copy(parentMemoryEnabled = parentEnabled)
                    }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                success(R.string.openviking_operation_failed, error = true)
            }
        }
        scope.launch {
            OpenVikingSettingsRepository.settingsFlow()
                .map { saved -> runCatching { saved.connectionId() }.getOrNull() }
                .flowOn(Dispatchers.IO)
                .catch { failure ->
                    if (failure is CancellationException) throw failure
                    success(R.string.openviking_operation_failed, error = true)
                }
                .distinctUntilChanged()
                .collectLatest { connection ->
                    state = state.copy(status = OpenVikingLocalStatus())
                    try {
                        flow {
                            OpenVikingSettingsRepository.statusFlow(context, connection).collect { emit(it) }
                        }.flowOn(Dispatchers.IO).collect { state = state.copy(status = it) }
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                        success(R.string.openviking_operation_failed, error = true)
                    }
                }
        }
    }

    fun edit(transform: (OpenVikingSettings) -> OpenVikingSettings) {
        if (!state.loaded || state.busy) return
        state = state.copy(settings = transform(state.settings), dirty = true, message = null)
    }

    fun editKey(value: String) {
        if (!state.loaded || state.busy) return
        state = state.copy(apiKey = value, keyDirty = true, dirty = true, message = null)
    }

    fun editNumber(field: String, value: String) {
        if (!state.loaded || state.busy) return
        state = state.copy(numericDrafts = state.numericDrafts + (field to value), dirty = true, message = null)
    }

    fun setEnabled(enabled: Boolean) {
        if (!state.loaded || state.busy || enabled == state.settings.enabled) return
        if (enabled) {
            edit { it.copy(enabled = true) }
        } else {
            action {
                OpenVikingSettingsRepository.disable()
                withContext(Dispatchers.IO) { OpenVikingSyncScheduler.cancel(context) }
                state = state.copy(settings = state.settings.copy(enabled = false))
                success(R.string.openviking_disabled_saved)
            }
        }
    }

    private fun validatedDraft(): OpenVikingSettings {
        fun int(key: String): Int = state.numericDrafts[key]?.toIntOrNull() ?: throw OpenVikingValidationException(key)
        val score = state.numericDrafts["scoreThreshold"]?.toDoubleOrNull() ?: throw OpenVikingValidationException("scoreThreshold")
        return state.settings.copy(
            foregroundDeadlineMs = int("foregroundDeadlineMs"), recallMaxTokens = int("recallMaxTokens"),
            profileMaxTokens = int("profileMaxTokens"), scoreThreshold = score, dedupTurns = int("dedupTurns"),
            commitTokenThreshold = int("commitTokenThreshold"), commitTurnThreshold = int("commitTurnThreshold"),
            minCommitIntervalSeconds = int("minCommitIntervalSeconds"), idleCommitMinutes = int("idleCommitMinutes"),
        ).normalized().also { it.validate(requireCredential = false) }
    }

    fun setSoulPromptEnabled(enabled: Boolean) = edit { it.copy(soulPromptEnabled = enabled) }

    fun save() = action {
        val draft = validatedDraft()
        val saved = OpenVikingSettingsRepository.save(context, draft, if (state.keyDirty) state.apiKey else null)
        val credential = withContext(Dispatchers.IO) {
            OpenVikingSecretStore(context).credential(saved.secretRevision).also {
                OpenVikingSyncScheduler.cancel(context)
                OpenVikingSyncScheduler.request(context)
            }
        }
        state = state.copy(
            settings = saved, dirty = false, keyDirty = false, numericDrafts = numbers(saved),
            apiKey = (credential as? OpenVikingCredentialState.Available)?.apiKey.orEmpty(),
            credentialUnavailable = credential is OpenVikingCredentialState.Unavailable,
        )
        success(R.string.openviking_saved)
    }

    fun testConnection() = action {
        val draft = validatedDraft()
        val key = state.apiKey.trim()
        if (key.isBlank()) throw OpenVikingValidationException("apiKey")
        withClient(draft, key) { it.testConnection() }
        success(R.string.openviking_connection_ok)
    }

    fun syncNow() = action {
        if (state.dirty) { success(R.string.openviking_save_first, error = true); return@action }
        if (!state.parentMemoryEnabled) { success(R.string.openviking_status_parent_disabled, error = true); return@action }
        val saved = OpenVikingSettingsRepository.settings()
        if (!saved.enabled) { success(R.string.openviking_status_disabled, error = true); return@action }
        saved.validate()
        val credential = withContext(Dispatchers.IO) { OpenVikingSecretStore(context).credential(saved.secretRevision) }
        val key = (credential as? OpenVikingCredentialState.Available)?.apiKey ?: throw OpenVikingSecretsUnavailable()
        val coordinator = withContext(Dispatchers.IO) { syncCoordinator() }
        coordinator.resumeAfterConfigurationCheck(checkNotNull(saved.connectionId()))
        val outcome = withClient(saved, key) { coordinator.sync(saved, it, force = true) }
        withContext(Dispatchers.IO) { OpenVikingSyncScheduler.request(context) }
        success(when (outcome) {
            OpenVikingSyncOutcome.UNCERTAIN -> R.string.openviking_uncertain_help
            OpenVikingSyncOutcome.BUSY, OpenVikingSyncOutcome.WAITING -> R.string.openviking_sync_waiting
            OpenVikingSyncOutcome.PAUSED -> R.string.openviking_sync_paused
            else -> R.string.openviking_sync_checked
        })
    }

    fun refreshStatus() = action {
        // Room status is live. Sync performs only due task polls, never forcibly replays uncertain writes.
        if (!state.dirty && state.settings.enabled && state.parentMemoryEnabled) {
            val saved = OpenVikingSettingsRepository.settings()
            val credential = withContext(Dispatchers.IO) { OpenVikingSecretStore(context).credential(saved.secretRevision) }
            if (credential is OpenVikingCredentialState.Available) {
                val coordinator = withContext(Dispatchers.IO) { syncCoordinator() }
                withClient(saved, credential.apiKey) { coordinator.sync(saved, it, pollOnly = true) }
            }
        }
        success(R.string.openviking_status_refreshed)
    }

    fun clearKey() = action {
        cancelRequests()
        withContext(Dispatchers.IO) { OpenVikingSyncScheduler.cancel(context) }
        OpenVikingSettingsRepository.clearKey(context)
        val saved = OpenVikingSettingsRepository.settings()
        state = state.copy(apiKey = "", keyDirty = false, dirty = false, credentialUnavailable = false,
            settings = saved, numericDrafts = numbers(saved))
        success(R.string.openviking_key_cleared)
    }

    fun clearLocalCache() = action {
        cancelRequests()
        withContext(Dispatchers.IO) { OpenVikingSyncScheduler.cancel(context) }
        OpenVikingSettingsRepository.clearLocalState(context)
        val saved = OpenVikingSettingsRepository.settings()
        val credential = withContext(Dispatchers.IO) { OpenVikingSecretStore(context).credential(saved.secretRevision) }
        state = state.copy(settings = saved, dirty = false, keyDirty = false,
            numericDrafts = numbers(saved), credentialUnavailable = credential is OpenVikingCredentialState.Unavailable,
            apiKey = (credential as? OpenVikingCredentialState.Available)?.apiKey.orEmpty())
        success(R.string.openviking_local_cleared)
    }

    private fun action(block: suspend () -> Unit) {
        if (!state.loaded || state.busy) return
        state = state.copy(busy = true, message = null)
        scope.launch {
            try { block() }
            catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                val message = when (failure) {
                    is OpenVikingValidationException -> {
                        val resource = openVikingNumericFields.firstOrNull { it.first == failure.field }?.second ?: when (failure.field) {
                            "baseUrl" -> R.string.openviking_base_url
                            "actorPeer" -> R.string.openviking_actor_peer
                            "apiKey" -> R.string.openviking_api_key
                            else -> R.string.openviking_advanced
                        }
                        context.getString(R.string.openviking_invalid_field, context.getString(resource))
                    }
                    is OpenVikingApiException -> openVikingErrorText(context, failure.code.name)
                    is OpenVikingSecretsUnavailable -> context.getString(R.string.openviking_credentials_unavailable)
                    else -> context.getString(R.string.openviking_operation_failed)
                }
                state = state.copy(message = message, messageIsError = true)
            } finally { state = state.copy(busy = false) }
        }
    }

    private suspend fun <T> withClient(settings: OpenVikingSettings, key: String, block: suspend (OpenVikingHttpClient) -> T): T {
        val source = OpenVikingCancellationSource()
        requests.add(source)
        return try {
            withContext(Dispatchers.IO) {
                block(OpenVikingHttpClient(settings.baseUrl, key, settings.actorPeer,
                    settings.foregroundDeadlineMs.toLong(), source))
            }
        } finally { requests.remove(source) }
    }

    private fun success(resource: Int, error: Boolean = false) {
        state = state.copy(message = context.getString(resource), messageIsError = error)
    }

    private fun syncCoordinator() =
        OpenVikingSyncCoordinator(OpenVikingOutboxRepository(EtaDatabase.get(context), OpenVikingSecretStore(context)))

    private fun cancelRequests() { requests.forEach { it.cancel() } }

    fun close() {
        scope.cancel()
        cancelRequests()
        state = OpenVikingSettingsUiState()
    }

    companion object {
        private fun numbers(s: OpenVikingSettings): Map<String, String> = mapOf(
            "foregroundDeadlineMs" to s.foregroundDeadlineMs.toString(), "recallMaxTokens" to s.recallMaxTokens.toString(),
            "profileMaxTokens" to s.profileMaxTokens.toString(), "scoreThreshold" to s.scoreThreshold.toString(),
            "dedupTurns" to s.dedupTurns.toString(), "commitTokenThreshold" to s.commitTokenThreshold.toString(),
            "commitTurnThreshold" to s.commitTurnThreshold.toString(), "minCommitIntervalSeconds" to s.minCommitIntervalSeconds.toString(),
            "idleCommitMinutes" to s.idleCommitMinutes.toString(),
        )
    }
}
