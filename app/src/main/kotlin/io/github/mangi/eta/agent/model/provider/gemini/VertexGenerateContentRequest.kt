package io.github.mangi.eta.agent.model.provider.gemini

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentMessageTransforms
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.AgentUserContentPart
import io.github.mangi.eta.agent.model.ProviderReplayState
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.DataUrlImage
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProtocolCompat
import io.github.mangi.eta.agent.model.provider.ProviderRequestPurpose
import io.github.mangi.eta.agent.model.provider.RequestBodyMerge
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.provider.GeminiModelCapabilities
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.json.JSONArray
import org.json.JSONObject

internal object VertexGenerateContentRequest {
    private val protectedFields = setOf(
        "contents", "systemInstruction", "system_instruction", "tools", "toolConfig", "tool_config",
        "continuationToken", "continuation_token",
    )
    private val COMPACTION_EXTRA_BLOCKED_FIELDS = setOf("messages", "instructions", "system", "tool_choice")

    fun build(
        config: AgentModelClient.ModelConfig,
        messages: List<AgentMessage>,
        tools: List<AgentToolDefinition> = emptyList(),
        purpose: ProviderRequestPurpose = ProviderRequestPurpose.CHAT,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
    ): JSONObject {
        val targetOrigin = ProtocolCompat.replayOrigin(EndpointKind.VERTEX_GENERATE_CONTENT, config)
        val normalized = AgentMessageTransforms.prepareForProvider(
            messages = messages,
            targetOrigin = targetOrigin,
            supportsImages = config.supportsImageInput,
            toolResultImages = toolResultImages,
        )
        val body = JSONObject()
        if (config.extraBodyJson.isNotBlank()) {
            val extra = JSONObject(config.extraBodyJson)
            for (key in extra.keys()) {
                if (key !in protectedFields && (purpose != ProviderRequestPurpose.COMPACTION || key !in COMPACTION_EXTRA_BLOCKED_FIELDS)) {
                    body.put(key, extra.get(key))
                }
            }
        }
        RequestBodyMerge.mergeCustomBody(
            body,
            config.customBody.filterNot {
                it.key in protectedFields || (purpose == ProviderRequestPurpose.COMPACTION && it.key in COMPACTION_EXTRA_BLOCKED_FIELDS)
            },
        )

        body.put("contents", VertexContentHistory.contentsFromNormalized(normalized))

        val system = normalized.filterIsInstance<AgentMessage.System>()
            .mapNotNull { it.content.takeIf(String::isNotBlank) }
            .joinToString("\n\n")
        if (system.isNotBlank()) {
            body.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))),
            )
        }

        val declarations = JSONArray()
        for (tool in tools) {
            val projected = GeminiToolSchema.project(tool.parametersObject()).apply { remove("\$schema") }
            declarations.put(
                JSONObject()
                    .put("name", tool.name)
                    .put("description", tool.description)
                    .put("parametersJsonSchema", projected),
            )
        }
        if (declarations.length() > 0) {
            body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", declarations)))
        }
        if (purpose == ProviderRequestPurpose.COMPACTION && declarations.length() > 0) {
            body.put(
                "toolConfig",
                JSONObject().put(
                    "functionCallingConfig",
                    JSONObject().put("mode", "NONE"),
                ),
            )
        }

        val generation = body.optJSONObject("generationConfig")
            ?: body.optJSONObject("generation_config")?.also { body.remove("generation_config") }
            ?: JSONObject()
        // 思考配置由运行参数统一控制，避免自定义 JSON 绕过模型能力与档位约束。
        generation.remove("thinkingConfig")
        generation.remove("thinking_config")
        if (!generation.has("maxOutputTokens") && !generation.has("max_output_tokens")) {
            val estimatedChars = system.length +
                body.optJSONArray("contents")?.toString().orEmpty().length +
                declarations.toString().length
            ProtocolCompat.resolveMaxOutputTokens(
                requestedMaxTokens = config.knownMaxOutputTokens,
                contextWindow = config.knownContextWindow,
                estimatedInputChars = estimatedChars,
            )?.let { maxOut ->
                generation.put("maxOutputTokens", maxOut)
            }
        }
        val effort = config.effectiveReasoningEffort
        val thinking = JSONObject().put("includeThoughts", true)
        if (effort != ReasoningEffort.DEFAULT) {
            require(effort in GeminiModelCapabilities.reasoningCapabilities(config.model)?.supportedEfforts.orEmpty()) {
                AppStrings.get(
                    R.string.provider_err_vertex_thinking_unsupported,
                    "当前 Vertex AI 模型不支持所选思考档位，请使用 Default 或模型支持的档位。",
                )
            }
            thinking.put("thinkingLevel", effort.wireValue.uppercase())
        }
        generation.put("thinkingConfig", thinking)
        body.put("generationConfig", generation)
        return body
    }
}

/** 缺少 thoughtSignature 的持久历史只作为明确标注的文本记录，不伪造原生工具调用链。 */
internal object VertexContentHistory {
    private data class LiveCall(
        val name: String,
        val originalId: String?,
    )

    private enum class TurnKind {
        USER_CONTENT,
        FUNCTION_RESPONSE,
        MODEL,
    }

    fun contents(
        rawMessages: List<AgentMessage>,
        toolResultImages: Map<String, List<AgentModelClient.ModelImage>> = emptyMap(),
        supportsImages: Boolean = true,
    ): JSONArray {
        val messages = AgentMessageTransforms.prepareForProvider(
            messages = rawMessages,
            targetEndpoint = EndpointKind.VERTEX_GENERATE_CONTENT,
            supportsImages = supportsImages,
            toolResultImages = toolResultImages,
        )
        return contentsFromNormalized(messages)
    }

    internal fun contentsFromNormalized(
        messages: List<AgentMessage>,
        endpoint: EndpointKind = EndpointKind.VERTEX_GENERATE_CONTENT,
    ): JSONArray {
        val start = GeminiHistoryFormatter.findRunStartIndex(messages) { assistant ->
            nativeReplayParts(assistant, endpoint) != null
        }

        val result = JSONArray()
        var lastTurnKind: TurnKind? = null
        val history = mutableListOf<String>()
        val activeBatchOrder = mutableListOf<String>()
        val pendingCalls = mutableMapOf<String, LiveCall>()
        val recordedResponses = mutableMapOf<String, JSONObject>()
        val deferredUserParts = mutableListOf<JSONObject>()

        fun appendTurn(role: String, kind: TurnKind, parts: JSONArray) {
            if (parts.length() == 0) return
            val last = result.optJSONObject(result.length() - 1)
            // Gemini GenerateContent / Vertex AI 将仅含 functionResponse 的 user turn 视为工具步骤，
            // 与普通用户输入（如运行中 steering 补充或提醒）混放同一 Content.parts 会破坏回合边界并触发 400。
            if (last != null && lastTurnKind == kind) {
                val existing = last.getJSONArray("parts")
                for (i in 0 until parts.length()) existing.put(parts.get(i))
            } else {
                result.put(JSONObject().put("role", role).put("parts", parts))
                lastTurnKind = kind
            }
        }

        fun appendUserContent(parts: JSONArray) {
            if (parts.length() == 0) return
            if (pendingCalls.isNotEmpty()) {
                for (i in 0 until parts.length()) deferredUserParts += parts.getJSONObject(i)
            } else {
                appendTurn("user", TurnKind.USER_CONTENT, parts)
            }
        }

        fun flushHistory() {
            if (history.isEmpty()) return
            appendUserContent(
                JSONArray().put(JSONObject().put("text", GeminiHistoryFormatter.wrapHistoryBlock(history))),
            )
            history.clear()
        }

        fun flushActiveToolBatch() {
            if (recordedResponses.isNotEmpty()) {
                val responseParts = JSONArray()
                // 按模型发出 functionCall 的原始顺序排列 functionResponse，确保无 id 端点也能按位置准确配对。
                for (callId in activeBatchOrder) {
                    recordedResponses.remove(callId)?.let(responseParts::put)
                }
                for (remaining in recordedResponses.values) {
                    responseParts.put(remaining)
                }
                recordedResponses.clear()
                appendTurn("user", TurnKind.FUNCTION_RESPONSE, responseParts)
            }
            activeBatchOrder.clear()
            pendingCalls.clear()
            if (deferredUserParts.isNotEmpty()) {
                val trailing = JSONArray()
                deferredUserParts.forEach(trailing::put)
                deferredUserParts.clear()
                appendTurn("user", TurnKind.USER_CONTENT, trailing)
            }
        }

        for ((index, message) in messages.withIndex()) {
            if (message is AgentMessage.System) continue
            val nativeParts = (message as? AgentMessage.Assistant)?.let { nativeReplayParts(it, endpoint) }
            if (
                index < start ||
                (message is AgentMessage.Assistant && nativeParts == null) ||
                (message is AgentMessage.ToolResult && message.toolCallId !in pendingCalls)
            ) {
                history += GeminiHistoryFormatter.formatMessage(message)
                continue
            }
            flushHistory()
            when (message) {
                is AgentMessage.User -> appendUserContent(userParts(message))
                is AgentMessage.Assistant -> if (nativeParts != null) {
                    flushActiveToolBatch()
                    val clonedParts = JSONArray()
                    val toolCalls = message.toolCalls
                    var callCursor = 0
                    for (rawPart in nativeParts) {
                        val part = JSONObject(rawPart)
                        clonedParts.put(part)
                        val fn = part.optJSONObject("functionCall")
                        if (fn != null) {
                            val originalId = fn.optString("id").takeIf(String::isNotBlank)
                            val mappedId = requireNotNull(toolCalls.getOrNull(callCursor)?.id?.takeIf(String::isNotBlank)) {
                                AppStrings.get(R.string.provider_err_vertex_tool_call_id_missing, "Vertex AI 工具调用缺少 Eta 调用标识。")
                            }
                            activeBatchOrder += mappedId
                            pendingCalls[mappedId] = LiveCall(fn.getString("name"), originalId)
                            callCursor += 1
                        }
                    }
                    appendTurn("model", TurnKind.MODEL, clonedParts)
                }
                is AgentMessage.ToolResult -> {
                    val callId = message.toolCallId
                    val call = pendingCalls.remove(callId) ?: continue
                    val responsePayload = parseResponseObject(message.content)
                    val functionResponse = JSONObject()
                        .put("name", call.name)
                        .put("response", responsePayload)
                    call.originalId?.let { functionResponse.put("id", it) }
                    val images = message.images
                    if (images.isNotEmpty()) {
                        val parts = JSONArray()
                        for (image in images) parts.put(imagePart(image.reference, image.mimeType))
                        functionResponse.put("parts", parts)
                    }
                    recordedResponses[callId] = JSONObject().put("functionResponse", functionResponse)
                    if (pendingCalls.isEmpty()) {
                        flushActiveToolBatch()
                    }
                }
                is AgentMessage.System -> Unit
            }
        }
        flushHistory()
        flushActiveToolBatch()
        return result
    }

    private fun nativeReplayParts(
        assistant: AgentMessage.Assistant,
        endpoint: EndpointKind,
    ): List<String>? = when (val replay = assistant.replayState) {
        is ProviderReplayState.VertexGenerateContent ->
            replay.partsJson.takeIf { endpoint == EndpointKind.VERTEX_GENERATE_CONTENT }
        is ProviderReplayState.GeminiGenerateContent ->
            replay.partsJson.takeIf { endpoint == EndpointKind.GEMINI_GENERATE_CONTENT }
        else -> null
    }

    private fun parseResponseObject(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
            if (parsed is JsonObject) return JSONObject(parsed.toString())
        }
        return JSONObject().put("result", raw)
    }

    private fun userParts(user: AgentMessage.User): JSONArray {
        if (!user.usesStructuredWireContent) {
            return JSONArray().put(JSONObject().put("text", user.plainText("\n")))
        }
        val converted = JSONArray()
        for (part in user.parts) {
            when (part) {
                is AgentUserContentPart.Text -> converted.put(JSONObject().put("text", part.text))
                is AgentUserContentPart.Image -> converted.put(imagePart(part.reference, part.mimeType))
            }
        }
        return converted
    }

    private fun imagePart(url: String, mimeType: String? = null): JSONObject {
        if (url.startsWith("data:image/", ignoreCase = true)) {
            val parsed = requireNotNull(DataUrlImage.parseBase64(url, requireImageMediaType = true)) {
                AppStrings.get(R.string.provider_err_gemini_image_source, "Gemini 图片输入必须为 Base64 图片或可访问的图片地址。")
            }
            return JSONObject().put(
                "inlineData",
                JSONObject().put("mimeType", parsed.mimeType)
                    .put("data", parsed.base64Data),
            )
        }
        require(url.startsWith("https://", true) || url.startsWith("http://", true) || url.startsWith("gs://")) {
            AppStrings.get(R.string.provider_err_gemini_image_url_invalid, "Gemini 图片输入地址无效。")
        }
        val resolvedMimeType = requireNotNull(mimeType?.takeIf { it.startsWith("image/") } ?: inferImageMimeType(url)) {
            AppStrings.get(R.string.provider_err_gemini_image_mime_unknown, "无法识别 Gemini 图片地址的媒体类型。")
        }
        return JSONObject().put("fileData", JSONObject().put("fileUri", url).put("mimeType", resolvedMimeType))
    }

    private fun inferImageMimeType(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".png") -> "image/png"
            path.endsWith(".webp") -> "image/webp"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
            else -> null
        }
    }
}
