package io.github.mangi.eta.agent.runtime.ipc

import io.github.mangi.eta.agent.model.AgentComposerDirectivesCodec
import io.github.mangi.eta.agent.model.AgentContextReference
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentUiHandoffPayload(
    val conversationId: String,
    val promptSupplement: Supplement? = null,
    val supplements: List<Supplement> = emptyList(),
    val explicitSkillIds: List<String> = emptyList(),
    val contextReferences: List<AgentContextReference> = emptyList(),
) {
    val lastSupplementIndex: Int
        get() = (listOfNotNull(promptSupplement?.index) + supplements.map { it.index }).maxOrNull() ?: 0

    fun promptMessageId(runId: String): String =
        promptSupplement?.let { "user-$runId-supplement-${it.index}" } ?: "user-$runId"

    data class Supplement(
        val index: Int,
        val text: String,
        val createdAt: Long,
        val displayInUi: Boolean = true,
    )

    fun toJson(): String {
        val normalizedSkills = AgentComposerDirectivesCodec.normalizeSkillIds(explicitSkillIds)
        val normalizedRefs = AgentComposerDirectivesCodec.normalizeContextReferences(contextReferences)
        return JSONObject()
            .put("type", TYPE)
            .put("version", VERSION)
            .put("conversationId", conversationId)
            .also { json ->
                promptSupplement?.let { json.put("promptSupplement", it.toJson()) }
            }
            .put(
                "supplements",
                JSONArray().also { array ->
                    supplements.forEach { supplement ->
                        array.put(
                            supplement.toJson()
                        )
                    }
                }
            )
            .also { json ->
                if (normalizedSkills.isNotEmpty()) {
                    json.put(
                        "explicitSkillIds",
                        JSONArray().also { array -> normalizedSkills.forEach(array::put) },
                    )
                }
                if (normalizedRefs.isNotEmpty()) {
                    json.put(
                        "contextReferences",
                        JSONArray(AgentComposerDirectivesCodec.encodeContextReferencesJson(normalizedRefs)),
                    )
                }
            }
            .toString()
    }

    companion object {
        private const val TYPE = "agent_ui_handoff"
        private const val VERSION = 2

        fun from(raw: String): AgentUiHandoffPayload {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) {
                return AgentUiHandoffPayload(conversationId = trimmed)
            }
            return runCatching {
                val json = JSONObject(trimmed)
                if (json.optString("type") != TYPE) {
                    return@runCatching AgentUiHandoffPayload(conversationId = trimmed)
                }
                val supplementsJson = json.optJSONArray("supplements") ?: JSONArray()
                val explicitSkills = json.optJSONArray("explicitSkillIds")
                    ?.toString()
                    ?.let(AgentComposerDirectivesCodec::decodeSkillIdsJson)
                    .orEmpty()
                val contextReferences = json.optJSONArray("contextReferences")
                    ?.toString()
                    ?.let(AgentComposerDirectivesCodec::decodeContextReferencesJson)
                    .orEmpty()
                AgentUiHandoffPayload(
                    conversationId = json.optString("conversationId"),
                    promptSupplement = json.optJSONObject("promptSupplement")
                        ?.toSupplement(defaultIndex = 1),
                    supplements = (0 until supplementsJson.length()).mapNotNull { index ->
                        supplementsJson.optJSONObject(index)?.toSupplement(index + 1)
                    },
                    explicitSkillIds = explicitSkills,
                    contextReferences = contextReferences,
                )
            }.getOrDefault(AgentUiHandoffPayload(conversationId = trimmed))
        }

        private fun JSONObject.toSupplement(defaultIndex: Int): Supplement? {
            val text = optString("text").trim()
            if (text.isBlank()) return null
            return Supplement(
                index = optInt("index", defaultIndex),
                text = text,
                createdAt = optLong("createdAt"),
                displayInUi = optBoolean("displayInUi", true),
            )
        }
    }

    private fun Supplement.toJson(): JSONObject =
        JSONObject()
            .put("index", index)
            .put("text", text)
            .put("createdAt", createdAt)
            .also { json ->
                if (!displayInUi) json.put("displayInUi", false)
            }
}
