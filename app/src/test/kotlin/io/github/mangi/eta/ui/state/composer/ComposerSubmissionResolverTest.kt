package io.github.mangi.eta.ui.state.composer

import io.github.mangi.eta.agent.model.AgentComposerMessageCodec
import io.github.mangi.eta.agent.model.AgentContextReference
import io.github.mangi.eta.agent.model.AgentFileReference
import io.github.mangi.eta.agent.model.AgentFileReferenceKind
import io.github.mangi.eta.agent.model.AgentMindVaultTarget
import io.github.mangi.eta.ui.model.ComposerInlineToken
import io.github.mangi.eta.ui.model.ComposerItemPayload
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import io.github.mangi.eta.ui.model.ConversationModeUi
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.model.PendingFileReferenceUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerSubmissionResolverTest {

    @Test
    fun interceptsDirectTypedSlashCommandsAndIgnoresRemovedOrEditMode() {
        val compact = ComposerSubmissionResolver.parseDirectSlashCommand(
            rawText = "/compact",
            inlineTokens = emptyList(),
            isEditingMessage = false,
        )
        assertEquals(ComposerDirectCommandIntent.Builtin(ComposerBuiltinCommandIds.COMPACT), compact)

        val fullWidthTerminal = ComposerSubmissionResolver.parseDirectSlashCommand(
            rawText = "／终端",
            inlineTokens = emptyList(),
            isEditingMessage = false,
        )
        assertEquals(ComposerDirectCommandIntent.Builtin(ComposerBuiltinCommandIds.TERMINAL), fullWidthTerminal)

        // 已移除的冗余命令及不属于 `/` 的 `/mcp` 均不再拦截
        assertNull(ComposerSubmissionResolver.parseDirectSlashCommand("/mcp", emptyList(), isEditingMessage = false))
        assertNull(ComposerSubmissionResolver.parseDirectSlashCommand("/new", emptyList(), isEditingMessage = false))
        assertNull(ComposerSubmissionResolver.parseDirectSlashCommand("/model", emptyList(), isEditingMessage = false))
        assertNull(ComposerSubmissionResolver.parseDirectSlashCommand("/think high", emptyList(), isEditingMessage = false))

        assertNull(
            ComposerSubmissionResolver.parseDirectSlashCommand(
                rawText = "/compact",
                inlineTokens = emptyList(),
                isEditingMessage = true,
            ),
        )
    }

    @Test
    fun mergesInlineFilesWithAttachmentStripWithoutDuplicatesAndExtractsDirectives() {
        val raw = "/skill-creator 分析 @a.kt 和 @focus 并参考 @旧会话"
        val skillStart = 0
        val fileStart = raw.indexOf("@a.kt")
        val focusStart = raw.indexOf("@focus")
        val chatStart = raw.indexOf("@旧会话")

        val tokens = listOf(
            ComposerInlineToken(
                id = "t1",
                start = skillStart,
                end = "/skill-creator".length,
                displayText = "/skill-creator",
                triggerKind = ComposerTriggerKind.SLASH,
                payload = ComposerItemPayload.Skill("skill-creator", "Skill Creator", "创建技能", "builtin"),
            ),
            ComposerInlineToken(
                id = "t2",
                start = fileStart,
                end = fileStart + "@a.kt".length,
                displayText = "@a.kt",
                triggerKind = ComposerTriggerKind.AT,
                payload = ComposerItemPayload.FileRef("a.kt", "/w/a.kt", false),
            ),
            ComposerInlineToken(
                id = "t4",
                start = focusStart,
                end = focusStart + "@focus".length,
                displayText = "@focus",
                triggerKind = ComposerTriggerKind.AT,
                payload = ComposerItemPayload.MindVaultRef("focus", null, "正在跟进"),
            ),
            ComposerInlineToken(
                id = "t5",
                start = chatStart,
                end = chatStart + "@旧会话".length,
                displayText = "@旧会话",
                triggerKind = ComposerTriggerKind.AT,
                payload = ComposerItemPayload.ConversationRef("conv-9", "旧会话"),
            ),
        )
        // `+` 附件条中恰好已有同一路径 `/w/a.kt` 与另一文件 `/w/b.kt`
        val pendingFiles = listOf(
            PendingFileReferenceUi("f1", AgentFileReference("a.kt", "/w/a.kt", AgentFileReferenceKind.File)),
            PendingFileReferenceUi("f2", AgentFileReference("b.kt", "/w/b.kt", AgentFileReferenceKind.File)),
        )
        val convMap = mapOf(
            "conv-9" to ConversationSummaryUi(
                id = "conv-9",
                title = "旧会话",
                preview = "之前的架构讨论摘要",
                timeLabel = "昨天",
                mode = ConversationModeUi.Chat,
            ),
        )

        val resolved = ComposerSubmissionResolver.resolveSubmission(
            rawText = raw,
            inlineTokens = tokens,
            pendingFileReferences = pendingFiles,
            conversationsById = convMap,
        )

        assertEquals("分析 @a.kt 和 @focus 并参考 @旧会话", resolved.requestText)
        assertEquals(listOf("/w/a.kt", "/w/b.kt"), resolved.mergedFileReferences.map { it.absolutePath })
        assertEquals(listOf("skill-creator"), resolved.directives.explicitSkillIds)
        assertEquals(2, resolved.directives.contextReferences.size)
        assertTrue(AgentContextReference.MindVault(AgentMindVaultTarget.Focus) in resolved.directives.contextReferences)
        assertTrue(
            AgentContextReference.ConversationSummary("conv-9", "旧会话", "") in resolved.directives.contextReferences,
        )

        // 验证持久化编码与编辑还原闭环
        val persisted = ComposerSubmissionResolver.formatPersistedUserMessage(resolved)
        val parsed = AgentComposerMessageCodec.parse(persisted)
        assertEquals(1, parsed.explicitSkills.size)
        assertEquals("skill-creator", parsed.explicitSkills.single().skillId)
        val (restoredText, restoredTokens) = ComposerSubmissionResolver.restoreForEdit(parsed)
        assertTrue(restoredText.startsWith("/skill-creator 分析"))
        assertEquals(1, restoredTokens.size)
        assertEquals(0, restoredTokens.single().start)
    }

    @Test
    fun restoreFromQueuedReconstructsSkillsAndContextReferencesWithoutLosingDraftTokens() {
        val existingDraft = "继续补充 @长期记忆"
        val existingTokens = listOf(
            ComposerInlineToken(
                id = "draft-mem",
                start = 5,
                end = 10,
                displayText = "@长期记忆",
                triggerKind = ComposerTriggerKind.AT,
                payload = ComposerItemPayload.MindVaultRef("memory", null, "长期记忆"),
            ),
        )
        val (restoredText, restoredTokens) = ComposerSubmissionResolver.restoreFromQueued(
            currentDraftText = existingDraft,
            currentInlineTokens = existingTokens,
            queuedContent = "参考 @正在跟进",
            explicitSkills = listOf(
                io.github.mangi.eta.agent.model.AgentExplicitSkillInvocation(
                    skillId = "skill-creator",
                    skillName = "Skill Creator",
                    source = "builtin",
                ),
            ),
            contextReferences = listOf(
                AgentContextReference.MindVault(AgentMindVaultTarget.Focus),
                AgentContextReference.ConversationSummary("conv-2", "上次会话", ""),
                AgentContextReference.McpHint("srv-gh", "GitHub", "search_code"),
            ),
        )

        assertTrue(restoredText.startsWith("/skill-creator 继续补充 @长期记忆"))
        assertTrue(restoredText.contains("参考 @正在跟进"))
        assertTrue(restoredText.contains("@上次会话"))
        assertTrue(restoredText.contains("@MCP:GitHub/search_code"))
        assertEquals(5, restoredTokens.size)
        val keys = restoredTokens.map { ComposerInlineTokenTracker.dedupeKey(it.payload) }.toSet()
        assertTrue("skill:skill-creator" in keys)
        assertTrue("mind:memory:" in keys)
        assertTrue("mind:focus:" in keys)
        assertTrue("chat:conv-2" in keys)
        assertTrue("mcp:srv-gh:search_code" in keys)
    }

    @Test
    fun parsesDirectPastedBareAndSessionIdsRejectsSelfAndCapsAtThree() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        val raw = "继续 @conv-old-42，对比 ＠SESSION:conv-other-99、@$uuid、@archive-0123456789abcdef01234567；" +
            "排除自身 @conv-self-01 与邮箱 foo@conv-bad-01.com"
        val resolved = ComposerSubmissionResolver.resolveSubmission(
            rawText = raw,
            inlineTokens = emptyList(),
            pendingFileReferences = emptyList(),
            conversationsById = mapOf(
                "conv-old-42" to ConversationSummaryUi(
                    id = "conv-old-42",
                    title = "老会话",
                    preview = "摘要",
                    timeLabel = "上周",
                    mode = ConversationModeUi.Chat,
                ),
            ),
            currentConversationId = "conv-self-01",
        )

        val convRefs = resolved.directives.contextReferences
            .filterIsInstance<AgentContextReference.ConversationSummary>()
        // 拒绝自引用、豁免邮箱，且单条消息最多保留 3 个不同会话引用（按出现顺序取前 3）
        assertEquals(listOf("conv-old-42", "conv-other-99", uuid), convRefs.map { it.conversationId })
        assertEquals("老会话", convRefs[0].title)

        // 若同 ID 同时存在内联胶囊与直接粘贴，仅保留一条且不重复。
        val token = ComposerInlineToken(
            id = "tok-chat",
            start = 3,
            end = 7,
            displayText = "@老会话",
            triggerKind = ComposerTriggerKind.AT,
            payload = ComposerItemPayload.ConversationRef("conv-old-42", "老会话"),
        )
        val deduped = ComposerSubmissionResolver.resolveSubmission(
            rawText = "参考 @老会话 以及 @conv-old-42 和 @session:conv-old-42",
            inlineTokens = listOf(token),
            pendingFileReferences = emptyList(),
            currentConversationId = "conv-self-01",
        )
        assertEquals(
            1,
            deduped.directives.contextReferences.filterIsInstance<AgentContextReference.ConversationSummary>().size,
        )
    }
}
