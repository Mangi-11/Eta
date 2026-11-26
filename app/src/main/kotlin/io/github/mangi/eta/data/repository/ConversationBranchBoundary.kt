package io.github.mangi.eta.data.repository

import io.github.mangi.eta.agent.model.provider.AgentModelClient.ConversationMessage
import io.github.mangi.eta.agent.roleplay.RoleplayMessageState
import io.github.mangi.eta.data.model.ConversationBranchMessage
import org.json.JSONArray

internal class ConversationBranchUnavailable : IllegalStateException("conversation_branch_unavailable")

internal object ConversationBranchBoundary {
    /** A present target must still have a valid, closed boundary inside the compacted history. */
    fun compactedPrefix(
        messages: List<ConversationBranchMessage>,
        history: List<ConversationMessage>,
        roleplay: RoleplayMessageState,
        targetId: String,
    ): List<ConversationMessage>? {
        if (history.none { it.contextSummary }) return null
        val transcriptId = roleplay.links[targetId]?.transcriptMessageId
        if (history.none { matchesTarget(it, transcriptId, targetId) }) return null
        val prefix = resolvePrefix(messages, history, transcriptId, targetId) ?: throw ConversationBranchUnavailable()
        return prefix.takeIf(::summaryFits)
    }

    fun eligibleMessageIds(messages: List<ConversationBranchMessage>, running: Boolean = false): Set<String> = buildSet {
        var candidate: String? = null
        for (message in messages) {
            when (message.type) {
                "user" -> {
                    // 运行中的补充输入仍属于原轮次，不能将补充前的过渡正文当成最终结果。
                    if (!message.id.contains("-supplement-")) candidate?.let(::add)
                    candidate = null
                }
                "assistant" -> candidate = message.id.takeIf { message.hasContent }
                "system_notice" -> if (message.noticeCode != "context_compaction") candidate = null
                "tool_summary" -> Unit
                else -> candidate = null
            }
        }
        if (!running) candidate?.let(::add)
    }

    fun resolve(
        messages: List<ConversationBranchMessage>,
        journal: List<ConversationMessage>,
        roleplay: RoleplayMessageState,
        targetId: String,
    ): List<ConversationMessage> = resolveOrNull(messages, journal, roleplay, targetId)
        ?: throw ConversationBranchUnavailable()

    fun resolveOrNull(
        messages: List<ConversationBranchMessage>,
        journal: List<ConversationMessage>,
        roleplay: RoleplayMessageState,
        targetId: String,
    ): List<ConversationMessage>? =
        resolvePrefix(messages, journal, roleplay.links[targetId]?.transcriptMessageId, targetId)
            ?.takeIf(::summaryFits)

    private fun resolvePrefix(
        messages: List<ConversationBranchMessage>,
        journal: List<ConversationMessage>,
        transcriptId: String?,
        targetId: String,
    ): List<ConversationMessage>? {
        if (targetId !in eligibleMessageIds(messages)) return null
        val matches = journal.withIndex().filter { (_, message) ->
            matchesTarget(message, transcriptId, targetId)
        }
        val longest = matches.maxOfOrNull { it.value.messageId.length }
        val exact = matches.filter { it.value.messageId.length == longest }
        val end = exact.singleOrNull()?.index ?: return null
        val tail = journal.drop(end + 1).takeWhile { it.role != "user" }
        if (tail.any { it.role == "assistant" || it.role == "tool" }) return null
        val prefix = journal.take(end + 1)
        val last = prefix.lastOrNull() ?: return null
        val hasContent = last.content.isNotBlank() || last.contentJson.isNotBlank() && last.contentJson != "null"
        if (last.role != "assistant" || !hasContent) {
            return null
        }
        if (!hasClosedTools(prefix)) return null
        return prefix
    }

    private fun matchesTarget(message: ConversationMessage, transcriptId: String?, targetId: String): Boolean =
        message.role == "assistant" && message.messageId.isNotBlank() &&
            if (transcriptId != null) message.messageId == transcriptId
            else targetId == message.messageId || targetId.startsWith("${message.messageId}-")

    private fun summaryFits(prefix: List<ConversationMessage>): Boolean {
        val turns = prefix.sumOf { it.compactedUserTurns + if (it.role == "user") 1 else 0 }
        return prefix.none { it.contextSummary && it.summaryThroughUserTurn > turns }
    }

    private fun hasClosedTools(messages: List<ConversationMessage>): Boolean {
        val pending = mutableSetOf<String>()
        for (message in messages) {
            when (message.role) {
                "assistant" -> {
                    if (pending.isNotEmpty()) return false
                    if (message.toolCallsJson.isNotBlank()) {
                        val calls = try { JSONArray(message.toolCallsJson) } catch (_: org.json.JSONException) {
                            return false
                        }
                        for (index in 0 until calls.length()) {
                            val id = calls.optJSONObject(index)?.optString("id").orEmpty()
                            if (id.isBlank() || !pending.add(id)) return false
                        }
                    }
                }
                "tool" -> if (!pending.remove(message.toolCallId)) return false
                "user" -> if (pending.isNotEmpty()) return false
            }
        }
        return pending.isEmpty()
    }

    fun remapId(branchId: String, messageId: String): String {
        if (messageId.isBlank()) return messageId
        val prefix = listOf("assistant-", "user-", "greeting-").firstOrNull(messageId::startsWith).orEmpty()
        return "$prefix$branchId-${messageId.removePrefix(prefix)}"
    }
}
