package io.github.mangi.eta.agent.model.provider.anthropic

import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestHeaders
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.runtime.AgentRunController
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal object AnthropicMessagesProvider : AgentProviderClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    override val id: String = "anthropic_messages"

    override val capabilities: ProviderCapabilities =
        ProviderCapabilities(
            endpoint = EndpointKind.ANTHROPIC_MESSAGES,
            toolResultImages = true,
        )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        val config = request.effectiveConfig
        val headers = Headers.Builder()
            .add("Content-Type", "application/json; charset=utf-8")
            .add("Accept", "text/event-stream")
            .add("anthropic-version", config.anthropicVersion)
            .apply {
                if (config.apiKey.isNotBlank()) {
                    add("x-api-key", config.apiKey)
                }
                ProviderRequestHeaders.mergeInto(this, config.baseUrl, config.customHeaders, request.sessionId)
            }
            .build()
        val bodyJson = buildRequestJson(
            config = config,
            messages = request.messages,
            tools = request.effectiveTools,
            purpose = request.purpose,
            toolResultImages = request.toolResultImages,
        )
        val httpRequest = Request.Builder()
            .url(ProviderUrls.anthropicMessagesUrl(config.baseUrl))
            .headers(headers)
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = AgentHttpClient.modelClient(request.purpose).newCall(httpRequest)
        val binding = runController.register { call.cancel() }
        try {
            runController.throwIfCancelled()
            onEvent(ProviderEvent.RequestStarted)
            call.execute().use { response ->
                onEvent(ProviderEvent.ResponseHeaders(response.code))
                runController.throwIfCancelled()
                if (!response.isSuccessful) {
                    val errorBody = response.peekBody(16_384).string()
                    throw AgentModelFailure.http(response.code, errorBody)
                }
                val compat = ProtocolCompat.anthropic(config)
                val assistant = AnthropicMessagesStream.read(
                    stream = response.body.byteStream(),
                    runController = runController,
                    origin = ProtocolCompat.replayOrigin(EndpointKind.ANTHROPIC_MESSAGES, config),
                    requireThinkingSignature = compat.requiresThinkingSignatureOnToolTurn,
                    onEvent = onEvent,
                )
                onEvent(ProviderEvent.Completed(assistant.rawStopReason.ifBlank { null }))
                return ProviderResponse(assistant)
            }
        } catch (throwable: Throwable) {
            runCatching { runController.throwIfCancelled() }
                .getOrElse { interruption -> throw interruption }
            throw throwable
        } finally {
            binding.close()
        }
    }

    internal fun buildRequestJson(
        config: AgentModelClient.ModelConfig,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject = AnthropicMessagesRequest.build(
        config = config,
        messages = messages,
        tools = tools,
        purpose = purpose,
        toolResultImages = toolResultImages,
    )
}
