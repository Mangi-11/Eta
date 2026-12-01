package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.provider.AgentProviderClient
import io.github.mangi.eta.agent.model.provider.AnthropicEphemeralState
import io.github.mangi.eta.agent.model.provider.EndpointKind
import io.github.mangi.eta.agent.model.provider.ProviderCapabilities
import io.github.mangi.eta.agent.model.provider.ProviderEvent
import io.github.mangi.eta.agent.model.provider.ProviderRequest
import io.github.mangi.eta.agent.model.provider.ProviderResponse
import io.github.mangi.eta.agent.model.provider.openai.ResponsesEphemeralState
import io.github.mangi.eta.agent.model.provider.gemini.GeminiEphemeralState
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentToolOutputFolderTest {
    @Test fun foldsOnlyOldLargeResultsAndKeepsJournalAndPairingIntact() {
        val messages = history()
        val journal = JSONArray((0 until messages.length()).map(messages::getJSONObject))
        val original = journal.toString()
        val pairing = AgentConversationCodec.transcript(messages, 1).map { it.role to it.toolCallId }
        assertTrue(AgentToolOutputFolder.fold(messages, 1).changedMessages > 0)
        assertEquals(original, journal.toString())
        assertEquals(pairing, AgentConversationCodec.transcript(messages, 1).map { it.role to it.toolCallId })
        assertTrue(messages.getJSONObject(3).getString("content").length <= AgentToolOutputFolder.MAX_READ_FILE_FOLDED_CHARS)
        for (i in 7..14) assertEquals(journal.getJSONObject(i * 2 + 1).toString(), messages.getJSONObject(i * 2 + 1).toString())
        for (i in 0 until messages.length()) if (messages.getJSONObject(i).getString("role") != "tool") {
            assertSame(journal.getJSONObject(i), messages.getJSONObject(i))
        }
        assertEquals(0, AgentToolOutputFolder.fold(messages, 1).changedMessages)
    }

    @Test fun pressurePrunerCanFoldSameTurnButPreservesLastEightExchangesAnd120KTail() {
        // 12K 输出由字符尾部主导，20K 输出由最近八组交换主导；均按索引验证保护区。
        for (outputChars in listOf(12_000, 20_000)) {
            val rounds = 200
            val messages = history(rounds = rounds, output = "x".repeat(outputChars), endTurn = false)
            val before = (0 until messages.length()).map { messages.getJSONObject(it).toString() }
            var tailStart = messages.length()
            var tailChars = 0
            while (tailStart > 1 && tailChars < 120_000) tailChars += before[--tailStart].length
            val protectedAssistantStart = 2 + (rounds - 8) * 2
            assertTrue(AgentToolOutputFolder.fold(messages, 1).changedMessages > 0)
            assertTrue(JSONObject(messages.getJSONObject(3).getString("content")).getBoolean("older_tool_output_folded"))
            for (index in minOf(tailStart, protectedAssistantStart) until messages.length()) {
                assertEquals("protected message $index", before[index], messages.getJSONObject(index).toString())
            }
        }
    }

    @Test fun readFileKeepsThreeToSixThousandCharactersAndRangeMetadata() {
        val content = JSONObject().put("tool", "read_file").put("path", "src/File.kt")
            .put("start_line", 10).put("end_line", 900).put("offset", 9).put("limit", 891).put("total_chars", 12_000)
            .put("content", "CODE".repeat(3_000)).toString()
        val messages = history(output = content)
        val before = AgentTokenEstimator.messages(messages)
        val folded = AgentToolOutputFolder.fold(messages, 1)
        assertTrue(folded.changedMessages > 0)
        assertEquals(before - AgentTokenEstimator.messages(messages), folded.savedTokens)
        val result = JSONObject(messages.getJSONObject(3).getString("content"))
        assertEquals("src/File.kt", result.getString("path"))
        assertEquals(10, result.getInt("start_line"))
        assertEquals(900, result.getInt("end_line"))
        assertEquals(9, result.getInt("offset"))
        assertEquals(891, result.getInt("limit"))
        assertEquals(12_000, result.getInt("total_chars"))
        assertTrue(result.getString("preview").length in 3_000..6_000)
        assertTrue(result.getString("preview").contains("不要从头重读"))
        assertFalse(result.getString("preview").contains("分段重读该文件"))
    }


    @Test fun smallContextWindowFoldsOldResultsWithinTheDefaultTail() {
        val messages = history(output = "x".repeat(7_000))
        val original = messages.toString()
        assertEquals(0, AgentToolOutputFolder.fold(messages, 1, contextWindow = null).changedMessages)
        assertEquals(original, messages.toString())

        val expected = JSONArray(original)
        assertEquals(6, AgentToolOutputFolder.fold(expected, 1, contextWindow = 64_000).changedMessages)
        for (index in 14 until messages.length()) {
            assertEquals(messages.getJSONObject(index).toString(), expected.getJSONObject(index).toString())
        }
    }

    @Test fun protectsAtLeast120KOfTailAndDoesNotFoldSmallOrStructuredContent() {
        val short = history(rounds = 14, output = "x".repeat(6_001))
        assertEquals(0, AgentToolOutputFolder.fold(short, 1).changedMessages)
        val messages = history(rounds = 16, output = "x".repeat(12_000))
        val structured = JSONArray().put(JSONObject().put("type", "text").put("text", "image/text".repeat(2_000)))
        messages.getJSONObject(3).put("content", structured)
        messages.getJSONObject(5).put("content", "s".repeat(6_000))
        assertTrue(AgentToolOutputFolder.fold(messages, 1).changedMessages > 0)
        assertSame(structured, messages.getJSONObject(3).getJSONArray("content"))
        assertEquals("s".repeat(6_000), messages.getJSONObject(5).getString("content"))
    }

    @Test fun serialisedEnvelopeIsBoundedAndPreservesExactMetadataAndUnicodeHeadTail() {
        val content = JSONObject().put("ok", false).put("tool", "read_file").put("path", "/a'b\nfile")
            .put("revision", "opaque-exact").put("next_offset_bytes", 16_000).put("code", "PARTIAL")
            .put("partial", true).put("next_cursor", "opaque-cursor")
            .put("content", "HEAD😀" + "\"\\\n\t😀".repeat(3_000) + "TAIL😀").toString()
        val messages = history(output = content)
        AgentToolOutputFolder.fold(messages, 1)
        val raw = messages.getJSONObject(3).getString("content")
        assertTrue(raw.length <= AgentToolOutputFolder.MAX_READ_FILE_FOLDED_CHARS)
        val folded = JSONObject(raw)
        assertEquals("opaque-exact", folded.getString("revision"))
        assertEquals("opaque-cursor", folded.getString("next_cursor"))
        assertEquals(16_000, folded.getInt("next_offset_bytes"))
        assertTrue(folded.getBoolean("partial"))
        val text = folded.getString("preview")
        assertTrue(content.startsWith(text.substringBefore("\n[...")))
        assertTrue(content.endsWith(text.substringAfter("...]\n")))
        text.forEachIndexed { i, c ->
            if (c.isHighSurrogate()) assertTrue(i + 1 < text.length && text[i + 1].isLowSurrogate())
            if (c.isLowSurrogate()) assertTrue(i > 0 && text[i - 1].isHighSurrogate())
        }
    }

    @Test fun oversizedMetadataNeverExpandsTheEnvelopeOrTruncatesAnOpaqueRevision() {
        val content = JSONObject().put("revision", "r".repeat(4_000)).put("path", "p".repeat(4_000))
            .put("content", "body".repeat(4_000)).toString()
        val messages = history(output = content)
        AgentToolOutputFolder.fold(messages, 1)
        val raw = messages.getJSONObject(3).getString("content")
        assertTrue(raw.length <= AgentToolOutputFolder.MAX_READ_FILE_FOLDED_CHARS)
        assertFalse(JSONObject(raw).has("revision"))
        assertFalse(JSONObject(raw).has("path"))
    }

    @Test fun foldingIsMonotonicAndLeavesPreviouslyFoldedPrefixByteStable() {
        val messages = history()
        val folded = linkedMapOf<Int, String>()
        repeat(6) { turn ->
            AgentToolOutputFolder.fold(messages, 1)
            folded.forEach { (index, raw) -> assertEquals(raw, messages.getJSONObject(index).toString()) }
            for (i in 1 until messages.length()) {
                val message = messages.getJSONObject(i)
                if (message.optString("role") == "tool" && message.optString("content").contains("older_tool_output_folded")) {
                    folded[i] = message.toString()
                }
            }
            appendExchange(messages, 15 + turn, "z".repeat(12_000))
            messages.put(AgentConversationCodec.userTextMessage("next $turn"))
        }
        assertTrue(folded.size >= 8)
    }

    @Test fun closedBatchBoundaryProtectsAllSiblingToolResults() {
        val messages = history(rounds = 14, output = "x".repeat(20_000))
        val assistantIndex = 2 + (14 - 8) * 2
        val assistant = messages.getJSONObject(assistantIndex)
        val call = AgentModelClient.ToolCall("sibling", "read_file", "{}")
        assistant.getJSONArray("tool_calls").put(JSONObject().put("id", call.id).put("type", "function")
            .put("function", JSONObject().put("name", call.name).put("arguments", "{}")))
        val sibling = AgentConversationCodec.toolResultMessage(call, AgentModelClient.ToolResult("s".repeat(10_000)))
        val expanded = JSONArray()
        for (i in 0 until messages.length()) {
            expanded.put(messages.getJSONObject(i))
            if (i == assistantIndex + 1) expanded.put(sibling)
        }
        val before = expanded.toString()
        AgentToolOutputFolder.fold(expanded, 1)
        // 边界落在最近八组交换之前，同一组内的兄弟结果必须一起保持原样。
        assertEquals(messages.getJSONObject(assistantIndex + 1).toString(), expanded.getJSONObject(assistantIndex + 1).toString())
        assertSame(sibling, expanded.getJSONObject(assistantIndex + 2))
        assertNotEquals(before, expanded.toString())
    }

    @Test fun incompleteOrMalformedToolBatchesDisableFolding() {
        for (kind in listOf("missing", "orphan", "interleaved")) {
            val messages = history(endTurn = false)
            when (kind) {
                "missing" -> messages.remove(messages.length() - 1)
                "orphan" -> messages.getJSONObject(3).put("tool_call_id", "not-a-call")
                else -> messages.getJSONObject(3).put("role", "user")
            }
            val before = messages.toString()
            assertEquals(kind, 0, AgentToolOutputFolder.fold(messages, 1).changedMessages)
            assertEquals(before, messages.toString())
        }
    }

    @Test fun allSignedProviderChainsLockTheWholePrefixUntilTheChainEnds() {
        for (provider in 0..2) {
            val messages = history()
            messages.remove(messages.length() - 1) // 签名工具链仍在当前用户轮次
            val signed = messages.getJSONObject(messages.length() - 2)
            when (provider) {
                0 -> AnthropicEphemeralState.attachContentBlocks(signed, JSONArray().put(JSONObject()
                    .put("type", "thinking").put("signature", "exact-signature")))
                1 -> GeminiEphemeralState.attachSteps(signed, JSONArray().put(JSONObject()
                    .put("type", "function_call").put("thought_signature", "exact-signature")))
                2 -> ResponsesEphemeralState.attachOutputItems(signed, JSONArray().put(JSONObject()
                    .put("type", "function_call").put("call_id", "call-14")))
            }
            val before = messages.toString()
            val signedBefore = signed.toString()
            assertEquals(0, AgentToolOutputFolder.fold(messages, 1).changedMessages)
            assertEquals(before, messages.toString())
            messages.put(JSONObject().put("role", "assistant").put("content", "done"))
            messages.put(AgentConversationCodec.userTextMessage("next"))
            assertTrue(AgentToolOutputFolder.fold(messages, 1).changedMessages > 0)
            assertEquals(signedBefore, signed.toString())
        }
    }

    @Test fun normalRequestsNeverFoldEvenInLongSingleTurnsOrWhenCompactionIsDisabled() {
        for ((window, enabled) in listOf(575_000 to true, 575_000 to false, 10_000 to false, null to true)) {
            val messages = history(rounds = 45, output = "CODE".repeat(5_000), endTurn = false)
            val before = messages.toString()
            val config = config(window, enabled)
            val session = AgentContextSession(config, messages, 1, "stable", unusedProvider(), AgentRunController(),
                {}, {})
            session.captureRequest()
            session.observeInputTokens(328_000)
            repeat(3) {
                session.prepareRequest(JSONArray())
                session.compact()
                assertEquals(before, messages.toString())
                assertEquals(328_000, session.effectiveTokens())
            }
            session.checkpoint()
            val snapshot = checkNotNull(session.snapshot())
            assertFalse(snapshot.messages.any { it.content.contains("older_tool_output_folded") })
            assertTrue(snapshot.tokenBaseline!!.matches(snapshot.messages, config))
        }
    }

    @Test fun foldingAloneCanMeetThePressureTargetWithoutASummary() {
        val messages = history(rounds = 32, output = "CODE".repeat(5_000), endTurn = false)
        val journal = JSONArray((0 until messages.length()).map(messages::getJSONObject))
        val original = journal.toString()
        val session = AgentContextSession(config(), messages, 1, "pressure", unusedProvider(), AgentRunController(),
            {}, {}, { journal.length() }, enableCacheReuse = true)
        session.captureRequest()
        session.observeInputTokens(459_999)
        session.compact()
        assertEquals(original, messages.toString())

        session.captureRequest()
        session.observeInputTokens(460_000)
        session.compact()
        session.compact()
        val snapshot = checkNotNull(session.snapshot())
        assertFalse(snapshot.messages.any { it.contextSummary })
        assertTrue(snapshot.messages.any { it.content.contains("older_tool_output_folded") })
        assertTrue(snapshot.tokenBaseline!!.matches(snapshot.messages, config()))
        assertTrue(session.effectiveTokens() <= 345_000)
        assertEquals(original, journal.toString())
    }

    @Test fun pressureCompactionUsesTheOriginalPrefixAndCommitsTheFoldedTailWithTheSummary() {
        val output = "CODE".repeat(5_000)
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", "fixed"))
        repeat(6) { turn ->
            messages.put(AgentConversationCodec.userTextMessage("task $turn"))
            repeat(6) { exchange -> appendExchange(messages, turn * 6 + exchange, output) }
        }
        val journal = JSONArray((0 until messages.length()).map(messages::getJSONObject))
        val original = journal.toString()
        val snapshots = mutableListOf<AgentContextSnapshot>()
        var requests = 0
        val summaryProvider = summaryProvider { request ->
            requests++
            assertEquals(original, messages.toString())
            assertFalse(request.messages.toString().contains("older_tool_output_folded"))
            assertTrue(request.messages.getJSONObject(request.messages.length() - 1).getBoolean("_eta_compaction_prompt"))
        }
        val session = AgentContextSession(config(), messages, 1, "pressure", summaryProvider, AgentRunController(),
            {}, snapshots::add, { journal.length() }, enableCacheReuse = true)
        session.observeInputTokens(640_000)
        session.compact()
        assertEquals(1, requests)
        val snapshot = snapshots.single()
        assertTrue(snapshot.messages.any { it.contextSummary })
        assertTrue(snapshot.messages.any { it.content.contains("older_tool_output_folded") })
        assertTrue(snapshot.messages.any { it.toolCallId == "call-35" && it.content == output })
        assertEquals(journal.length(), snapshot.consumedTranscriptMessages)
        assertEquals(original, journal.toString())
    }

    @Test fun emergencyStagesFoldingAlongsideSummarizationAndPreservesTheJournal() {
        val messages = history(rounds = 32, output = "CODE".repeat(5_000), endTurn = false)
        val journal = JSONArray((0 until messages.length()).map(messages::getJSONObject))
        val original = journal.toString()
        assertTrue(AgentToolOutputFolder.fold(JSONArray(original), 1, 575_000).changedMessages > 0)
        val snapshots = mutableListOf<AgentContextSnapshot>()
        val summaryProvider = summaryProvider { request ->
            assertEquals(original, messages.toString())
            assertFalse(request.messages.toString().contains("older_tool_output_folded"))
        }
        val session = AgentContextSession(config(), messages, 1, "emergency", summaryProvider, AgentRunController(),
            {}, snapshots::add, { journal.length() }, enableCacheReuse = true)
        session.captureRequest()
        session.observeInputTokens(580_000)
        session.compact(force = true, emergency = true)

        assertEquals(original, journal.toString())
        assertTrue(snapshots.single().messages.any { it.contextSummary })
        assertEquals(journal.length(), snapshots.single().consumedTranscriptMessages)
    }

    @Test fun emergencyFoldingPersistenceFailureLeavesLivePrefixAndUsageUntouched() {
        val messages = history(rounds = 32, output = "CODE".repeat(5_000), endTurn = false)
        val original = messages.toString()
        val session = AgentContextSession(config(), messages, 1, "atomic", summaryProvider {}, AgentRunController(),
            {}, { error("storage unavailable") })
        session.captureRequest()
        session.observeInputTokens(580_000)
        assertThrows(IllegalStateException::class.java) { session.compact(force = true, emergency = true) }
        assertEquals(original, messages.toString())
        assertEquals(580_000, session.effectiveTokens())
        assertNull(session.snapshot())
    }

    @Test fun cancelledEmergencyFoldingAndFailedFinalSummaryKeepTheLivePrefix() {
        val controller = AgentRunController()
        val messages = history(rounds = 32, output = "CODE".repeat(5_000), endTurn = false)
        val original = messages.toString()
        val cancelled = AgentContextSession(config(), messages, 1, "cancelled", unusedProvider(), controller,
            {}, { fail("cancelled pruning must not persist") })
        controller.cancel()
        assertThrows(Exception::class.java) { cancelled.compact(force = true, emergency = true) }
        assertEquals(original, messages.toString())

        val finalSession = AgentContextSession(config(), messages, 1, "final", summaryProvider {}, AgentRunController(),
            {}, { error("storage unavailable") })
        finalSession.captureRequest()
        finalSession.observeInputTokens(460_000)
        finalSession.compact(final = true)
        assertEquals(original, messages.toString())
        assertNotNull(finalSession.snapshot())
    }

    private fun summaryProvider(checkRequest: (ProviderRequest) -> Unit) = object : AgentProviderClient by unusedProvider() {
        override fun complete(request: ProviderRequest, runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit): ProviderResponse {
            checkRequest(request)
            return ProviderResponse(JSONObject().put("role", "assistant").put("content", "Completed tasks")
                .put("finish_reason", "stop"))
        }
    }

    private fun config(window: Int? = 575_000, enabled: Boolean = true) = AgentModelClient.ModelConfig(
        baseUrl = "https://example.invalid", apiKey = "key", model = "fixture", systemPrompt = "",
        contextWindow = window, autoCompactionEnabled = enabled,
    )

    private fun unusedProvider() = object : AgentProviderClient {
        override val id = "unused"
        override val capabilities = ProviderCapabilities(EndpointKind.CHAT_COMPLETIONS, true, true, false, false, false, true)
        override fun complete(request: ProviderRequest, runController: AgentRunController,
            onEvent: (ProviderEvent) -> Unit): ProviderResponse = error("No summary expected")
    }

    private fun history(rounds: Int = 14, output: String = "x".repeat(12_000), endTurn: Boolean = true) = JSONArray()
        .put(JSONObject().put("role", "system").put("content", "fixed"))
        .put(AgentConversationCodec.userTextMessage("one task")).also { messages ->
            for (i in 1..rounds) appendExchange(messages, i, output)
            if (endTurn) messages.put(AgentConversationCodec.userTextMessage("next task"))
        }

    private fun appendExchange(messages: JSONArray, round: Int, output: String) {
        val call = AgentModelClient.ToolCall("call-$round", "read_file", "{}")
        messages.put(AgentConversationCodec.assistantHistoryMessage(JSONObject().put("content", ""), listOf(call)))
        messages.put(AgentConversationCodec.toolResultMessage(call, AgentModelClient.ToolResult(output)))
    }
}
