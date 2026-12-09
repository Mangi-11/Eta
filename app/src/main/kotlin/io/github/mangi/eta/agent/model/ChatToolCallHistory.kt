package io.github.mangi.eta.agent.model

/**
 * Chat 请求投影中的工具调用 ID 去重修复，返回新消息列表而不回写持久历史，
 * 只重命名完整且无歧义的工具调用批次。
 */
internal object ChatToolCallHistory {
    fun referencedIds(messages: List<AgentMessage>): Set<String> = buildSet {
        messages.forEach { message ->
            when (message) {
                is AgentMessage.Assistant -> message.blocks
                    .filterIsInstance<AgentAssistantBlock.ToolCall>()
                    .mapNotNull { it.id.takeIf(String::isNotBlank) }
                    .forEach(::add)
                is AgentMessage.ToolResult -> message.toolCallId.takeIf(String::isNotBlank)?.let(::add)
                is AgentMessage.System,
                is AgentMessage.User,
                -> Unit
            }
        }
    }

    fun repairCompleteBatches(messages: List<AgentMessage>): List<AgentMessage> {
        if (messages.isEmpty()) return messages
        val reservedIds = referencedIds(messages).toMutableSet()
        val seenCallIds = mutableSetOf<String>()
        val updated = messages.toMutableList()
        var changed = false

        for (index in updated.indices) {
            val message = updated[index] as? AgentMessage.Assistant ?: continue
            val calls = message.blocks.filterIsInstance<AgentAssistantBlock.ToolCall>()
            if (calls.isEmpty()) continue
            val batch = completeBatch(updated, index, calls)
            if (batch != null) {
                val idRemap = mutableMapOf<String, String>()
                batch.forEachIndexed { callIndex, pair ->
                    if (pair.id in seenCallIds) {
                        val base = "call_eta_history_${index}_$callIndex"
                        var replacement = base
                        var suffix = 1
                        while (!reservedIds.add(replacement)) replacement = "${base}_${suffix++}"
                        idRemap[pair.id] = replacement
                    }
                }
                if (idRemap.isNotEmpty()) {
                    changed = true
                    updated[index] = message.copy(
                        blocks = message.blocks.map { block ->
                            if (block is AgentAssistantBlock.ToolCall) {
                                val renamed = idRemap[block.id]
                                if (renamed != null) block.copy(id = renamed) else block
                            } else {
                                block
                            }
                        },
                    )
                    batch.forEach { pair ->
                        val renamed = idRemap[pair.id]
                        if (renamed != null) {
                            val resultMessage = updated[pair.resultIndex] as AgentMessage.ToolResult
                            updated[pair.resultIndex] = resultMessage.copy(toolCallId = renamed)
                        }
                    }
                }
            }
            // 歧义批次保持原样，其已有 ID 仍不能与后续可修复批次重用。
            (updated[index] as AgentMessage.Assistant).blocks
                .filterIsInstance<AgentAssistantBlock.ToolCall>()
                .mapNotNull { it.id.takeIf(String::isNotBlank) }
                .forEach(seenCallIds::add)
        }
        return if (changed) updated.toList() else messages
    }

    private fun completeBatch(
        messages: List<AgentMessage>,
        assistantIndex: Int,
        calls: List<AgentAssistantBlock.ToolCall>,
    ): List<CallResultPair>? {
        val callIds = linkedSetOf<String>()
        for (call in calls) {
            val id = call.id.takeIf(String::isNotBlank) ?: return null
            if (!callIds.add(id)) return null
        }
        val resultIndexById = mutableMapOf<String, Int>()
        var cursor = assistantIndex + 1
        while (cursor < messages.size) {
            val result = messages[cursor] as? AgentMessage.ToolResult ?: break
            val id = result.toolCallId.takeIf(String::isNotBlank) ?: return null
            if (id !in callIds || resultIndexById.put(id, cursor) != null) return null
            cursor++
        }
        if (callIds != resultIndexById.keys) return null
        return callIds.map { id -> CallResultPair(id = id, resultIndex = resultIndexById.getValue(id)) }
    }

    private data class CallResultPair(
        val id: String,
        val resultIndex: Int,
    )
}
