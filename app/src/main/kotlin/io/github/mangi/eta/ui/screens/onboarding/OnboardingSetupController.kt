package io.github.mangi.eta.ui.screens.onboarding

import android.content.Context
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.agent.terminal.LinuxDistribution
import io.github.mangi.eta.agent.terminal.LinuxExecutionBackend
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentInstaller
import io.github.mangi.eta.agent.terminal.linux.AlpineEnvironmentState
import io.github.mangi.eta.agent.terminal.linux.AlpineInstallResult
import io.github.mangi.eta.agent.terminal.linux.DebianEnvironmentInstaller
import io.github.mangi.eta.agent.terminal.linux.DebianEnvironmentState
import io.github.mangi.eta.agent.terminal.linux.DebianInstallResult
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.selectedOrFirstModel
import io.github.mangi.eta.data.model.withApiKey
import io.github.mangi.eta.data.model.withEnabled
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.LinuxEnvironmentSettingsRepository
import io.github.mangi.eta.data.repository.ProviderCredentialRepository
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.ui.app.AUTOSTART_PERMISSION_ITEM_ID
import io.github.mangi.eta.ui.app.launchForegroundExecution
import io.github.mangi.eta.ui.model.LOCAL_NETWORK_PERMISSION_ITEM_ID
import io.github.mangi.eta.ui.model.PermissionGroupUi
import io.github.mangi.eta.ui.model.PermissionHealthItemUi
import io.github.mangi.eta.ui.model.PermissionStatusUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class OnboardingStep {
    MODEL,
    PERMISSIONS,
    LINUX,
}

internal enum class OnboardingProviderPreset(
    val providerId: String?,
    val sourceType: String,
    val displayName: String,
) {
    DEEPSEEK(BuiltinProviders.DEEPSEEK_ID, ProviderSourceTypes.DEEPSEEK, "DeepSeek"),
    OPENAI(BuiltinProviders.OPENAI_ID, ProviderSourceTypes.OPENAI, "OpenAI"),
    GEMINI(BuiltinProviders.GEMINI_ID, ProviderSourceTypes.GEMINI, "Gemini"),
    ANTHROPIC(BuiltinProviders.ANTHROPIC_ID, ProviderSourceTypes.ANTHROPIC, "Anthropic"),
    KIMI(BuiltinProviders.KIMI_ID, ProviderSourceTypes.MOONSHOT, "Kimi"),
    CUSTOM(null, ProviderSourceTypes.CUSTOM, ""),
}

internal val ONBOARDING_CUSTOM_PROTOCOLS: List<ApiProtocol> = listOf(
    ApiProtocol.ANTHROPIC_MESSAGES,
    ApiProtocol.OPENAI_RESPONSES,
    ApiProtocol.OPENAI_CHAT_COMPLETIONS,
    ApiProtocol.GEMINI_INTERACTIONS,
    ApiProtocol.GEMINI_GENERATE_CONTENT,
)

internal sealed interface OnboardingModelSaveResult {
    data object Skipped : OnboardingModelSaveResult
    data object Saved : OnboardingModelSaveResult
    data object InvalidBaseUrl : OnboardingModelSaveResult
    data object Failed : OnboardingModelSaveResult
}

internal val ONBOARDING_CORE_PERMISSION_IDS: List<String> = listOf(
    "notifications",
    "background",
    AUTOSTART_PERMISSION_ITEM_ID,
    "overlay",
    "accessibility",
    "exact_alarm",
)

internal val ONBOARDING_EXTRA_PERMISSION_IDS: List<String> = listOf(
    "root",
    "all_files",
    "app_list",
    "microphone",
    "calendar",
    "location",
    "notification_history",
    "usage_access",
    "notification_policy",
    LOCAL_NETWORK_PERMISSION_ITEM_ID,
)

internal fun selectOnboardingCorePermissions(
    items: List<PermissionHealthItemUi>,
    autostartVisited: Boolean,
    autostartTitle: String,
    autostartSummary: String,
): List<PermissionHealthItemUi> {
    val byId = items.associateBy(PermissionHealthItemUi::id)
    val autostartItem = PermissionHealthItemUi(
        id = AUTOSTART_PERMISSION_ITEM_ID,
        title = autostartTitle,
        summary = autostartSummary,
        status = if (autostartVisited) PermissionStatusUi.Available else PermissionStatusUi.Missing,
        primaryActionLabel = null,
        group = PermissionGroupUi.Core,
    )
    return ONBOARDING_CORE_PERMISSION_IDS.mapNotNull { id ->
        if (id == AUTOSTART_PERMISSION_ITEM_ID) autostartItem else byId[id]
    }
}

internal fun selectOnboardingExtraPermissions(
    items: List<PermissionHealthItemUi>,
): List<PermissionHealthItemUi> {
    val byId = items.associateBy(PermissionHealthItemUi::id)
    return ONBOARDING_EXTRA_PERMISSION_IDS.mapNotNull(byId::get)
}

internal fun nextPendingPermissionId(
    items: List<PermissionHealthItemUi>,
): String? = items.firstOrNull { it.status != PermissionStatusUi.Available }?.id

internal fun hasExistingUserConfiguration(
    providers: List<ProviderSetting>,
    hasOAuthAccount: (ProviderSetting) -> Boolean,
): Boolean = providers.any { provider ->
    provider.apiKey.isNotBlank() ||
        (ProviderAuthModes.isOAuth(provider.authMode) && hasOAuthAccount(provider))
}

internal fun normalizeCustomBaseUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
    return withScheme.toHttpUrlOrNull()?.toString()?.trimEnd('/')
}

internal fun deriveCustomProviderName(normalizedBaseUrl: String, fallbackName: String): String {
    val host = normalizedBaseUrl.toHttpUrlOrNull()?.host.orEmpty()
    val simplified = host
        .removePrefix("api.")
        .substringBefore('.')
        .takeIf { it.isNotBlank() }
    return simplified?.replaceFirstChar { it.uppercaseChar() } ?: fallbackName
}

/**
 * 首次启动判定：若此前已完成引导或已配置任意模型凭据（老用户覆盖升级），则静默跳过引导。
 */
internal suspend fun resolveInitialOnboardingRequired(): Boolean {
    if (SettingsDataStore.onboardingCompleted()) return false
    ProviderRepository.ensureBuiltInsMerged()
    val providers = ProviderRepository.allProviders()
    val alreadyConfigured = hasExistingUserConfiguration(providers) { provider ->
        runCatching { ProviderCredentialRepository.account(provider.id, provider.authMode) != null }
            .getOrDefault(false)
    }
    if (alreadyConfigured) {
        SettingsDataStore.setOnboardingCompleted(true)
        return false
    }
    return true
}

internal fun buildCustomProviderSetting(
    id: String,
    protocol: ApiProtocol,
    name: String,
    baseUrl: String,
    apiKey: String,
    models: List<Model>,
): ProviderSetting = when {
    protocol.isAnthropic -> AnthropicProviderSetting(
        id = id,
        name = name,
        baseUrl = baseUrl,
        sourceType = ProviderSourceTypes.CUSTOM,
        apiKey = apiKey,
        isEnabled = true,
        isBuiltIn = false,
        models = models,
    )

    protocol.isGemini -> GeminiProviderSetting(
        id = id,
        name = name,
        baseUrl = baseUrl,
        sourceType = ProviderSourceTypes.CUSTOM,
        apiKey = apiKey,
        isEnabled = true,
        isBuiltIn = false,
        models = models,
        endpointMode = protocol.geminiEndpointMode,
    )

    else -> OpenAiCompatibleProviderSetting(
        id = id,
        name = name,
        baseUrl = baseUrl,
        sourceType = ProviderSourceTypes.CUSTOM,
        apiKey = apiKey,
        isEnabled = true,
        isBuiltIn = false,
        models = models,
        endpointMode = protocol.openAiEndpointMode,
    )
}

internal suspend fun saveOnboardingProvider(
    preset: OnboardingProviderPreset,
    apiKey: String,
    customProtocol: ApiProtocol,
    customBaseUrl: String,
    customModelId: String,
    customFallbackName: String,
): OnboardingModelSaveResult {
    val trimmedKey = apiKey.trim()
    if (trimmedKey.isEmpty()) return OnboardingModelSaveResult.Skipped

    return withContext(Dispatchers.IO) {
        try {
            ProviderRepository.ensureBuiltInsMerged()
            val providerId = preset.providerId
            if (providerId != null) {
                val existing = ProviderRepository.providerById(providerId)
                    ?: return@withContext OnboardingModelSaveResult.Failed
                val updated = existing.withApiKey(trimmedKey).withEnabled(true)
                ProviderRepository.updateProvider(updated)
                val selectedModel = updated.selectedOrFirstModel(
                    SettingsDataStore.selectedModelIdForProvider(updated.id),
                )
                SettingsDataStore.setSelection(updated.id, selectedModel?.id)
                OnboardingModelSaveResult.Saved
            } else {
                val normalizedUrl = normalizeCustomBaseUrl(customBaseUrl)
                    ?: return@withContext OnboardingModelSaveResult.InvalidBaseUrl
                val trimmedModelId = customModelId.trim()
                val initialModels = if (trimmedModelId.isNotEmpty()) {
                    listOf(
                        Model(
                            id = ProviderRepository.newId(),
                            modelId = trimmedModelId,
                            displayName = trimmedModelId,
                            isEnabled = true,
                            isBuiltIn = false,
                            sortOrder = 0,
                            source = ModelSource.MANUAL,
                        ),
                    )
                } else {
                    emptyList()
                }
                val created = ProviderRepository.addProvider(
                    buildCustomProviderSetting(
                        id = ProviderRepository.newId(),
                        protocol = customProtocol,
                        name = deriveCustomProviderName(normalizedUrl, customFallbackName),
                        baseUrl = normalizedUrl,
                        apiKey = trimmedKey,
                        models = initialModels,
                    ),
                )
                SettingsDataStore.setSelection(created.id, created.selectedOrFirstModel(null)?.id)
                OnboardingModelSaveResult.Saved
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AndroidAgentLogger.warn("Onboarding provider save failed: type=${error.safeLogType()}")
            OnboardingModelSaveResult.Failed
        }
    }
}

internal suspend fun detectInstalledLinuxDistributions(
    context: Context,
): Set<LinuxDistribution> = withContext(Dispatchers.IO) {
    val appContext = context.applicationContext
    buildSet {
        if (AlpineEnvironmentInstaller(appContext).status().state != AlpineEnvironmentState.NOT_INSTALLED) {
            add(LinuxDistribution.ALPINE)
        }
        if (DebianEnvironmentInstaller(appContext).status().state != DebianEnvironmentState.NOT_INSTALLED) {
            add(LinuxDistribution.DEBIAN)
        }
    }
}

/**
 * 在应用级作用域后台准备所选 Linux 发行版，引导结束后不中断安装流程。
 */
internal fun launchOnboardingLinuxInstall(
    context: Context,
    distribution: LinuxDistribution,
) {
    val appContext = context.applicationContext
    val scope = (appContext as? EtaApp)?.container?.applicationScope ?: return
    val backend = LinuxEnvironmentSettingsRepository.backend(appContext, distribution)
    val installBlock: suspend () -> Unit = {
        try {
            LinuxEnvironmentSettingsRepository.select(distribution)
            when (distribution) {
                LinuxDistribution.ALPINE -> {
                    val installer = AlpineEnvironmentInstaller(appContext)
                    val baseState = installer.status().state
                    val baseOk = if (baseState == AlpineEnvironmentState.NOT_INSTALLED) {
                        val result = installer.installBase()
                        result is AlpineInstallResult.BaseInstalled || result is AlpineInstallResult.AlreadyReady
                    } else {
                        true
                    }
                    if (baseOk && installer.status().state != AlpineEnvironmentState.READY) {
                        installer.installTools()
                    }
                }

                LinuxDistribution.DEBIAN -> {
                    val installer = DebianEnvironmentInstaller(appContext)
                    val baseState = installer.status().state
                    val baseOk = if (baseState == DebianEnvironmentState.NOT_INSTALLED) {
                        val result = installer.installBase()
                        result is DebianInstallResult.BaseInstalled || result is DebianInstallResult.AlreadyReady
                    } else {
                        true
                    }
                    if (baseOk && installer.status().state != DebianEnvironmentState.READY) {
                        installer.installTools()
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AndroidAgentLogger.warn("Onboarding Linux install failed: type=${error.safeLogType()}")
        }
    }

    if (backend == LinuxExecutionBackend.PROOT) {
        scope.launchForegroundExecution(
            context = appContext,
            onUnavailable = {
                AndroidAgentLogger.warn("Onboarding Linux foreground execution unavailable")
            },
            block = installBlock,
        )
    } else {
        scope.launch { installBlock() }
    }
}
