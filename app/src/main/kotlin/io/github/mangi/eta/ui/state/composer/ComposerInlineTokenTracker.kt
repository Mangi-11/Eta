package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerInputTransformDecision
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerTokenDeletePolicy
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import java.util.UUID

/**
 * 输入框内联 Token 状态跟踪器（纯 Kotlin 同步算法，供 BTF2 `InputTransformation` 直接调用）：
 * - 维护 `[start, end)` 区间偏移与 `draftRev` 版本号；
 * - 在 `composition == null` 且发生单处纯删除触及 Token 时，按策略执行：
 *   - `ATOMIC_ONE_STEP`：一步整块删除；
 *   - `ARMED_TWO_STEP`：首按回滚缓冲并点亮 `armedTokenId`，再按整块删除；
 * - 任何插入、光标移离或跨区间替换都会自动解除 `armedTokenId`，避免残留幽灵选态。
 */
internal object ComposerInlineTokenTracker {

    /**
     * 在 `BasicTextField` 的 `InputTransformation` 内同步裁决单次缓冲变化。
     *
     * @param tokens 当前已确认的内联 Token 列表
     * @param armedTokenId 当前处于两步预删高亮态的 Token ID
     * @param origStart 变更前原文中的起始索引（inclusive）
     * @param origEnd 变更前原文中的结束索引（exclusive）
     * @param newStart 变更后文本中的起始索引（inclusive）
     * @param newEnd 变更后文本中的结束索引（exclusive）
     * @param newText 变更后完整文本（用于最终一致性校验）
     * @param isComposing 当前 IME 是否处于拼音/组字组合态（组合态绝不触发原子删除或回滚）
     */
    fun evaluateInputChange(
        tokens: List<ComposerInlineToken>,
        armedTokenId: String?,
        origStart: Int,
        origEnd: Int,
        newStart: Int,
        newEnd: Int,
        newText: String,
        isComposing: Boolean,
    ): ComposerInputTransformDecision {
        if (tokens.isEmpty()) {
            return ComposerInputTransformDecision(
                tokens = emptyList(),
                armedTokenId = null,
            )
        }

        val isPureDeletion = newStart == newEnd && origEnd > origStart
        if (!isComposing && isPureDeletion) {
            val touched = tokens.firstOrNull { token ->
                origStart < token.end && origEnd > token.start
            }
            if (touched != null) {
                val shouldArmFirst = touched.deletePolicy == ComposerTokenDeletePolicy.ARMED_TWO_STEP &&
                    armedTokenId != touched.id &&
                    (origEnd - origStart) == 1 &&
                    origEnd == touched.end
                if (shouldArmFirst) {
                    return ComposerInputTransformDecision(
                        tokens = tokens,
                        armedTokenId = touched.id,
                        revertBufferChange = true,
                        expandDeleteRange = null,
                        draftRevDelta = 0,
                    )
                }

                // 确认整块删除该 Token（覆盖整段 `[touched.start, touched.end)`）。
                val delStart = minOf(origStart, touched.start)
                val delEnd = maxOf(origEnd, touched.end)
                val delta = -(delEnd - delStart)
                val remaining = buildList {
                    for (token in tokens) {
                        when {
                            token.id == touched.id -> Unit
                            token.end <= delStart -> add(token)
                            token.start >= delEnd -> add(token.shifted(delta))
                            // 跨删波及到的其他 Token 一并移除
                        }
                    }
                }
                return ComposerInputTransformDecision(
                    tokens = remaining,
                    armedTokenId = null,
                    revertBufferChange = false,
                    expandDeleteRange = delStart until delEnd,
                )
            }
        }

        // 普通插入、替换、组字或非 Token 区域删除：平移区间、解锁被破坏的 Token，并清除预删态。
        val delta = (newEnd - newStart) - (origEnd - origStart)
        val updated = buildList {
            for (token in tokens) {
                when {
                    origEnd <= token.start -> add(token.shifted(delta))
                    origStart >= token.end -> add(token)
                    else -> {
                        // 编辑落入 Token 内部，直接解除其胶囊锁定态，转为普通文本。
                    }
                }
            }
        }
        return ComposerInputTransformDecision(
            tokens = reconcile(updated, newText),
            armedTokenId = null,
        )
    }

    /**
     * 计算在 BTF2 `TextFieldBuffer` 已完成原单次删除 `[origStart, origEnd)` 后，
     * 仍需从当前缓冲中删除的剩余区间 `[start, end)`（exclusive），供 `buffer.delete(start, end)` 直接使用。
     */
    fun remainingBufferDeleteBounds(
        expandOriginalRange: IntRange,
        origStart: Int,
        origEnd: Int,
        currentBufferLength: Int,
    ): Pair<Int, Int>? {
        val removedLength = (origEnd - origStart).coerceAtLeast(0)
        val targetStart = expandOriginalRange.first.coerceIn(0, currentBufferLength)
        val targetEndExclusive = (expandOriginalRange.last + 1 - removedLength)
            .coerceIn(targetStart, currentBufferLength)
        return if (targetEndExclusive > targetStart) targetStart to targetEndExclusive else null
    }

    /** 插入一个新内联 Token（替换 `[replaceStart, replaceEnd)` 为 `displayText + trailingSuffix`）。 */
    fun insertToken(
        tokens: List<ComposerInlineToken>,
        replaceStart: Int,
        replaceEnd: Int,
        displayText: String,
        trailingSuffix: String,
        triggerKind: ComposerTriggerKind,
        useMonospace: Boolean,
        deletePolicy: ComposerTokenDeletePolicy,
        payload: ComposerItemPayload,
        argumentHint: String? = null,
        tokenId: String = "tok-${UUID.randomUUID()}",
    ): List<ComposerInlineToken> {
        val insertedLen = displayText.length + trailingSuffix.length
        val delta = insertedLen - (replaceEnd - replaceStart)
        val newToken = ComposerInlineToken(
            id = tokenId,
            start = replaceStart,
            end = replaceStart + displayText.length,
            displayText = displayText,
            triggerKind = triggerKind,
            useMonospace = useMonospace,
            deletePolicy = deletePolicy,
            payload = payload,
            argumentHint = argumentHint,
        )
        return buildList {
            for (token in tokens) {
                when {
                    token.end <= replaceStart -> add(token)
                    token.start >= replaceEnd -> add(token.shifted(delta))
                    // 被替换区间覆盖的旧 Token 丢弃
                }
            }
            add(newToken)
        }.sortedBy { it.start }
    }

    /** 光标或文本变动时校验所有 Token 与实际文本严格一致，剔除越界或文本漂移项。 */
    fun reconcile(
        tokens: List<ComposerInlineToken>,
        text: String,
    ): List<ComposerInlineToken> {
        if (tokens.isEmpty()) return emptyList()
        return tokens.filter { token ->
            token.start >= 0 &&
                token.end <= text.length &&
                token.start < token.end &&
                text.regionMatches(token.start, token.displayText, 0, token.displayText.length)
        }.sortedBy { it.start }
    }

    /** 根据当前文本与已声明的文首命令/Skill，计算是否展示行尾 Ghost 参数提示。 */
    fun resolveGhostArgumentHint(
        text: String,
        tokens: List<ComposerInlineToken>,
        isComposing: Boolean,
    ): String? {
        if (isComposing) return null
        val leadingCommand = tokens.firstOrNull {
            it.triggerKind == ComposerTriggerKind.SLASH && it.start == 0 && !it.argumentHint.isNullOrBlank()
        } ?: return null
        val afterCommand = if (leadingCommand.end <= text.length) {
            text.substring(leadingCommand.end)
        } else {
            return null
        }
        return if (afterCommand.isBlank()) leadingCommand.argumentHint else null
    }

    /** 去重键：用于与 `PendingFileReferenceStrip` 以及同条消息内的重复引用去重。 */
    fun dedupeKey(payload: ComposerItemPayload): String = when (payload) {
        is ComposerItemPayload.FileRef -> "file:${payload.absolutePath}"
        is ComposerItemPayload.Skill -> "skill:${payload.skillId}"
        is ComposerItemPayload.McpRef -> "mcp:${payload.serverId}:${payload.toolName.orEmpty()}"
        is ComposerItemPayload.MindVaultRef -> "mind:${payload.volume}:${payload.slug.orEmpty()}"
        is ComposerItemPayload.ConversationRef -> "chat:${payload.conversationId}"
        is ComposerItemPayload.BuiltinCommand -> "cmd:${payload.commandId}"
    }

    private fun ComposerInlineToken.shifted(delta: Int): ComposerInlineToken =
        if (delta == 0) this else copy(start = start + delta, end = end + delta)
}
