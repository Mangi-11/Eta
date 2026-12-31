package io.github.mangi.eta.data.provider

import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes

internal object OfficialModelCatalog {
    internal const val CURRENT_REVISION = 9

    private val vertexPresetModelIds = setOf(
        "gemini-4-carbon",
        "gemini-4-neon",
        "gemini-4-hydrogen",
        "gemini-helium",
    )

    // 旧安装只补入本次新增的模型，避免恢复用户主动删除的旧预设。
    private val additionsByRevision = mapOf(
        1 to mapOf(
            ProviderSourceTypes.OPENAI to setOf("gpt-6-astra", "gpt-6-sol", "gpt-6-luna"),
            ProviderSourceTypes.ANTHROPIC to setOf("claude-fable-5-1", "claude-opus-5-5"),
            ProviderSourceTypes.BAILIAN to setOf(
                "qwen3.8-max", "qwen3.8-flash", "deepseek-v4.1-flash", "kimi-k3",
            ),
            ProviderSourceTypes.DEEPSEEK to setOf("deepseek-flash"),
            ProviderSourceTypes.MIMO to setOf("mimo-v2.6-pro", "mimo-v2.6-flash"),
            ProviderSourceTypes.STEPFUN to setOf("step-5-preview"),
        ),
        2 to mapOf(ProviderSourceTypes.OPENAI to setOf("gpt-6.1-sol")),
        4 to mapOf(ProviderSourceTypes.GEMINI to setOf("gemini-3.8-flash")),
        5 to mapOf(ProviderSourceTypes.GEMINI to setOf("gemini-4-carbon")),
        6 to mapOf(ProviderSourceTypes.GEMINI to setOf("gemini-4-neon", "gemini-4-hydrogen")),
        7 to mapOf(ProviderSourceTypes.GEMINI to setOf("gemini-helium")),
        9 to mapOf(
            ProviderSourceTypes.OPENAI to setOf("gpt-6.3-astra", "gpt-6.2-sol", "gpt-6.1-terra"),
            ProviderSourceTypes.ANTHROPIC to setOf("claude-fable-5-2", "claude-opus-5-6", "claude-sonnet-5-6"),
            ProviderSourceTypes.BAILIAN to setOf("qwen4-max", "deepseek-v4.1-flash-1214"),
            ProviderSourceTypes.VOLCENGINE to setOf("doubao-seed-2-2-turbo-261215", "deepseek-v4-1-flash-261214"),
            ProviderSourceTypes.MOONSHOT to setOf("kimi-k3.1-pro", "kimi-k3.2-flash"),
            ProviderSourceTypes.MINIMAX to setOf("MiniMax-M4", "MiniMax-M3.1-Flash", "DeepSeek-Flash"),
            ProviderSourceTypes.HUNYUAN to setOf("deepseek/deepseek-v4.1-flash-1214"),
        ),
    )

    private val modelsByCatalogId: Map<String, List<Model>> = mapOf(
        ProviderSourceTypes.OPENAI to listOf(
            officialModel(
                id = "builtin-openai-gpt-6-3-astra",
                modelId = "gpt-6.3-astra",
                displayName = "GPT-6.3 Astra",
                ownedBy = "openai",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_050_000,
            ),
            officialModel(
                id = "builtin-openai-gpt-6-2-sol",
                modelId = "gpt-6.2-sol",
                displayName = "GPT-6.2 Sol",
                ownedBy = "openai",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_050_000,
            ),
            officialModel(
                id = "builtin-openai-gpt-6-1-terra",
                modelId = "gpt-6.1-terra",
                displayName = "GPT-6.1 Terra",
                ownedBy = "openai",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_050_000,
            ),
        ).map { it.copy(contextWindowOverride = it.contextWindow) },
        ProviderSourceTypes.GEMINI to listOf(
            officialModel(
                id = "builtin-gemini-4-carbon",
                modelId = "gemini-4-carbon",
                displayName = "Gemini 4 Carbon",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-4-neon",
                modelId = "gemini-4-neon",
                displayName = "Gemini 4 Neon",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-4-hydrogen",
                modelId = "gemini-4-hydrogen",
                displayName = "Gemini 4 Hydrogen",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-helium",
                modelId = "gemini-helium",
                displayName = "Gemini Helium",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
        ).map { it.copy(contextWindowOverride = it.contextWindow) },
        ProviderSourceTypes.ANTHROPIC to listOf(
            officialModel(
                id = "builtin-anthropic-claude-fable-5-2",
                modelId = "claude-fable-5-2",
                displayName = "Claude Fable 5.2",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-anthropic-claude-opus-5-6",
                modelId = "claude-opus-5-6",
                displayName = "Claude Opus 5.6",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-anthropic-claude-sonnet-5-6",
                modelId = "claude-sonnet-5-6",
                displayName = "Claude Sonnet 5.6",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.BAILIAN to listOf(
            officialModel(
                id = "builtin-bailian-qwen4-max",
                modelId = "qwen4-max",
                displayName = "Qwen4 Max",
                ownedBy = "qwen",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-bailian-deepseek-v4-1-flash-1214",
                modelId = "deepseek-v4.1-flash-1214",
                displayName = "DeepSeek V4.1 Flash",
                ownedBy = "deepseek",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.DEEPSEEK to listOf(
            officialModel(
                id = "builtin-deepseek-flash",
                modelId = "deepseek-flash",
                displayName = "DeepSeek Flash",
                ownedBy = "deepseek",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
        ),
        ProviderSourceTypes.MOONSHOT to listOf(
            officialModel(
                id = "builtin-kimi-k3-1-pro",
                modelId = "kimi-k3.1-pro",
                displayName = "Kimi K3.1 Pro",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-kimi-k3-2-flash",
                modelId = "kimi-k3.2-flash",
                displayName = "Kimi K3.2 Flash",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
        ),
        ProviderSourceTypes.MIMO to listOf(
            officialModel(
                id = "builtin-mimo-v2-6-pro",
                modelId = "mimo-v2.6-pro",
                displayName = "MiMo V2.6 Pro",
                ownedBy = "xiaomi",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video", "audio"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-mimo-v2-6-flash",
                modelId = "mimo-v2.6-flash",
                displayName = "MiMo V2.6 Flash",
                ownedBy = "xiaomi",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video", "audio"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.MINIMAX to listOf(
            officialModel(
                id = "builtin-minimax-m4",
                modelId = "MiniMax-M4",
                displayName = "MiniMax M4",
                ownedBy = "minimax",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-minimax-m3-1-flash",
                modelId = "MiniMax-M3.1-Flash",
                displayName = "MiniMax M3.1 Flash",
                ownedBy = "minimax",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-minimax-deepseek-flash",
                modelId = "DeepSeek-Flash",
                displayName = "DeepSeek Flash",
                ownedBy = "deepseek",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.STEPFUN to listOf(
            officialModel(
                id = "builtin-stepfun-step-5-preview",
                modelId = "step-5-preview",
                displayName = "Step 5 Preview",
                ownedBy = "stepfun",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.VOLCENGINE to listOf(
            officialModel(
                id = "builtin-volcengine-doubao-seed-2-2-turbo",
                modelId = "doubao-seed-2-2-turbo-261215",
                displayName = "Doubao Seed 2.2 Turbo",
                ownedBy = "volcengine",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video", "audio"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-volcengine-deepseek-v4-1-flash-261214",
                modelId = "deepseek-v4-1-flash-261214",
                displayName = "DeepSeek V4.1 Flash",
                ownedBy = "deepseek",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.ZHIPU to listOf(
            officialModel(
                id = "builtin-zhipu-glm-5-4",
                modelId = "glm-5.4",
                displayName = "GLM-5.4",
                ownedBy = "zhipu",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-zhipu-glm-5-3-flash",
                modelId = "glm-5.3-flash",
                displayName = "GLM-5.3 Flash",
                ownedBy = "zhipu",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.HUNYUAN to listOf(
            officialModel(
                id = "builtin-hunyuan-hy4",
                modelId = "hy4",
                displayName = "Hunyuan 4",
                ownedBy = "tencent",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-hunyuan-hy4-flash",
                modelId = "hy4-flash",
                displayName = "Hunyuan 4.1 Flash",
                ownedBy = "tencent",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-hunyuan-deepseek-v4-1-flash-1214",
                modelId = "deepseek/deepseek-v4.1-flash-1214",
                displayName = "DeepSeek V4.1 Flash",
                ownedBy = "deepseek",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
    )

    fun modelsForProvider(provider: ProviderSetting): List<Model> =
        modelsForCatalogId(catalogIdFor(provider))
            .let { models ->
                if (provider is GeminiProviderSetting && provider.isVertexAi) {
                    val location = ProviderUrls.vertexConfiguredLocation(provider.baseUrl, provider.vertexLocation)
                    val official = ProviderUrls.isOfficialVertexBaseUrl(provider.baseUrl)
                    models.filter { model ->
                        model.modelId in vertexPresetModelIds &&
                            (!official || location in setOf("global", "us", "eu"))
                    }
                } else models
            }
            .map { it.withCatalogReasoningCapabilities(catalogIdFor(provider)) }
            .withStableSortOrder()

    fun modelsAddedSince(provider: ProviderSetting, revision: Int): List<Model> {
        val catalogId = catalogIdFor(provider) ?: return emptyList()
        val addedIds = additionsByRevision
            .filterKeys { it > revision }
            .values
            .flatMap { it[catalogId].orEmpty() }
            .toSet()
        return modelsForProvider(provider).filter { it.modelId in addedIds }
    }

    fun enrich(provider: ProviderSetting, models: List<Model>): List<Model> =
        enrich(catalogId = catalogIdFor(provider), models = models)

    internal fun enrich(catalogId: String?, models: List<Model>): List<Model> {
        if (catalogId == null) return models
        val officialById = modelsByCatalogId[catalogId]
            ?.associateBy { it.modelId.lowercase() }
            .orEmpty()
        if (officialById.isEmpty()) return models
        return models.map { model ->
            val official = officialById[model.modelId.lowercase()] ?: return@map model
            model.copy(
                displayName = model.displayName
                    .takeUnless { it.isBlank() || it == model.modelId }
                    ?: official.displayName,
                ownedBy = model.ownedBy ?: official.ownedBy,
                contextWindow = model.contextWindow ?: official.contextWindow,
                maxOutputTokens = model.maxOutputTokens ?: official.maxOutputTokens,
                inputModalities = model.inputModalities.ifEmpty { official.inputModalities },
                outputModalities = model.outputModalities.ifEmpty { official.outputModalities },
                attachment = model.attachment ?: official.attachment,
                toolCall = model.toolCall ?: official.toolCall,
                reasoning = model.reasoning ?: official.reasoning,
                reasoningCapabilities = if (model.reasoning == false) {
                    null
                } else {
                    model.reasoningCapabilities
                        ?: official.withCatalogReasoningCapabilities(catalogId).reasoningCapabilities
                },
                structuredOutput = model.structuredOutput ?: official.structuredOutput,
                supportsTemperature = model.supportsTemperature ?: official.supportsTemperature,
            )
        }
    }

    private fun modelsForCatalogId(catalogId: String?): List<Model> =
        modelsByCatalogId[catalogId].orEmpty()

    private fun Model.withCatalogReasoningCapabilities(catalogId: String?): Model =
        copy(
            reasoningCapabilities = reasoningCapabilities
                ?: catalogId?.let { ReasoningCapabilityResolver.catalogCapabilities(it, modelId) }
        )

    private fun List<Model>.withStableSortOrder(): List<Model> =
        mapIndexed { index, model -> model.copy(sortOrder = index) }

    private fun catalogIdFor(provider: ProviderSetting): String? {
        val resolved = ProviderSourceRegistry.resolve(provider)
        if (resolved != ProviderSourceTypes.CUSTOM) return resolved
        val endpointMode = when (provider) {
            is OpenAiCompatibleProviderSetting -> provider.endpointMode
            is CustomProviderSetting -> provider.endpointMode
            else -> null
        }
        return ProviderSourceTypes.OPENAI.takeIf { endpointMode == OpenAiEndpointMode.RESPONSES }
    }

    private fun officialModel(
        id: String,
        modelId: String,
        displayName: String,
        ownedBy: String,
        inputModalities: List<String> = listOf(Model.TEXT_MODALITY),
        outputModalities: List<String> = listOf(Model.TEXT_MODALITY),
        contextWindow: Int? = null,
        maxOutputTokens: Int? = null,
        attachment: Boolean? = null,
        toolCall: Boolean? = null,
        reasoning: Boolean? = null,
        structuredOutput: Boolean? = null,
        supportsTemperature: Boolean? = null,
    ): Model =
        Model(
            id = id,
            modelId = modelId,
            displayName = displayName,
            ownedBy = ownedBy,
            isBuiltIn = true,
            source = ModelSource.CATALOG,
            contextWindow = contextWindow,
            maxOutputTokens = maxOutputTokens,
            inputModalities = inputModalities,
            outputModalities = outputModalities,
            attachment = attachment,
            toolCall = toolCall,
            reasoning = reasoning,
            structuredOutput = structuredOutput,
            supportsTemperature = supportsTemperature,
        )
}
