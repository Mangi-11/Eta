package io.github.mangi.eta.agent.model.provider.gemini

import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderRequestHeaders
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.agent.runtime.AgentRunController
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 标准 Gemini `models/{model}:streamGenerateContent?alt=sse`（`/v1beta`）协议适配器。
 *
 * 适用于 Google AI Studio 原生 `generateContent` 接口以及提供 `@ai-sdk/google` 兼容路由的聚合网关。
 */
internal object GeminiGenerateContentProvider : AgentProviderClient {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override val id: String = "gemini_generate_content"
    override val capabilities = ProviderCapabilities(
        endpoint = EndpointKind.GEMINI_GENERATE_CONTENT,
        toolResultImages = true,
    )

    override fun complete(
        request: ProviderRequest,
        runController: AgentRunController,
        onEvent: (ProviderEvent) -> Unit,
    ): ProviderResponse {
        val config = request.effectiveConfig
        val headers = Headers.Builder()
            .apply {
                if (config.apiKey.isNotBlank()) add("x-goog-api-key", config.apiKey)
                ProviderRequestHeaders.mergeInto(this, config.baseUrl, config.customHeaders, request.sessionId)
                set("Content-Type", "application/json; charset=utf-8")
                set("Accept", "text/event-stream")
            }
            .build()
        val url = ProviderUrls.geminiStreamGenerateContentUrl(
            baseUrl = config.baseUrl,
            model = config.model,
        )
        val payload = GeminiGenerateContentRequest.build(
            config = config,
            messages = request.messages,
            tools = request.effectiveTools,
            purpose = request.purpose,
            toolResultImages = request.toolResultImages,
        ).toString()
        val httpRequest = Request.Builder()
            .url(url)
            .headers(headers)
            .post(payload.toRequestBody(jsonMediaType))
            .build()
        val call = AgentHttpClient.modelClient(request.purpose).newCall(httpRequest)
        val binding = runController.register(call::cancel)
        try {
            runController.throwIfCancelled()
            onEvent(ProviderEvent.RequestStarted)
            call.execute().use { response ->
                runController.throwIfCancelled()
                onEvent(ProviderEvent.ResponseHeaders(response.code))
                if (!response.isSuccessful) {
                    throw AgentModelFailure.http(
                        response.code,
                        response.peekBody(16_384).string(),
                        includeParameterDetails = true,
                    )
                }
                val assistant = VertexGenerateContentStream(
                    onEvent = onEvent,
                    origin = ProtocolCompat.replayOrigin(EndpointKind.GEMINI_GENERATE_CONTENT, config),
                ).read(response.body.byteStream(), runController)
                onEvent(ProviderEvent.Completed(assistant.rawStopReason.ifBlank { null }))
                return ProviderResponse(assistant)
            }
        } catch (failure: Exception) {
            runController.throwIfCancelled()
            throw failure
        } finally {
            binding.close()
        }
    }
}
