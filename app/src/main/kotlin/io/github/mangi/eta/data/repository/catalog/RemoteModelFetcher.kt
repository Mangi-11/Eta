package io.github.mangi.eta.data.repository.catalog

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.auth.ProviderAuthException
import io.github.mangi.eta.agent.auth.ProviderCredentialBinding
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AuthorizedProviderHttp
import io.github.mangi.eta.agent.model.provider.ProviderRequestHeaders
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.provider.OfficialModelCatalog
import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import io.github.mangi.eta.data.repository.ProviderCredentialRepository

internal object RemoteModelFetcher {
    private const val MAX_CATALOG_BYTES = 4 * 1024 * 1024L
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetch(provider: ProviderSetting): Result<List<Model>> =
        fetchCatalog(provider).map(RemoteModelCatalog::models)

    suspend fun fetchCatalog(provider: ProviderSetting): Result<RemoteModelCatalog> =
        fetchCatalog(provider, AgentHttpClient.client, StoredCredentials)

    suspend fun testVertexConnection(
        provider: GeminiProviderSetting,
        client: OkHttpClient = AgentHttpClient.client,
        preferredModelId: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val controller = AgentRunController()
            continuation.invokeOnCancellation { controller.cancel() }
            try {
                controller.throwIfCancelled()
                val result = GeminiModelCatalog.testVertexConnection(provider, client, controller, preferredModelId)
                controller.throwIfCancelled()
                continuation.resume(Result.success(result))
            } catch (cancelled: CancellationException) {
                continuation.cancel(cancelled)
            } catch (cancelled: AgentRunCancelledException) {
                continuation.cancel(
                    CancellationException(
                        AppStrings.get(
                            R.string.repo_err_connection_test_cancelled,
                            "连接测试已取消",
                        ),
                        cancelled,
                    ),
                )
            } catch (failure: Exception) {
                continuation.resume(Result.failure(failure))
            }
        }
    }

    internal suspend fun fetchCatalog(
        provider: ProviderSetting,
        client: OkHttpClient,
        credentials: Credentials,
    ): Result<RemoteModelCatalog> = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val controller = AgentRunController()
            continuation.invokeOnCancellation { controller.cancel() }
            try {
                controller.throwIfCancelled()
                val profile = ProviderConnectionProfile.forAuthMode(provider.authMode)
                val binding = profile?.let { credentials.binding(provider.id, provider.authMode) }
                val fetched = when {
                    provider is GeminiProviderSetting -> GeminiModelCatalog.fetch(
                        provider, controller, maxBytes = MAX_CATALOG_BYTES,
                    ) { request, maxBytes ->
                        executeJson(request, provider, controller, client, credentials, maxBytes)
                    }
                    profile == null && provider is AnthropicProviderSetting -> fetchAnthropic(provider, controller, client, credentials)
                    else -> fetchOpenAiCompatible(provider, controller, client, credentials)
                }
                val models = if (profile == ProviderConnectionProfile.OPENAI_CODEX) fetched else fetched.filter(::isChatCapableModel)
                controller.throwIfCancelled()
                if (binding != null && !credentials.isCurrent(binding)) {
                    throw ProviderAuthException(
                        "oauth_session_changed",
                        AppStrings.get(
                            R.string.repo_err_oauth_account_changed_refetch,
                            "登录账号已变更，请重新拉取模型",
                        ),
                    )
                }
                continuation.resume(Result.success(RemoteModelCatalog(models, provider, binding)))
            } catch (cancelled: CancellationException) {
                continuation.cancel(cancelled)
            } catch (cancelled: AgentRunCancelledException) {
                continuation.cancel(
                    CancellationException(
                        AppStrings.get(
                            R.string.repo_err_catalog_fetch_cancelled,
                            "模型目录读取已取消",
                        ),
                        cancelled,
                    ),
                )
            } catch (failure: Exception) {
                continuation.resume(Result.failure(failure))
            }
        }
    }

    internal interface Credentials {
        fun binding(providerId: String, authMode: String): ProviderCredentialBinding
        fun isCurrent(binding: ProviderCredentialBinding): Boolean
        fun accessToken(providerId: String, authMode: String, controller: AgentRunController, rejected: String?): String
    }

    private object StoredCredentials : Credentials {
        override fun binding(providerId: String, authMode: String) = ProviderCredentialRepository.binding(providerId, authMode)
        override fun isCurrent(binding: ProviderCredentialBinding) = ProviderCredentialRepository.isCurrent(binding)
        override fun accessToken(providerId: String, authMode: String, controller: AgentRunController, rejected: String?) =
            ProviderCredentialRepository.accessToken(providerId, authMode, controller, rejected)
    }

    internal fun parseOpenAiModels(body: String): List<Model> =
        modelArray(body, "data").map { element ->
            element.jsonObjectOrNull()?.toModel(defaultOwnedBy = null)
                ?: error(
                    AppStrings.get(
                        R.string.repo_err_provider_catalog_invalid_entry,
                        "服务商模型目录包含无效模型项",
                    ),
                )
        }

    internal fun parseCodexModels(body: String): List<Model> = CodexModelCatalog.parse(modelArray(body, "models"))

    internal fun parseGrokModels(body: String, onUnsupportedProtocols: (Int) -> Unit = {}): List<Model> =
        GrokModelCatalog.parse(
            entries = modelArray(body, "data"),
            decode = { requireNotNull(it.toModel(defaultOwnedBy = "xai")) },
            onUnsupportedProtocols = onUnsupportedProtocols,
        )

    internal fun parseAnthropicModels(body: String): List<Model> =
        modelArray(body, "data").map { element ->
            element.jsonObjectOrNull()?.toAnthropicModel()
                ?: error(
                    AppStrings.get(
                        R.string.repo_err_anthropic_catalog_invalid_entry,
                        "Anthropic 模型目录包含无效模型项",
                    ),
                )
        }

    private fun modelArray(body: String, field: String): JsonArray {
        val root = try {
            json.parseToJsonElement(body).jsonObjectOrNull()
        } catch (_: SerializationException) {
            error(
                AppStrings.get(
                    R.string.repo_err_provider_catalog_invalid_json,
                    "服务商模型目录不是有效的 JSON",
                ),
            )
        }
            ?: error(
                AppStrings.get(
                    R.string.repo_err_provider_catalog_invalid_format,
                    "服务商模型目录格式无效",
                ),
            )
        require(root["error"] == null || root["error"] == JsonNull) {
            AppStrings.get(
                R.string.repo_err_provider_catalog_error,
                "服务商返回了模型目录错误",
            )
        }
        return root[field]?.jsonArrayOrNull() ?: error(
            AppStrings.get(
                R.string.repo_err_provider_catalog_missing_list,
                "服务商模型目录缺少 %1\$s 列表",
                field,
            ),
        )
    }

    private fun fetchOpenAiCompatible(
        provider: ProviderSetting,
        controller: AgentRunController,
        client: OkHttpClient,
        credentials: Credentials,
        baseUrlOverride: String? = null,
    ): List<Model> {
        val profile = ProviderConnectionProfile.forAuthMode(provider.authMode)
        val baseUrl = baseUrlOverride ?: profile?.baseUrl ?: provider.baseUrl
        val request = Request.Builder()
            .url(profile?.modelsUrl ?: ProviderUrls.openAiModelsUrl(baseUrl))
            .headers(
                okhttp3.Headers.Builder()
                    .add("Accept", "application/json")
                    .apply {
                        if (profile == null && provider.apiKey.isNotBlank()) {
                            add("Authorization", "Bearer ${provider.apiKey}")
                        }
                        ProviderRequestHeaders.mergeInto(
                            this, baseUrl, provider.customHeaders, authMode = provider.authMode,
                        )
                    }
                    .build()
            )
            .get()
            .build()
        val body = executeJson(request, provider, controller, client, credentials)
        return when (profile) {
            ProviderConnectionProfile.OPENAI_CODEX -> parseCodexModels(body)
            ProviderConnectionProfile.XAI_GROK -> parseGrokModels(body) { count ->
                AndroidAgentLogger.info("Provider catalog skipped unsupported protocols: count=$count")
            }
            else -> OfficialModelCatalog.enrich(provider, parseOpenAiModels(body))
        }
    }

    internal fun fetchAnthropic(
        provider: AnthropicProviderSetting,
        controller: AgentRunController,
        client: OkHttpClient,
        credentials: Credentials,
        fallbackBaseUrlResolver: (AnthropicProviderSetting) -> String? = BuiltinProviders::openAiModelsFallbackBaseUrl,
    ): List<Model> {
        val request = Request.Builder()
            .url(ProviderUrls.anthropicModelsUrl(provider.baseUrl))
            .headers(
                okhttp3.Headers.Builder()
                    .add("Accept", "application/json")
                    .add("anthropic-version", provider.anthropicVersion)
                    .apply {
                        if (provider.apiKey.isNotBlank()) {
                            add("x-api-key", provider.apiKey)
                        }
                        ProviderRequestHeaders.mergeInto(this, provider.baseUrl, provider.customHeaders)
                    }
                    .build()
            )
            .get()
            .build()
        val body = try {
            executeJson(request, provider, controller, client, credentials)
        } catch (failure: AgentModelFailure) {
            val fallbackBaseUrl = fallbackBaseUrlResolver(provider)?.takeIf { failure.code == "HTTP_404" }
                ?: throw failure
            // 仅在内置官方 Anthropic 路径明确返回 404 时，于同主机 OpenAI 兼容端点补拉模型目录。
            return fetchOpenAiCompatible(
                provider = provider,
                controller = controller,
                client = client,
                credentials = credentials,
                baseUrlOverride = fallbackBaseUrl,
            )
        }
        return OfficialModelCatalog.enrich(provider, parseAnthropicModels(body))
    }

    private fun executeJson(
        request: Request,
        provider: ProviderSetting,
        controller: AgentRunController,
        client: OkHttpClient,
        credentials: Credentials,
        maxBytes: Long = MAX_CATALOG_BYTES,
    ): String = AuthorizedProviderHttp.execute(
        client = client,
        providerId = provider.id,
        authMode = provider.authMode,
        request = request,
        controller = controller,
        accessToken = credentials::accessToken,
    ) { response ->
        if (!response.isSuccessful) {
            throw AgentModelFailure.http(response.code, response.peekBody(16_384).string())
        }
        val body = response.peekBody(maxBytes + 1).bytes()
        require(body.size <= maxBytes) {
            AppStrings.get(
                R.string.repo_err_provider_catalog_size_limit,
                "服务商模型目录超过大小限制",
            )
        }
        body.toString(Charsets.UTF_8)
    }

    /**
     * 判断远端目录中的模型是否可用于 Agent 对话。
     *
     * OpenAI 兼容平台的 /models 会混入语音识别、语音合成、图像/视频生成、
     * embedding、rerank 等非对话模型（例如阿里百炼一次返回数百个）。这些模型
     * 无法参与 Agent 的文本工具调用循环，拉取时按 id 命名特征与输出模态过滤掉。
     */
    internal fun isChatCapableModel(model: Model): Boolean {
        if (model.outputModalities.isNotEmpty() &&
            model.outputModalities.none { it.equals(Model.TEXT_MODALITY, ignoreCase = true) }
        ) {
            return false
        }
        val id = model.modelId.lowercase()
        return NON_CHAT_MODEL_ID_MARKERS.none { it in id }
    }

    private val NON_CHAT_MODEL_ID_MARKERS = listOf(
        // 语音识别
        "asr", "whisper", "paraformer", "sensevoice", "gummy",
        // 语音合成与声音模型
        "tts", "speech", "voice", "cosyvoice", "sambert",
        // 向量与排序
        "embedding", "rerank",
        // 图像生成与理解外的图像专用模型
        "image", "dall-e", "flux", "stable-diffusion", "wanx", "hidream",
        // 视频生成
        "video", "veo-",
        // 其他非对话专用模型
        "ocr", "music", "moderation",
    )

    private fun JsonObject.toModel(defaultOwnedBy: String?): Model? {
        val modelId = string("id")?.trim().orEmpty()
        if (modelId.isBlank()) return null
        val architecture = this["architecture"]?.jsonObjectOrNull()
        val capabilities = this["capabilities"]?.jsonObjectOrNull()
        val capabilityReasoningObject = capabilities?.get("reasoning")?.jsonObjectOrNull()
        val capabilityReasoningSupported = capabilities?.boolean("reasoning")
            ?: capabilityReasoningObject?.boolean("supported", "enabled")
        val capabilityReasoningMetadata = capabilityReasoningObject?.takeIf {
            capabilityReasoningSupported != false && (capabilityReasoningSupported == true || it.isNotEmpty())
        }
        val supportedParameters = stringList("supported_parameters", "supportedParameters").orEmpty()
        val reasoningMetadata = this["reasoning"]?.jsonObjectOrNull() ?: capabilityReasoningMetadata
        val topLevelReasoningLevels = topLevelReasoningEffortLevels()
        val explicitReasoning = boolean("reasoning", "thinking", "supports_reasoning")
            ?: capabilityReasoningSupported
        val resolvedReasoning = explicitReasoning
            ?: supportedParameters.supportsAny(
                "reasoning",
                "reasoning_effort",
                "include_reasoning",
                "enable_thinking",
                "thinking_budget",
            )
            ?: reasoningMetadata?.let { true }
            ?: topLevelReasoningLevels?.isNotEmpty()?.takeIf { it }
        return Model(
            id = UUID.randomUUID().toString(),
            modelId = modelId,
            displayName = string("display_name", "displayName", "name")?.trim().takeUnless { it.isNullOrBlank() }
                ?: modelId,
            source = ModelSource.REMOTE,
            ownedBy = string("owned_by", "ownedBy")?.trim().takeUnless { it.isNullOrBlank() } ?: defaultOwnedBy,
            contextWindow = positiveInt(
                "context_window",
                "contextWindow",
                "context_length",
                "contextLength",
                "context_limit",
                "contextLimit",
                "max_context_tokens",
                "max_input_tokens",
                "maxInputTokens",
                "context",
            ),
            maxOutputTokens = positiveInt(
                "max_output_tokens",
                "maxOutputTokens",
                "max_completion_tokens",
                "maxCompletionTokens",
                "output_token_limit",
                "outputTokenLimit",
                "output",
            ),
            inputModalities = inputModalities(architecture),
            outputModalities = stringList("output_modalities", "outputModalities")
                ?: architecture?.stringList("output_modalities", "outputModalities")
                ?: emptyList(),
            attachment = boolean("attachment", "vision", "supports_image_in", "images"),
            toolCall = boolean("tool_call", "toolCall", "tools")
                ?: supportedParameters.supportsAny("tools"),
            reasoning = resolvedReasoning,
            reasoningCapabilities = if (explicitReasoning == false) {
                null
            } else {
                parseReasoningCapabilities(
                    metadata = reasoningMetadata,
                    supportedParameters = supportedParameters,
                    topLevelLevels = topLevelReasoningLevels,
                )
            },
            structuredOutput = boolean("structured_output", "structuredOutput")
                ?: supportedParameters.supportsAny("structured_outputs", "response_format"),
            supportsTemperature = boolean("supports_temperature", "supportsTemperature")
                ?: supportedParameters.supportsAny("temperature"),
        )
    }

    private fun JsonObject.toAnthropicModel(): Model? {
        val base = toModel(defaultOwnedBy = "anthropic") ?: return null
        val capabilities = this["capabilities"]?.jsonObjectOrNull()
        val effort = capabilities?.get("effort")?.jsonObjectOrNull()
        val thinking = capabilities?.get("thinking")?.jsonObjectOrNull()
        val supportedEfforts = listOf(
            "low" to ReasoningEffort.LOW,
            "medium" to ReasoningEffort.MEDIUM,
            "high" to ReasoningEffort.HIGH,
            "xhigh" to ReasoningEffort.XHIGH,
            "max" to ReasoningEffort.MAX,
        ).mapNotNull { (field, value) ->
            value.takeIf { effort?.capabilitySupported(field) == true }
        }
        val hasAnthropicReasoningCapabilities = effort != null || thinking != null
        val effortSupported = effort?.boolean("supported") == true || supportedEfforts.isNotEmpty()
        val thinkingSupported = thinking?.boolean("supported") == true
        val reasoningSupported = effortSupported || thinkingSupported
        return base.copy(
            contextWindow = positiveInt("max_input_tokens") ?: base.contextWindow,
            maxOutputTokens = positiveInt("max_tokens") ?: base.maxOutputTokens,
            attachment = capabilities?.capabilitySupported("image_input") ?: base.attachment,
            reasoning = reasoningSupported.takeIf { hasAnthropicReasoningCapabilities } ?: base.reasoning,
            reasoningCapabilities = if (hasAnthropicReasoningCapabilities) {
                if (reasoningSupported) {
                    ModelReasoningCapabilities(
                        supportedEfforts = supportedEfforts,
                        defaultEffort = ReasoningEffort.HIGH.takeIf {
                            ReasoningEffort.HIGH in supportedEfforts
                        },
                        defaultEnabled = true,
                        canDisable = thinkingSupported,
                    )
                } else {
                    null
                }
            } else {
                base.reasoningCapabilities
            },
            structuredOutput = capabilities?.capabilitySupported("structured_outputs")
                ?: base.structuredOutput,
        )
    }

    private fun JsonObject.parseReasoningCapabilities(
        metadata: JsonObject?,
        supportedParameters: List<String>,
        topLevelLevels: List<ReasoningEffort>? = null,
    ): ModelReasoningCapabilities? {
        val supportsBudget = supportedParameters.any {
            it == "thinking_budget" || it == "reasoning_budget"
        }
        val supportsToggle = "enable_thinking" in supportedParameters
        val hasTopLevelLevels = !topLevelLevels.isNullOrEmpty()
        if (metadata == null && !supportsBudget && !supportsToggle && !hasTopLevelLevels) return null
        val metadataEfforts = metadata
            ?.stringList("supported_efforts", "supportedEfforts", "effort", "efforts", "levels")
            .orEmpty()
            .mapNotNull(ReasoningEffort::fromWireValue)
            .filter { it != ReasoningEffort.DEFAULT }
        val supportedEfforts = metadataEfforts
            .ifEmpty { topLevelLevels.orEmpty().filter { it != ReasoningEffort.DEFAULT } }
            .ifEmpty {
                if (supportsBudget) {
                    listOf(
                        ReasoningEffort.LOW,
                        ReasoningEffort.MEDIUM,
                        ReasoningEffort.HIGH,
                        ReasoningEffort.XHIGH,
                        ReasoningEffort.MAX,
                    )
                } else {
                    emptyList()
                }
            }
            .distinct()
        val mandatory = metadata?.boolean("mandatory") == true
        val explicitCanDisable = metadata?.boolean("can_disable", "canDisable")
        return ModelReasoningCapabilities(
            supportedEfforts = supportedEfforts.filter { it != ReasoningEffort.OFF },
            defaultEffort = ReasoningEffort.fromWireValue(
                metadata?.string("default_effort", "defaultEffort", "default")
            ),
            defaultEnabled = metadata?.boolean("default_enabled", "defaultEnabled"),
            mandatory = mandatory,
            canDisable = !mandatory && (
                explicitCanDisable ?: (
                    metadata != null ||
                        supportsToggle ||
                        hasTopLevelLevels ||
                        supportedEfforts.contains(ReasoningEffort.OFF)
                    )
                ),
            supportsBudget = supportsBudget,
            maxBudgetTokens = metadata?.positiveInt(
                "max_budget_tokens",
                "maxBudgetTokens",
                "max_reasoning_tokens",
            ),
            supportsMaxTokens = metadata?.boolean("supports_max_tokens", "supportsMaxTokens"),
        )
    }

    /**
     * 解析常见聚合网关在 `/v1/models` 顶层返回的思考档位列表：
     * - `reasoning_levels` / `efforts`：`["low", "medium", "high"]`
     * - `supported_reasoning_levels`：`[{"effort": "low"}, ...]`
     */
    private fun JsonObject.topLevelReasoningEffortLevels(): List<ReasoningEffort>? {
        val plain = stringList("reasoning_levels", "reasoningLevels", "efforts")
        if (plain != null) {
            return plain.mapNotNull(ReasoningEffort::fromWireValue).distinct()
        }
        val structured = (this["supported_reasoning_levels"] ?: this["supportedReasoningLevels"])
            ?.jsonArrayOrNull()
            ?: return null
        return structured.mapNotNull { item ->
            val raw = when (item) {
                is JsonPrimitive -> item.contentOrNull
                is JsonObject -> item.string("effort", "level", "id")
                else -> null
            }
            ReasoningEffort.fromWireValue(raw)
        }.distinct()
    }

    private fun JsonObject.string(vararg names: String): String? =
        names.firstNotNullOfOrNull { name -> (this[name] as? JsonPrimitive)?.contentOrNull }

    private fun JsonObject.int(vararg names: String): Int? =
        names.firstNotNullOfOrNull { name -> (this[name] as? JsonPrimitive)?.intOrNull }

    private fun JsonObject.positiveInt(vararg names: String): Int? =
        int(*names)?.takeIf { it > 0 }

    private fun JsonObject.boolean(vararg names: String): Boolean? =
        names.firstNotNullOfOrNull { name -> (this[name] as? JsonPrimitive)?.booleanOrNull }

    private fun JsonObject.stringList(vararg names: String): List<String>? =
        names.firstNotNullOfOrNull { name ->
            this[name]
                ?.jsonArrayOrNull()
                ?.mapNotNull { item -> (item as? JsonPrimitive)?.contentOrNull?.trim() }
                ?.filter { it.isNotBlank() }
                ?.takeIf { it.isNotEmpty() }
        }

    private fun JsonObject.capabilitySupported(name: String): Boolean? =
        this[name]
            ?.jsonObjectOrNull()
            ?.boolean("supported")

    private fun List<String>.supportsAny(vararg names: String): Boolean? =
        takeIf { supported -> names.any(supported::contains) }?.let { true }

    /**
     * 空列表表示远端没有提供输入模态元数据，后续才允许官方目录补齐。
     *
     * 不能把缺失字段直接折叠成 text：否则无法区分“远端明确声明仅文本”和
     * “标准 /models 根本未返回能力字段”，官方目录会错误覆盖前一种情况。
     */
    private fun JsonObject.inputModalities(architecture: JsonObject?): List<String> {
        stringList("input_modalities", "inputModalities")?.let { return it }
        architecture?.stringList("input_modalities", "inputModalities")?.let { return it }
        val capabilityNames = listOf(
            "attachment",
            "vision",
            "supports_image_in",
            "supports_video_in",
            "images",
        )
        if (capabilityNames.none(::containsKey)) return emptyList()
        return buildList {
            add(Model.TEXT_MODALITY)
            if (boolean("attachment", "vision", "supports_image_in", "images") == true) {
                add(Model.IMAGE_MODALITY)
            }
            if (boolean("supports_video_in") == true) {
                add("video")
            }
        }
    }

    private fun JsonElement.jsonObjectOrNull(): JsonObject? =
        this as? JsonObject

    private fun JsonElement.jsonArrayOrNull(): JsonArray? =
        this as? JsonArray
}
