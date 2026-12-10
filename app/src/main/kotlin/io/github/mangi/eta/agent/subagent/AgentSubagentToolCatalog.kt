package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.model.catalog.AgentToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * 声明给主 Agent 的同构 `subagent` 委派工具 Schema。
 *
 * 不预设硬编码职业角色，通过 `readonly` 与 `fork` 两个正交原语控制副作用边界与上下文继承，
 * 使主会话与子分身共享一致的系统提示与工具前缀缓存。
 */
internal object AgentSubagentToolCatalog {
    const val TOOL_NAME = "subagent"
    /** 保留历史工具名常量仅用于旧会话日志摘要兼容渲染，不再向模型发布该工具。 */
    const val LEGACY_PROFILE_TOOL_NAME = "subagent_profile"

    val names = setOf(TOOL_NAME)

    fun appendSchemas(tools: JSONArray) {
        tools.put(schema())
    }

    fun schema(): JSONObject {
        val description = buildString {
            append("Spawn an isolated child agent to execute a focused subtask and return a structured handoff summary, keeping bulky intermediate tool outputs out of the main conversation context. ")
            append("When multiple independent subtasks can run in parallel, issue multiple `subagent` tool calls in the same assistant turn — the runtime schedules them concurrently.\n\n")
            append("Choosing options:\n")
            append("- `readonly=true`: Lock the child in an executor-enforced read-only sandbox (ideal for parallel multi-source scouting across personal data, files, logs, and web pages).\n")
            append("- `readonly=false` (default): Allow full cross-domain execution (files, Linux/Android terminal, isolated offscreen browser, and serialized background virtual-display GUI when needed).\n")
            append("- `fork=false` (default): Start with a clean conversation history. State the goal, known paths, time ranges, package names, and expected output clearly in `prompt`.\n")
            append("- `fork=true`: Clone all completed turns of this conversation so far (reusing the cached prompt prefix). Write only incremental instructions in `prompt` without repeating prior context.\n")
            append("- `name`: Optional short unique slug for this subagent (e.g. `crash-log`, `gradle-build`, `web-docs`); omitted names default to `agent-1`, `agent-2`, etc.\n")
            append("- `resume`: Pass a previous `subagent_id` (its `name` or `agent-N`) from this conversation to continue its persisted context instead of starting over.")
        }
        val properties = JSONObject()
            .put(
                "description",
                JSONObject()
                    .put("type", "string")
                    .put("minLength", 1)
                    .put("maxLength", 120)
                    .put("description", "Short task title (3-6 words, in the user's language) shown in the chat timeline."),
            )
            .put(
                "name",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 32)
                    .put(
                        "description",
                        "Optional short semantic name for a new subagent, unique in this conversation: 1-32 lower-case letters, digits, and hyphens starting with a letter (e.g. \"log-scanner\", \"ui-fixer\"); \"lead\" is reserved. Omitted names default to \"agent-1\", \"agent-2\", etc.",
                    ),
            )
            .put(
                "prompt",
                JSONObject()
                    .put("type", "string")
                    .put("minLength", 1)
                    .put("maxLength", 24_000)
                    .put("description", "Task instructions for the subagent (self-contained when `fork=false`, incremental when `fork=true` or `resume` is set)."),
            )
            .put(
                "readonly",
                JSONObject()
                    .put("type", "boolean")
                    .put(
                        "description",
                        "Optional (default false). Set true for pure research/scouting tasks so file writes, terminal execution, device mutations, and screen gestures are blocked at the execution boundary.",
                    ),
            )
            .put(
                "fork",
                JSONObject()
                    .put("type", "boolean")
                    .put(
                        "description",
                        "Optional (default false). Set true to seed the subagent with all completed turns of this conversation so far. Do not combine with `resume`.",
                    ),
            )
            .put(
                "resume",
                JSONObject()
                    .put("type", "string")
                    .put("maxLength", 64)
                    .put(
                        "description",
                        "Optional `subagent_id` (e.g. \"log-scanner\" or \"agent-1\") from an earlier `subagent` result in this conversation to continue its persisted session.",
                    ),
            )
        val parameters = JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .put("required", JSONArray(listOf("description", "prompt")))
            .put("additionalProperties", false)
        return AgentToolSchema.function(
            name = TOOL_NAME,
            description = description,
            parameters = parameters,
        )
    }
}
