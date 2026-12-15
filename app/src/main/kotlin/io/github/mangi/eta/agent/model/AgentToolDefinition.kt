package io.github.mangi.eta.agent.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * 模型层内部统一的不可变工具定义。
 *
 * 运行时工具目录在进入模型层边界时一次性解码为强类型定义，各协议适配器按目标协议结构投影，
 * 避免在请求构建与循环编排中重复手写 OpenAI function 包装 JSON 解析或意外原地修改共享 schema。
 */
internal data class AgentToolDefinition(
    val name: String,
    val description: String = "",
    private val parametersJson: String = DEFAULT_OBJECT_SCHEMA_JSON,
) {
    init {
        require(name.isNotBlank()) { "工具名称不能为空" }
    }

    fun parametersObject(): JSONObject = JSONObject(parametersJson)

    fun toOpenAiToolJson(
        transformParameters: (JSONObject) -> JSONObject = { it },
    ): JSONObject =
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put("parameters", transformParameters(parametersObject())),
            )

    companion object {
        private const val DEFAULT_OBJECT_SCHEMA_JSON = "{\"type\":\"object\"}"

        fun of(
            name: String,
            description: String = "",
            parameters: JSONObject? = null,
        ): AgentToolDefinition = AgentToolDefinition(
            name = name.trim(),
            description = description,
            parametersJson = parameters?.toString() ?: DEFAULT_OBJECT_SCHEMA_JSON,
        )

        fun fromJsonArray(tools: JSONArray): List<AgentToolDefinition> = buildList {
            for (index in 0 until tools.length()) {
                val item = tools.optJSONObject(index) ?: continue
                val function = item.optJSONObject("function") ?: item
                val name = function.optString("name").trim()
                if (name.isEmpty()) continue
                val parameters = function.optJSONObject("parameters")
                add(
                    AgentToolDefinition(
                        name = name,
                        description = function.optString("description"),
                        parametersJson = parameters?.toString() ?: DEFAULT_OBJECT_SCHEMA_JSON,
                    ),
                )
            }
        }
    }
}

internal fun List<AgentToolDefinition>.toOpenAiJsonArray(
    transformParameters: (JSONObject) -> JSONObject = { it },
): JSONArray =
    JSONArray().also { array ->
        forEach { array.put(it.toOpenAiToolJson(transformParameters)) }
    }
