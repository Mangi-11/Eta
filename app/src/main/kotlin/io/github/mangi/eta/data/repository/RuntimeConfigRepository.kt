package io.github.mangi.eta.data.repository

import android.content.SharedPreferences
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.datastore.SettingsDataStore
import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.GeminiEndpointMode
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.AssistantOverlaySettings
import io.github.mangi.eta.data.model.ConversationTitleSettings
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.StartupConversationMode
import io.github.mangi.eta.data.model.SubagentSettings
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.model.runtimeProviderType
import io.github.mangi.eta.data.model.selectedOrFirstModel
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import io.github.mangi.eta.data.provider.ProviderSourceRegistry
import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import io.github.mangi.eta.data.provider.ReasoningCapabilityResolver
import io.github.mangi.eta.data.provider.effectiveBaseUrlFor
import io.github.mangi.eta.data.provider.effectiveProtocolFor
import io.github.libxposed.service.XposedService
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object RuntimeConfigRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun selectedProviderIdFlow() = SettingsDataStore.selectedProviderIdFlow()

    fun selectedModelIdFlow() = SettingsDataStore.selectedModelIdFlow()

    fun cachedSelectedProviderId(): String? = SettingsDataStore.cachedSettingsOrNull()?.selectedProviderId

    fun cachedSelectedModelId(): String? = SettingsDataStore.cachedSettingsOrNull()?.selectedModelId

    fun startupConversationModeFlow() = SettingsDataStore.startupConversationModeFlow()

    fun cachedStartupConversationMode(): StartupConversationMode? =
        SettingsDataStore.cachedSettingsOrNull()?.startupConversationMode

    suspend fun startupConversationMode(): StartupConversationMode =
        SettingsDataStore.settings().startupConversationMode

    suspend fun setStartupConversationMode(mode: StartupConversationMode) {
        SettingsDataStore.setStartupConversationMode(mode)
    }

    fun subagentSettingsFlow() = SettingsDataStore.subagentSettingsFlow()

    suspend fun setSubagentSettings(settings: SubagentSettings) {
        SettingsDataStore.setSubagentSettings(settings)
    }

    fun conversationTitleSettingsFlow() = SettingsDataStore.conversationTitleSettingsFlow()

    suspend fun setConversationTitleSettings(settings: ConversationTitleSettings) {
        SettingsDataStore.setConversationTitleSettings(settings)
    }

    fun assistantOverlaySettingsFlow() = SettingsDataStore.assistantOverlaySettingsFlow()

    suspend fun setAssistantOverlaySettings(settings: AssistantOverlaySettings) {
        SettingsDataStore.setAssistantOverlaySettings(settings)
    }

    /**
     * 解析全局对话浮窗助手（电源键 / 系统助手入口）实际运行所用的模型与思考配置。
     *
     * 指定了独立浮窗模型且仍启用时优先使用，否则平滑回退到全局主模型；
     * 思考等级未显式指定时跟随全局默认思考开关与模型默认档位。
     */
    suspend fun assistantOverlayRuntimeConfig(): AgentModelClient.ModelConfig? {
        val settings = SettingsDataStore.assistantOverlaySettings()
        val customModelId = settings.modelId?.takeIf { it.isNotBlank() }
        val base = if (customModelId != null) {
            ProviderRepository.ensureBuiltInsMerged()
            ProviderRepository.allProviders().enabledModel(customModelId)?.let { (provider, model) ->
                buildRuntimeConfig(provider, model)
            }
        } else {
            null
        } ?: currentRuntimeConfig() ?: return null
        return applyAssistantOverlaySettings(base, settings)
    }

    internal fun applyAssistantOverlaySettings(
        base: AgentModelClient.ModelConfig,
        settings: AssistantOverlaySettings,
        defaultReasoningEffort: ReasoningEffort = Prefs.defaultReasoningEffort(),
    ): AgentModelClient.ModelConfig {
        val requestedEffort = settings.resolvedReasoningEffort ?: defaultReasoningEffort
        val capabilities = base.reasoningCapabilities
        val effort = when {
            capabilities != null -> capabilities.normalize(requestedEffort)
            requestedEffort == ReasoningEffort.OFF -> ReasoningEffort.OFF
            else -> base.effectiveReasoningEffort
        }
        return base.copy(
            thinkingEnabled = effort.enablesReasoning,
            reasoningEffort = effort,
        )
    }

    /**
     * 解析对话标题生成所用的模型与思考配置。
     *
     * 关闭自动标题时返回 `null`；若指定了独立标题模型且仍启用则优先使用，否则平滑回退到
     * 会话当前模型（或全局默认模型）。思考等级未显式指定时默认取最低可用档位以节省 Token。
     */
    suspend fun titleGeneratorConfig(
        conversationModelId: String? = null,
    ): AgentModelClient.ModelConfig? {
        val settings = SettingsDataStore.conversationTitleSettings()
        if (!settings.enabled) return null
        val customModelId = settings.modelId?.takeIf { it.isNotBlank() }
        val base = if (customModelId != null) {
            ProviderRepository.ensureBuiltInsMerged()
            ProviderRepository.allProviders().enabledModel(customModelId)?.let { (provider, model) ->
                buildRuntimeConfig(provider, model)
            }
        } else {
            null
        } ?: runtimeConfigFor(conversationModelId) ?: return null
        return applyTitleGenerationSettings(base, settings)
    }

    internal fun applyTitleGenerationSettings(
        base: AgentModelClient.ModelConfig,
        settings: ConversationTitleSettings,
    ): AgentModelClient.ModelConfig {
        val explicitEffort = settings.resolvedReasoningEffort
        val capabilities = base.reasoningCapabilities
        val effort = when {
            explicitEffort != null -> when {
                capabilities != null -> capabilities.normalize(explicitEffort)
                explicitEffort == ReasoningEffort.OFF -> ReasoningEffort.OFF
                else -> base.effectiveReasoningEffort
            }
            capabilities != null -> {
                val selectable = capabilities.selectableEfforts
                if (ReasoningEffort.OFF in selectable) {
                    ReasoningEffort.OFF
                } else {
                    selectable.filter { it != ReasoningEffort.DEFAULT }
                        .minByOrNull(ReasoningEffort::rank)
                        ?: ReasoningEffort.DEFAULT
                }
            }
            else -> base.effectiveReasoningEffort
        }
        return base.copy(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = false,
            deviceSensitiveReadTools = false,
            deviceSensitiveActionTools = false,
            subagentTools = false,
            hostedWebSearchEnabled = false,
            autoCompactionEnabled = false,
            thinkingEnabled = effort.enablesReasoning,
            reasoningEffort = effort,
        )
    }

    /**
     * 解析 Subagent 实际运行所用的模型配置与运行护栏。
     *
     * - `forked = true` 时强制复用 [primaryConfig]，确保继承的父会话历史前缀缓存与思考签名一致；
     * - `forked = false` 时若配置了工作模型（[SubagentSettings.modelId]）则路由至该模型，未配置或不可用时回退至主模型；
     * - 工具能力开关继承父请求，子分身的递归与写边界由执行器层拦截，保持系统提示与工具 Schema 前缀稳定。
     */
    suspend fun subagentSettings(): SubagentSettings = SettingsDataStore.subagentSettings()

    suspend fun subagentRuntimeConfig(
        primaryConfig: AgentModelClient.ModelConfig,
        forked: Boolean = false,
    ): AgentModelClient.ModelConfig {
        val settings = SettingsDataStore.subagentSettings()
        return resolveSubagentModelConfig(
            primaryConfig = primaryConfig,
            settings = settings,
            forked = forked,
            resolveModel = { targetModelId ->
                ProviderRepository.ensureBuiltInsMerged()
                ProviderRepository.allProviders().enabledModel(targetModelId)?.let { it.provider to it.model }
            },
        )
    }

    internal inline fun resolveSubagentModelConfig(
        primaryConfig: AgentModelClient.ModelConfig,
        settings: SubagentSettings,
        forked: Boolean = false,
        resolveModel: (String) -> Pair<ProviderSetting, Model>?,
    ): AgentModelClient.ModelConfig {
        if (forked) return primaryConfig
        val chosenPair = settings.modelId?.takeIf { it.isNotBlank() }?.let(resolveModel)
        val base = chosenPair?.let { (provider, model) ->
            buildRuntimeConfig(provider, model)
        } ?: primaryConfig

        val explicitEffort = settings.resolvedReasoningEffort
        val effort = when {
            explicitEffort != null -> {
                val capabilities = base.reasoningCapabilities
                when {
                    capabilities != null -> capabilities.normalize(explicitEffort)
                    explicitEffort == ReasoningEffort.OFF -> ReasoningEffort.OFF
                    else -> base.effectiveReasoningEffort
                }
            }
            chosenPair != null -> base.effectiveReasoningEffort
            else -> primaryConfig.effectiveReasoningEffort
        }
        return base.copy(
            // 保持与父请求相同的系统提示基线与能力目录开关，使同模型子分身共享完整请求前缀缓存。
            systemPrompt = if (chosenPair == null) primaryConfig.systemPrompt else base.systemPrompt,
            terminalTools = primaryConfig.terminalTools,
            browserTools = primaryConfig.browserTools,
            deviceDirectTools = primaryConfig.deviceDirectTools,
            deviceSensitiveReadTools = primaryConfig.deviceSensitiveReadTools,
            deviceSensitiveActionTools = primaryConfig.deviceSensitiveActionTools,
            subagentTools = primaryConfig.subagentTools,
            thinkingEnabled = effort.enablesReasoning,
            reasoningEffort = effort,
            autoCompactionEnabled = primaryConfig.autoCompactionEnabled,
        )
    }

    suspend fun selectedProvider(): ProviderSetting? {
        val settings = ProviderRepository.repairSelection()
        return settings.selectedProviderId?.let { ProviderRepository.providerById(it) }
    }

    suspend fun setSelectedProviderId(id: String?) {
        val settings = SettingsDataStore.settings()
        val provider = id?.let { ProviderRepository.providerById(it) }
            ?.takeIf { it.isEnabled }
        val activeModel = provider
            ?.takeIf { it.id == settings.selectedProviderId }
            ?.models
            ?.firstOrNull { it.id == settings.selectedModelId && it.isEnabled }
        val rememberedModelId = provider?.let {
            SettingsDataStore.selectedModelIdForProvider(it.id)
        }
        val model = activeModel ?: provider?.selectedOrFirstModel(rememberedModelId)
        SettingsDataStore.setSelection(
            providerId = provider?.id,
            modelId = model?.id,
        )
        ProviderRepository.repairSelection()
    }

    suspend fun setSelectedModelId(id: String?) {
        val provider = id?.let { ProviderRepository.providerByModelId(it) }
            ?.takeIf { it.isEnabled }
        val model = provider?.models?.firstOrNull { it.id == id && it.isEnabled }
        SettingsDataStore.setSelection(
            providerId = provider?.id,
            modelId = model?.id,
        )
        ProviderRepository.repairSelection()
    }

    suspend fun currentRuntimeConfig(): AgentModelClient.ModelConfig? {
        ProviderRepository.ensureBuiltInsMerged()
        val settings = ProviderRepository.repairSelection()
        val provider = settings.selectedProviderId?.let { ProviderRepository.providerById(it) } ?: return null
        val model = provider.selectedOrFirstModel(settings.selectedModelId) ?: return null
        return buildRuntimeConfig(provider, model)
    }

    /** 会话绑定的模型仍可用时使用它，否则回落到默认模型。 */
    suspend fun runtimeConfigFor(modelId: String?): AgentModelClient.ModelConfig? {
        ProviderRepository.ensureBuiltInsMerged()
        ProviderRepository.allProviders().enabledModel(modelId)?.let { (provider, model) ->
            return buildRuntimeConfig(provider, model)
        }
        return currentRuntimeConfig()
    }

    suspend fun oauthRuntimeConfigFor(
        providerId: String,
        authMode: String,
        modelName: String,
    ): AgentModelClient.ModelConfig? {
        if (!ProviderAuthModes.isOAuth(authMode)) return null
        val provider = ProviderRepository.providerById(providerId)
            ?.takeIf { it.isEnabled && it.authMode == authMode } ?: return null
        val model = provider.models.firstOrNull { it.isEnabled && it.modelId == modelName } ?: return null
        return buildRuntimeConfig(provider, model)
    }

    suspend fun syncToRemotePreferences(service: XposedService?): Boolean {
        val prefs = Prefs.remotePreferencesForUi(service) ?: return false
        val config = currentRuntimeConfig() ?: return clearRuntimeConfig(prefs)
        return writeRuntimeConfig(prefs, config)
    }

    suspend fun ensureDefaults(service: XposedService?) {
        ProviderRepository.ensureBuiltInsMerged()
        ProviderRepository.repairSelection()
        syncToRemotePreferences(service)
    }

    fun runtimeConfigJson(config: AgentModelClient.ModelConfig): String =
        json.encodeToString(if (config.authMode == ProviderAuthModes.API_KEY) config else config.copy(apiKey = ""))

    fun buildRuntimeConfig(provider: ProviderSetting, model: Model): AgentModelClient.ModelConfig {
        val systemPrompt = provider.systemPrompt.orEmpty().trim()
        val effectiveProtocol = provider.effectiveProtocolFor(model)
        val effectiveBaseUrl = provider.effectiveBaseUrlFor(model)
        val sourceType = resolveSourceType(provider, effectiveProtocol, effectiveBaseUrl)
        val reasoningCapabilities = reasoningCapabilities(provider, model)
        return AgentModelClient.ModelConfig(
            providerId = provider.id,
            providerName = provider.name,
            providerType = effectiveProtocol.runtimeProviderType,
            providerSourceType = sourceType,
            baseUrl = effectiveBaseUrl,
            apiKey = provider.apiKey.trim().takeIf { provider.authMode == ProviderAuthModes.API_KEY }.orEmpty(),
            authMode = provider.authMode,
            model = model.modelId.trim(),
            modelDisplayName = model.displayName.trim(),
            contextWindow = model.effectiveContextWindow,
            maxOutputTokens = model.effectiveMaxOutputTokens,
            supportsImageInput = !model.isKnownTextOnly,
            supportsTemperature = model.supportsTemperature,
            reasoningReplayField = model.normalizedReasoningField,
            autoCompactionEnabled = Prefs.isEnabled(Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED),
            subagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
            systemPrompt = systemPrompt,
            anthropicVersion = (provider as? AnthropicProviderSetting)?.anthropicVersion
                ?: AnthropicProviderSetting.DEFAULT_ANTHROPIC_VERSION,
            openAiEndpointMode = if (effectiveProtocol.isOpenAi) effectiveProtocol.openAiEndpointMode else "",
            geminiEndpointMode = if (effectiveProtocol.isGemini) {
                effectiveProtocol.geminiEndpointMode
            } else {
                GeminiEndpointMode.AI_STUDIO
            },
            vertexProject = (provider as? GeminiProviderSetting)?.vertexProject?.trim().orEmpty(),
            vertexLocation = (provider as? GeminiProviderSetting)?.vertexLocation?.trim()
                ?.ifBlank { GeminiProviderSetting.DEFAULT_VERTEX_LOCATION }
                ?: GeminiProviderSetting.DEFAULT_VERTEX_LOCATION,
            hostedWebSearchEnabled = provider.hostedWebSearchEnabled && effectiveProtocol.supportsHostedWebSearch,
            thinkingEnabled = reasoningCapabilities != null,
            reasoningEffort = reasoningCapabilities?.let { ReasoningEffort.DEFAULT }
                ?: ReasoningEffort.OFF,
            reasoningCapabilities = reasoningCapabilities,
            customHeaders = provider.customHeaders + model.customHeaders,
            customBody = provider.customBody + model.customBody,
        )
    }

    fun reasoningCapabilities(provider: ProviderSetting, model: Model): ModelReasoningCapabilities? {
        val effectiveProtocol = provider.effectiveProtocolFor(model)
        if (effectiveProtocol.isGemini) {
            if (effectiveProtocol.isVertexAi) return GeminiModelCapabilities.resolveVertexReasoning(model)
            if (effectiveProtocol == ApiProtocol.GEMINI_GENERATE_CONTENT) {
                return GeminiModelCapabilities.resolveGenerateContentReasoning(model)
            }
            return GeminiModelCapabilities.resolveReasoning(model)
        }
        val effectiveBaseUrl = provider.effectiveBaseUrlFor(model)
        val sourceType = resolveSourceType(provider, effectiveProtocol, effectiveBaseUrl)
        val inferOpenAiCatalog = sourceType == ProviderSourceTypes.CUSTOM &&
            effectiveProtocol == ApiProtocol.OPENAI_RESPONSES
        return ReasoningCapabilityResolver.resolve(
            sourceType = if (inferOpenAiCatalog) ProviderSourceTypes.OPENAI else sourceType,
            model = model,
            inferExactCatalogModel = inferOpenAiCatalog,
        )
    }

    private fun resolveSourceType(
        provider: ProviderSetting,
        effectiveProtocol: ApiProtocol,
        effectiveBaseUrl: String,
    ): String = ProviderConnectionProfile.forAuthMode(provider.authMode)?.sourceType
        ?: ProviderSourceRegistry.resolve(
            providerId = provider.id,
            sourceType = provider.sourceType.takeUnless {
                effectiveProtocol.runtimeProviderType != provider.runtimeProviderType
            },
            baseUrl = effectiveBaseUrl,
            providerType = effectiveProtocol.runtimeProviderType,
        )

    private fun writeRuntimeConfig(
        prefs: SharedPreferences,
        config: AgentModelClient.ModelConfig,
    ): Boolean =
        runCatching {
            prefs.edit()
                .putString(Prefs.Keys.AGENT_RUNTIME_CONFIG_JSON, runtimeConfigJson(config))
                .commit()
        }.getOrDefault(false)

    private fun clearRuntimeConfig(prefs: SharedPreferences): Boolean =
        runCatching {
            prefs.edit()
                .remove(Prefs.Keys.AGENT_RUNTIME_CONFIG_JSON)
                .commit()
        }.getOrDefault(false)
}
