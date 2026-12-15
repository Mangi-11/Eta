package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.data.model.CustomBody
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 自定义请求体 JSON 的单点校验、安全过滤与编解码器。
 *
 * - UI 与协议层共用同一套保留字段与思考字段定义，防止自定义字段覆盖核心协议控制项。
 * - `JSON Object` 与 `List<CustomBody>` 保持一对一无损互转，空文本对应空列表。
 */
internal object CustomBodyFilter {
    const val MAX_JSON_BYTES = 16 * 1024

    /** 决定协议正确性、流式传输或上下文边界的顶层核心字段，不允许由自定义请求体覆盖。 */
    private val PROTECTED_KEYS = setOf(
        "model",
        "stream",
        "messages",
        "input",
        "contents",
        "instructions",
        "system",
        "system_instruction",
        "systemInstruction",
        "tools",
        "tool_choice",
        "toolConfig",
        "store",
        "previous_response_id",
        "stream_options",
    )

    private val THINKING_OVERRIDE_KEYS = setOf(
        "thinking",
        "thinking_budget",
        "thinking_level",
        "thinking_summaries",
        "reasoning",
        "reasoning_effort",
        "reasoning_budget",
        "reasoning_max_tokens",
        "enable_thinking",
    )

    @OptIn(ExperimentalSerializationApi::class)
    private val prettyJson = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    sealed interface ParseResult {
        data class Valid(
            val entries: List<CustomBody>,
            val hasThinkingKeys: Boolean,
        ) : ParseResult

        data class Invalid(
            val error: CustomBodyValidationError,
        ) : ParseResult
    }

    sealed interface CustomBodyValidationError {
        data object TooLarge : CustomBodyValidationError
        data object InvalidJson : CustomBodyValidationError
        data object NotJsonObject : CustomBodyValidationError
        data object BlankKey : CustomBodyValidationError
        data class ProtectedKey(val key: String) : CustomBodyValidationError
    }

    fun isProtected(key: String): Boolean {
        val trimmed = key.trim()
        return trimmed.isEmpty() || trimmed in PROTECTED_KEYS
    }

    fun isThinkingKey(key: String): Boolean =
        key.trim().lowercase().replace('-', '_') in THINKING_OVERRIDE_KEYS

    fun sanitize(entries: List<CustomBody>): List<CustomBody> =
        entries.filterNot { isProtected(it.key) }

    fun parseJsonObject(raw: String): ParseResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return ParseResult.Valid(entries = emptyList(), hasThinkingKeys = false)
        }
        if (trimmed.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES) {
            return ParseResult.Invalid(CustomBodyValidationError.TooLarge)
        }
        val parsed = try {
            Json.parseToJsonElement(trimmed)
        } catch (_: Exception) {
            return ParseResult.Invalid(CustomBodyValidationError.InvalidJson)
        }
        val root = parsed as? JsonObject
            ?: return ParseResult.Invalid(CustomBodyValidationError.NotJsonObject)
        val entries = buildList(root.size) {
            for ((key, value) in root) {
                if (key.isBlank()) {
                    return ParseResult.Invalid(CustomBodyValidationError.BlankKey)
                }
                if (isProtected(key)) {
                    return ParseResult.Invalid(CustomBodyValidationError.ProtectedKey(key.trim()))
                }
                add(CustomBody(key = key, value = value))
            }
        }
        return ParseResult.Valid(
            entries = entries,
            hasThinkingKeys = containsThinkingKeys(entries),
        )
    }

    fun formatJsonObject(entries: List<CustomBody>): String {
        if (entries.isEmpty()) return ""
        val map = linkedMapOf<String, JsonElement>()
        entries.forEach { entry -> map[entry.key] = entry.value }
        return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(map))
    }

    fun containsThinkingKeys(entries: List<CustomBody>): Boolean =
        entries.any { entry -> isThinkingKey(entry.key) || entry.value.containsThinkingKey() }

    private fun JsonElement.containsThinkingKey(): Boolean = when (this) {
        is JsonObject -> entries.any { (key, value) -> isThinkingKey(key) || value.containsThinkingKey() }
        is JsonArray -> any { it.containsThinkingKey() }
        else -> false
    }
}
