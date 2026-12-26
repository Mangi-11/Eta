package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.agent.model.AgentComposerDirectives
import io.github.mangi.eta.agent.model.AgentComposerDirectivesCodec
import io.github.mangi.eta.agent.model.AgentComposerMessageCodec
import io.github.mangi.eta.agent.model.AgentContextReference
import io.github.mangi.eta.agent.model.AgentExplicitSkillInvocation
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.agent.model.AgentMindVaultTarget
import io.github.mangi.eta.agent.model.AgentParsedUserMessage
import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerTokenDeletePolicy
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.model.PendingFileReferenceUi

/** 发送前对纯文本输入直接键入本地斜杠指令的拦截解析结果。 */
internal sealed interface ComposerDirectCommandIntent {
    data class Builtin(val commandId: String) : ComposerDirectCommandIntent
}

/** 结合内联胶囊与附件条解析后的单轮发送载荷。 */
internal data class ComposerResolvedSubmission(
    val requestText: String,
    val mergedFileReferences: List<AgentFileReference>,
    val explicitSkills: List<AgentExplicitSkillInvocation>,
    val directives: AgentComposerDirectives,
) {
    val hasDirectives: Boolean get() = !directives.isEmpty
}

/**
 * 将编辑器原文、内联 Token 与 `+` 附件条归并为单一、去重、无双轨冲突的发送与编辑载荷。
 */
internal object ComposerSubmissionResolver {

    const val MAX_CONVERSATION_REFERENCES_PER_MESSAGE = 3

    private val DIRECT_SESSION_MENTION_REGEX = Regex(
        "(?i)[@＠]session:([A-Za-z0-9._:-]{1,128})",
    )

    /** 匹配直接粘贴的 Eta 真实会话 ID（`conv-*` / `assistant-*` / `archive-*` / 标准 UUID）。 */
    private val DIRECT_BARE_CONVERSATION_ID_REGEX = Regex(
        "(?i)[@＠]((?:conv-|assistant-|archive-)[A-Za-z0-9_-]{4,120}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})",
    )

    /**
     * 当用户手动完整输入无参内置指令后直接点发送（例如 `/compact`、`/terminal`）时，
     * 在前置层直接拦截为本地指令，避免把控制命令原样发给模型。
     */
    fun parseDirectSlashCommand(
        rawText: String,
        inlineTokens: List<ComposerInlineToken>,
        isEditingMessage: Boolean,
    ): ComposerDirectCommandIntent? {
        if (isEditingMessage) return null
        if (inlineTokens.isNotEmpty()) return null
        val trimmed = rawText.trim()
        if (trimmed.length < 2) return null
        if (trimmed[0] != '/' && trimmed[0] != '／') return null
        if ('\n' in trimmed || '\r' in trimmed) return null

        val body = trimmed.substring(1).trim()
        if (body.isEmpty() || body.any(Char::isWhitespace)) return null
        val commandId = when (body.lowercase()) {
            "compact", "压缩" -> ComposerBuiltinCommandIds.COMPACT
            "stop", "停止" -> ComposerBuiltinCommandIds.STOP
            "terminal", "终端" -> ComposerBuiltinCommandIds.TERMINAL
            "browser", "浏览器" -> ComposerBuiltinCommandIds.BROWSER
            "export", "导出" -> ComposerBuiltinCommandIds.EXPORT
            else -> null
        }
        return commandId?.let(ComposerDirectCommandIntent::Builtin)
    }

    /** 汇总正文、内联 Token 与 `+` 文件附件，统一去重并构造 `AgentComposerDirectives`。 */
    fun resolveSubmission(
        rawText: String,
        inlineTokens: List<ComposerInlineToken>,
        pendingFileReferences: List<PendingFileReferenceUi>,
        conversationsById: Map<String, ConversationSummaryUi> = emptyMap(),
        currentConversationId: String? = null,
    ): ComposerResolvedSubmission {
        val reconciled = ComposerInlineTokenTracker.reconcile(inlineTokens, rawText)
        val skills = mutableListOf<AgentExplicitSkillInvocation>()
        val inlineFiles = mutableListOf<AgentFileReference>()
        val contextRefs = mutableListOf<AgentContextReference>()
        val normalizedSelfId = currentConversationId?.trim()?.takeIf { it.isNotEmpty() }

        // 剥离文首已声明的 `/skill-id` 胶囊文本（持久化后由 Skill 胶囊头承载，正文保持清爽）；
        // `@` 内联胶囊文本保留在正文中以维系句中语序与气泡轻量高亮。
        val leadingSkillRanges = mutableListOf<IntRange>()
        for (token in reconciled) {
            when (val payload = token.payload) {
                is ComposerItemPayload.Skill -> {
                    skills += AgentExplicitSkillInvocation(
                        skillId = payload.skillId,
                        skillName = payload.skillName,
                        description = payload.description,
                        source = payload.source,
                    )
                    if (token.triggerKind == ComposerTriggerKind.SLASH) {
                        leadingSkillRanges += token.start until token.end
                    }
                }
                is ComposerItemPayload.McpRef -> {
                    contextRefs += AgentContextReference.McpHint(
                        serverId = payload.serverId,
                        serverName = payload.serverName,
                        toolName = payload.toolName,
                    )
                }
                is ComposerItemPayload.FileRef -> {
                    inlineFiles += AgentFileReference(
                        displayName = payload.displayName,
                        absolutePath = payload.absolutePath,
                        kind = if (payload.isDirectory) {
                            AgentFileReferenceKind.Directory
                        } else {
                            AgentFileReferenceKind.File
                        },
                    )
                }
                is ComposerItemPayload.MindVaultRef -> {
                    val target = AgentMindVaultTarget.fromVolumeAndSlug(payload.volume, payload.slug)
                    if (target != null) {
                        contextRefs += AgentContextReference.MindVault(target)
                    }
                }
                is ComposerItemPayload.ConversationRef -> {
                    if (normalizedSelfId != null && payload.conversationId.equals(normalizedSelfId, ignoreCase = true)) {
                        continue
                    }
                    contextRefs += AgentContextReference.ConversationSummary(
                        conversationId = payload.conversationId,
                        title = payload.title,
                        summary = "",
                    )
                }
                is ComposerItemPayload.BuiltinCommand -> Unit
            }
        }

        val strippedRequest = stripRanges(rawText, leadingSkillRanges).trim()
        // 兼容直接粘贴 `@session:<id>` 或 `@<真实会话ID>`（无需点选补全菜单），自动补入跨会话引用交给 Runtime 从 Room 实读完整历史；
        // 排除自引用并按 `canonicalKey` 去重，单条消息最多保留 3 个不同会话引用。
        extractDirectSessionReferences(strippedRequest, conversationsById, normalizedSelfId)
            .forEach { contextRefs += it }
        val mergedFiles = (pendingFileReferences.map { it.reference } + inlineFiles)
            .distinctBy { it.absolutePath }
        val normalizedRefs = capConversationReferences(
            AgentComposerDirectivesCodec.normalizeContextReferences(contextRefs),
        )
        val normalizedDirectives = AgentComposerDirectives(
            explicitSkillIds = AgentComposerDirectivesCodec.normalizeSkillIds(skills.map { it.skillId }),
            contextReferences = normalizedRefs,
        )
        return ComposerResolvedSubmission(
            requestText = strippedRequest,
            mergedFileReferences = mergedFiles,
            explicitSkills = skills.distinctBy { it.skillId.lowercase() },
            directives = normalizedDirectives,
        )
    }

    /** 编辑历史消息时，将持久化消息中的显式 Skill 还原回输入框文首内联胶囊。 */
    fun restoreForEdit(parsed: AgentParsedUserMessage): Pair<String, List<ComposerInlineToken>> {
        if (parsed.explicitSkills.isEmpty()) {
            return parsed.request to emptyList()
        }
        val sb = StringBuilder()
        val tokens = mutableListOf<ComposerInlineToken>()
        parsed.explicitSkills.forEachIndexed { index, skill ->
            val start = sb.length
            val text = "/${skill.skillId}"
            sb.append(text)
            tokens += ComposerInlineToken(
                id = "edit-skill-$index-${skill.skillId}",
                start = start,
                end = sb.length,
                displayText = text,
                triggerKind = ComposerTriggerKind.SLASH,
                useMonospace = true,
                deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                payload = ComposerItemPayload.Skill(
                    skillId = skill.skillId,
                    skillName = skill.skillName,
                    description = skill.description,
                    source = skill.source,
                ),
                argumentHint = "输入任务说明，或直接发送",
            )
            sb.append(' ')
        }
        sb.append(parsed.request)
        return sb.toString() to tokens
    }

    /**
     * 从排队项撤回草稿时，合并保留现有草稿内联胶囊，并同步还原队列项的显式 Skill 与 `@` 上下文引用胶囊。
     */
    fun restoreFromQueued(
        currentDraftText: String,
        currentInlineTokens: List<ComposerInlineToken>,
        queuedContent: String,
        explicitSkills: List<AgentExplicitSkillInvocation>,
        contextReferences: List<AgentContextReference> = emptyList(),
    ): Pair<String, List<ComposerInlineToken>> {
        val validCurrentTokens = ComposerInlineTokenTracker.reconcile(currentInlineTokens, currentDraftText)
        val sb = StringBuilder()
        val restoredTokens = mutableListOf<ComposerInlineToken>()

        // 1. 显式 Skill 还原至草稿最前（仅在当前草稿未携带同名 Skill 时补入，避免重复）。
        val existingSkillIds = validCurrentTokens
            .mapNotNull { (it.payload as? ComposerItemPayload.Skill)?.skillId?.lowercase() }
            .toMutableSet()
        explicitSkills.forEachIndexed { index, skill ->
            if (!existingSkillIds.add(skill.skillId.lowercase())) return@forEachIndexed
            val start = sb.length
            val text = "/${skill.skillId}"
            sb.append(text)
            restoredTokens += ComposerInlineToken(
                id = "recall-skill-$index-${skill.skillId}",
                start = start,
                end = sb.length,
                displayText = text,
                triggerKind = ComposerTriggerKind.SLASH,
                useMonospace = true,
                deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                payload = ComposerItemPayload.Skill(
                    skillId = skill.skillId,
                    skillName = skill.skillName,
                    description = skill.description,
                    source = skill.source,
                ),
                argumentHint = "输入任务说明，或直接发送",
            )
            sb.append(' ')
        }

        // 2. 合并现有草稿并平移其原有内联 Token 偏移。
        val draftTrimmedEnd = currentDraftText.trimEnd()
        if (draftTrimmedEnd.isNotBlank()) {
            val draftOffset = sb.length
            sb.append(draftTrimmedEnd)
            validCurrentTokens
                .filter { it.end <= draftTrimmedEnd.length }
                .forEach { token ->
                    restoredTokens += token.copy(
                        start = token.start + draftOffset,
                        end = token.end + draftOffset,
                    )
                }
        }

        // 3. 合并排队项正文，并在其中定位或补全 `contextReferences` 对应的内联 `@` 胶囊。
        val queuedStart = if (queuedContent.isNotBlank()) {
            if (sb.isNotEmpty() && !sb.endsWith(" ") && !sb.endsWith("\n")) {
                sb.append('\n')
            }
            val start = sb.length
            sb.append(queuedContent)
            start
        } else {
            sb.length
        }

        val existingKeys = restoredTokens.mapTo(mutableSetOf()) { ComposerInlineTokenTracker.dedupeKey(it.payload) }
        contextReferences.forEachIndexed { index, ref ->
            val spec = buildRestoredContextTokenSpec(ref)
            if (!existingKeys.add(ComposerInlineTokenTracker.dedupeKey(spec.payload))) return@forEachIndexed

            // 优先在撤回正文内按候选展示文本原位定位（保持句中语义位置）。
            var matchedText: String? = null
            var matchedIndex = -1
            for (candidate in spec.candidateLabels) {
                val found = sb.indexOf(candidate, startIndex = queuedStart)
                if (found >= 0 && restoredTokens.none { found < it.end && found + candidate.length > it.start }) {
                    matchedText = candidate
                    matchedIndex = found
                    break
                }
            }

            if (matchedIndex >= 0 && matchedText != null) {
                restoredTokens += ComposerInlineToken(
                    id = "recall-ctx-$index-${ref.canonicalKey}",
                    start = matchedIndex,
                    end = matchedIndex + matchedText.length,
                    displayText = matchedText,
                    triggerKind = ComposerTriggerKind.AT,
                    useMonospace = spec.useMonospace,
                    deletePolicy = spec.deletePolicy,
                    payload = spec.payload,
                )
            } else {
                // 正文中不含对应文本时追加至末尾并挂接胶囊，保证上下文指令不丢失。
                if (sb.isNotEmpty() && !sb.endsWith(" ") && !sb.endsWith("\n")) {
                    sb.append(' ')
                }
                val start = sb.length
                val fallbackText = spec.primaryLabel
                sb.append(fallbackText)
                restoredTokens += ComposerInlineToken(
                    id = "recall-ctx-$index-${ref.canonicalKey}",
                    start = start,
                    end = sb.length,
                    displayText = fallbackText,
                    triggerKind = ComposerTriggerKind.AT,
                    useMonospace = spec.useMonospace,
                    deletePolicy = spec.deletePolicy,
                    payload = spec.payload,
                )
            }
        }

        val finalText = sb.toString()
        return finalText to ComposerInlineTokenTracker.reconcile(restoredTokens, finalText)
    }

    private data class RestoredContextTokenSpec(
        val primaryLabel: String,
        val candidateLabels: List<String>,
        val useMonospace: Boolean = false,
        val deletePolicy: ComposerTokenDeletePolicy,
        val payload: ComposerItemPayload,
    )

    private fun buildRestoredContextTokenSpec(ref: AgentContextReference): RestoredContextTokenSpec = when (ref) {
        is AgentContextReference.McpHint -> {
            val formatted = McpSuggestionSupport.formatInlineMcpDisplayText(ref.serverName, ref.toolName)
            RestoredContextTokenSpec(
                primaryLabel = formatted,
                candidateLabels = listOf(formatted, ref.displayLabel),
                useMonospace = true,
                deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                payload = ComposerItemPayload.McpRef(
                    serverId = ref.serverId,
                    serverName = ref.serverName,
                    toolName = ref.toolName,
                ),
            )
        }
        is AgentContextReference.MindVault -> when (val target = ref.target) {
            AgentMindVaultTarget.Memory -> RestoredContextTokenSpec(
                primaryLabel = "@长期记忆",
                candidateLabels = listOf("@长期记忆", "@memory"),
                deletePolicy = ComposerTokenDeletePolicy.ATOMIC_ONE_STEP,
                payload = ComposerItemPayload.MindVaultRef("memory", null, "长期记忆"),
            )
            AgentMindVaultTarget.Focus -> RestoredContextTokenSpec(
                primaryLabel = "@正在跟进",
                candidateLabels = listOf("@正在跟进", "@focus"),
                deletePolicy = ComposerTokenDeletePolicy.ATOMIC_ONE_STEP,
                payload = ComposerItemPayload.MindVaultRef("focus", null, "正在跟进"),
            )
            AgentMindVaultTarget.Rapport -> RestoredContextTokenSpec(
                primaryLabel = "@提醒偏好",
                candidateLabels = listOf("@提醒偏好", "@rapport"),
                deletePolicy = ComposerTokenDeletePolicy.ATOMIC_ONE_STEP,
                payload = ComposerItemPayload.MindVaultRef("rapport", null, "提醒偏好"),
            )
            is AgentMindVaultTarget.Brief -> RestoredContextTokenSpec(
                primaryLabel = "@简报:${target.slug}",
                candidateLabels = listOf("@简报:${target.slug}", "@brief:${target.slug}"),
                deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                payload = ComposerItemPayload.MindVaultRef("brief", target.slug, target.slug),
            )
        }
        is AgentContextReference.ConversationSummary -> {
            val cleanTitle = ref.title.replace(Regex("\\s+"), " ").trim().take(24).ifBlank { ref.conversationId }
            RestoredContextTokenSpec(
                primaryLabel = "@$cleanTitle",
                candidateLabels = listOf("@$cleanTitle", "@${ref.conversationId}", "@session:${ref.conversationId}", ref.displayLabel),
                deletePolicy = ComposerTokenDeletePolicy.ARMED_TWO_STEP,
                payload = ComposerItemPayload.ConversationRef(ref.conversationId, ref.title.ifBlank { cleanTitle }),
            )
        }
    }

    /** 格式化持久化用户消息与标题兜底。 */
    fun formatPersistedUserMessage(submission: ComposerResolvedSubmission): String =
        AgentComposerMessageCodec.format(
            request = submission.requestText,
            fileReferences = submission.mergedFileReferences,
            explicitSkills = submission.explicitSkills,
        )

    private fun stripRanges(text: String, ranges: List<IntRange>): String {
        if (ranges.isEmpty()) return text
        val sorted = ranges.sortedBy { it.first }
        val sb = StringBuilder(text.length)
        var cursor = 0
        for (range in sorted) {
            val start = range.first.coerceIn(cursor, text.length)
            val end = (range.last + 1).coerceIn(start, text.length)
            if (start > cursor) sb.append(text, cursor, start)
            cursor = end
            // 顺带吃掉胶囊紧后的单个分隔空格，避免正文首部残留多余空白。
            if (cursor < text.length && text[cursor] == ' ') cursor++
        }
        if (cursor < text.length) sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private fun extractDirectSessionReferences(
        text: String,
        conversationsById: Map<String, ConversationSummaryUi>,
        selfConversationId: String?,
    ): List<AgentContextReference.ConversationSummary> {
        if (text.isEmpty() || ('@' !in text && '＠' !in text)) return emptyList()
        val found = mutableListOf<Pair<Int, AgentContextReference.ConversationSummary>>()

        fun collectMatches(regex: Regex, prefixLen: Int) {
            for (match in regex.findAll(text)) {
                val start = match.range.first
                val prev = text.getOrNull(start - 1)
                if (prev != null && isEmailAdjacentChar(prev)) continue
                val rawId = match.groupValues[1].trimEnd('.', ':', ',', ';')
                if (rawId.isEmpty()) continue
                if (selfConversationId != null && rawId.equals(selfConversationId, ignoreCase = true)) continue
                val end = start + prefixLen + rawId.length
                val after = text.getOrNull(end)
                if (after != null && !isSessionBoundaryAfter(after)) continue
                val known = conversationsById[rawId]
                found += start to AgentContextReference.ConversationSummary(
                    conversationId = rawId,
                    title = known?.title.orEmpty(),
                    summary = "",
                )
            }
        }

        collectMatches(DIRECT_SESSION_MENTION_REGEX, prefixLen = 9) // "@session:"
        collectMatches(DIRECT_BARE_CONVERSATION_ID_REGEX, prefixLen = 1) // "@"
        return found.sortedBy { it.first }.map { it.second }
    }

    private fun capConversationReferences(
        references: List<AgentContextReference>,
    ): List<AgentContextReference> {
        var conversationCount = 0
        return references.filter { ref ->
            if (ref is AgentContextReference.ConversationSummary) {
                conversationCount++
                conversationCount <= MAX_CONVERSATION_REFERENCES_PER_MESSAGE
            } else {
                true
            }
        }
    }

    private fun isEmailAdjacentChar(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '_' || ch == '-'

    private fun isSessionBoundaryAfter(ch: Char): Boolean =
        ch.isWhitespace() || ch in ",.;:!?，。；：！？、)）]】》\"'’”"
}
