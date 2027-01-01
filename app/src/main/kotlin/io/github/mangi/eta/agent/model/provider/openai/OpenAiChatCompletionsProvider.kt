package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentMessageTransforms
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.ChatToolCallHistory
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.ProviderHttp
import io.github.mangi.eta.agent.model.provider.CustomBodyFilter
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.OpenAiChatCacheControlFormat
import io.github.mangi.eta.agent.model.provider.OpenAiChatProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderReasoning
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestHeaders
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.model.provider.RequestBodyMerge
import io.github.mangi.eta.agent.model.toOpenAiJsonArray
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

internal object OpenAiChatCompletionsProvider : AgentProviderClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val COMPACTION_FORBIDDEN_FIELDS = setOf(
        "model", "stream", "messages", "input", "instructions", "system",
        "system_instruction", "tools", "tool_choice", "stream_options",
    )

    override val id: String = "openai_chat_completions"

    override val capabilities: ProviderCapabilities =
        ProviderCapabilities(
            endpoint = EndpointKind.CHAT_COMPLETIONS,
            toolResultImages = true,
        )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        val config = request.effectiveConfig
        require(config.openAiEndpointMode == OpenAiEndpointMode.CHAT_COMPLETIONS) {
            AppStrings.get(R.string.provider_err_not_chat_completions_api, "当前 Provider 未配置为 Chat Completions API")
        }
        val url = ProviderUrls.openAiChatCompletionsUrl(config.baseUrl)
        val headers = Headers.Builder()
            .add("Content-Type", "application/json; charset=utf-8")
            .add("Accept", "text/event-stream")
            .apply {
                if (config.apiKey.isNotBlank()) {
                    add("Authorization", "Bearer ${config.apiKey}")
                }
            }
            .also {
                ProviderRequestHeaders.mergeInto(
                    it, config.baseUrl, config.customHeaders, request.sessionId, config.authMode, config.model,
                )
            }
            .build()

        val requestJson = buildRequestJson(
            config = config,
            messages = request.messages,
            tools = request.effectiveTools,
            purpose = request.purpose,
            toolResultImages = request.toolResultImages,
        ).apply {
            if (request.purpose == ProviderRequestPurpose.COMPACTION) {
                if (optJSONArray("tools")?.length()?.let { it > 0 } == true) {
                    put("tool_choice", "none")
                } else {
                    remove("tools")
                    remove("tool_choice")
                }
            } else if (!request.purpose.allowsTools) {
                remove("tools")
                remove("tool_choice")
            }
        }
        val existingToolCallIds = ChatToolCallHistory.referencedIds(request.messages) +
            OpenAiRequestMessages.referencedWireIds(requestJson.optJSONArray("messages"))
        val requestBody = requestJson.toString().toRequestBody(JSON_MEDIA_TYPE)

        val httpRequest = Request.Builder()
            .url(url)
            .headers(headers)
            .post(requestBody)
            .build()

        runController.throwIfCancelled()
        onEvent(ProviderEvent.RequestStarted)
        return ProviderHttp.execute(
            client = AgentHttpClient.modelClient(request.purpose),
            providerId = config.providerId,
            authMode = config.authMode,
            request = httpRequest,
            controller = runController,
        ) { response ->
            onEvent(ProviderEvent.ResponseHeaders(response.code))
            if (!response.isSuccessful) {
                throw AgentModelFailure.http(response.code, response.peekBody(16_384).string())
            }
            val assistantMessage = OpenAiChatCompletionsStream.read(
                stream = response.body.byteStream(),
                runController = runController,
                existingToolCallIds = existingToolCallIds,
                origin = ProtocolCompat.replayOrigin(EndpointKind.CHAT_COMPLETIONS, config),
                onEvent = onEvent,
            )
            onEvent(ProviderEvent.Completed(assistantMessage.rawStopReason.ifBlank { null }))
            ProviderResponse(assistantMessage)
        }
    }

    internal fun buildRequestJson(
        config: AgentModelClient.ModelConfig,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject {
        val compat = ProtocolCompat.openAiChat(config)
        val targetOrigin = ProtocolCompat.replayOrigin(EndpointKind.CHAT_COMPLETIONS, config)
        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetOrigin = targetOrigin,
            supportsImages = config.supportsImageInput,
            toolResultImages = toolResultImages,
            chatToolCallIdFormat = compat.toolCallIdFormat,
        )
        val wireMessages = OpenAiRequestMessages.forNormalizedChatCompletions(normalized, compat)
        val wireTools = tools.toOpenAiJsonArray(OpenAiToolSchema::normalize)
        if (compat.cacheControlFormat == OpenAiChatCacheControlFormat.ANTHROPIC) {
            val skipTrailingCompactionPrompt = purpose == ProviderRequestPurpose.COMPACTION &&
                (messages.lastOrNull() as? AgentMessage.User)?.origin ==
                io.github.mangi.eta.agent.model.AgentUserTurnOrigin.COMPACTION_PROMPT
            applyAnthropicCacheControl(wireMessages, wireTools, skipTrailingCompactionPrompt)
        }
        if (purpose == ProviderRequestPurpose.COMPACTION) {
            return JSONObject().also { request ->
                mergeExtraBody(request, config.extraBodyJson)
                RequestBodyMerge.mergeCustomBody(request, CustomBodyFilter.sanitize(config.customBody))
                COMPACTION_FORBIDDEN_FIELDS.forEach(request::remove)
                request.put("model", config.model)
                request.put("stream", true)
                request.put("messages", wireMessages)
                if (wireTools.length() > 0) {
                    request.put("tools", wireTools)
                    request.put("tool_choice", "none")
                } else {
                    request.remove("tools")
                    request.remove("tool_choice")
                }
                if (compat.supportsStreamUsageOptions) {
                    request.put("stream_options", JSONObject().put("include_usage", true))
                }
                applyDefaultMaxTokens(request, config, compat, normalized, tools)
                ProviderReasoning.applyOpenAiCompatibleRequest(request, config)
                sanitizeTemperature(request, compat)
            }
        }
        return JSONObject()
            .put("model", config.model)
            .put("stream", true)
            .put("messages", wireMessages)
            .put("tools", wireTools)
            .put("tool_choice", "auto")
            .also { request ->
                if (compat.supportsStreamUsageOptions) {
                    request.put("stream_options", JSONObject().put("include_usage", true))
                }
                mergeExtraBody(request, config.extraBodyJson)
                RequestBodyMerge.mergeCustomBody(request, CustomBodyFilter.sanitize(config.customBody))
                applyDefaultMaxTokens(request, config, compat, normalized, tools)
                ProviderReasoning.applyOpenAiCompatibleRequest(request, config)
                sanitizeTemperature(request, compat)
            }
    }

    private fun applyDefaultMaxTokens(
        request: JSONObject,
        config: AgentModelClient.ModelConfig,
        compat: OpenAiChatProtocolCompat,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition>,
    ) {
        if (request.has("max_tokens") || request.has("max_completion_tokens")) return
        val estimatedInputTokens = ProtocolCompat.estimateInputTokens(
            messages = messages,
            tools = tools,
        )
        ProtocolCompat.resolveMaxOutputTokens(
            requestedMaxTokens = config.knownMaxOutputTokens,
            contextWindow = config.knownContextWindow,
            estimatedInputTokens = estimatedInputTokens,
        )?.let { limit ->
            request.put(compat.maxTokensField.wireKey, limit)
        }
    }

    private fun sanitizeTemperature(request: JSONObject, compat: OpenAiChatProtocolCompat) {
        if (!request.has("temperature")) return
        val sentEffort = request.optString("reasoning_effort").takeIf(String::isNotBlank)
            ?: request.optJSONObject("reasoning")?.optString("effort")?.takeIf(String::isNotBlank)
        if (!ProtocolCompat.allowsTemperature(compat.supportsTemperature, sentEffort)) {
            request.remove("temperature")
        }
    }

    private fun applyAnthropicCacheControl(
        messages: JSONArray,
        tools: JSONArray,
        skipTrailingCompactionPrompt: Boolean = false,
    ) {
        fun ephemeralMarker() = JSONObject().put("type", "ephemeral")
        fun markMessageText(message: JSONObject): Boolean {
            val content = message.opt("content")
            if (content is String) {
                if (content.isEmpty()) return false
                message.put(
                    "content",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", content)
                            .put("cache_control", ephemeralMarker()),
                    ),
                )
                return true
            }
            if (content is JSONArray) {
                for (i in content.length() - 1 downTo 0) {
                    val part = content.optJSONObject(i) ?: continue
                    if (part.optString("type") == "text" && part.optString("text").isNotEmpty()) {
                        part.put("cache_control", ephemeralMarker())
                        return true
                    }
                }
            }
            return false
        }

        for (i in 0 until messages.length()) {
            val msg = messages.optJSONObject(i) ?: continue
            val role = msg.optString("role")
            if (role == "system" || role == "developer") {
                markMessageText(msg)
                break
            }
        }
        if (tools.length() > 0) {
            tools.optJSONObject(tools.length() - 1)?.put("cache_control", ephemeralMarker())
        }
        val lastSearchIndex = if (skipTrailingCompactionPrompt && messages.length() >= 2) {
            messages.length() - 2
        } else {
            messages.length() - 1
        }
        for (i in lastSearchIndex downTo 0) {
            val msg = messages.optJSONObject(i) ?: continue
            val role = msg.optString("role")
            if ((role == "user" || role == "assistant" || role == "tool") && markMessageText(msg)) {
                break
            }
        }
    }

    private fun mergeExtraBody(request: JSONObject, extraBodyJson: String) {
        if (extraBodyJson.isBlank()) return
        val extraBody = JSONObject(extraBodyJson)
        extraBody.keys().forEach { key ->
            request.put(key, extraBody.get(key))
        }
    }
}
