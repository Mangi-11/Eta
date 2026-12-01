package io.github.mangi.eta.agent.runtime.ipc

import io.github.mangi.eta.agent.approval.ApprovalDecision
import io.github.mangi.eta.agent.approval.ApprovalRequest
import io.github.mangi.eta.agent.approval.ToolRiskAssessment
import io.github.mangi.eta.agent.approval.ToolRiskClass
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Parcel
import android.util.Base64
import io.github.mangi.eta.agent.media.AgentImageCodec
import io.github.mangi.eta.agent.media.ModelImageBudget
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderTypes
import io.github.mangi.eta.data.model.ReasoningEffort
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import io.github.mangi.eta.agent.runtime.AgentRuntimeSession
import io.github.mangi.eta.agent.runtime.AgentTokenUsage
import io.github.mangi.eta.agent.runtime.SearchSuggestionsPayload
import io.github.mangi.eta.agent.runtime.archive.recoveryProjection
import io.github.mangi.eta.agent.runtime.archive.replayProjection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 36])
class AgentRuntimeWireTest {
    @Test
    fun approvalAndProactiveMetadataRoundTripAcrossBinder() {
        val request = ApprovalRequest("approval", "run", "chat", "terminal", "删除文件",
            ToolRiskAssessment(ToolRiskClass.DESTRUCTIVE, "删除"), true, false, 10L, 180_000L)
        val pending = AgentEvent.ApprovalPending(request)
        val resolved = AgentEvent.ApprovalResolved(request.id, ApprovalDecision.ALLOW_ONCE)
        listOf(pending, resolved).forEach {
            assertEquals(it, AgentRuntimeWire.eventFromBundle(AgentRuntimeWire.eventToBundle(it)))
            assertNull(it.recoveryProjection())
        }
        assertEquals(request.id to ApprovalDecision.DENY, AgentRuntimeWire.approvalDecisionFromBundle(
            AgentRuntimeWire.approvalDecisionBundle(request.id, ApprovalDecision.DENY),
        ))
        val run = AgentRuntimeWire.RunRequest("run", "check", AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid", apiKey = "fixture", model = "fixture", systemPrompt = "",
        ), emptyList(), proactiveOrigin = ProactiveTurnOrigin.GOAL_CHECK, proactiveSourceId = "goal")
        val decoded = AgentRuntimeWire.runRequestFromBundle(AgentRuntimeWire.toLegacyBundle(run))
        assertEquals(run.proactiveOrigin, decoded.proactiveOrigin)
        assertEquals("goal", decoded.proactiveSourceId)
        val result = AgentRuntimeWire.RunResult("run", true, "done", proactiveMetaJson = """{"feed":[]}""",
            origin = ProactiveTurnOrigin.FEED.wireValue)
        assertEquals(result, AgentRuntimeWire.runResultFromBundle(AgentRuntimeWire.toBundle(result)))
    }

    @Test fun supplementEventWireDefaultsToUserAndPreservesBackgroundSource() {
        val old = AgentRuntimeWire.eventToBundle(AgentEvent.UserSupplementReceived(1, "旧补充"))
        old.remove("source")
        assertEquals(AgentRuntimeWire.SUPPLEMENT_SOURCE_USER,
            (AgentRuntimeWire.eventFromBundle(old) as AgentEvent.UserSupplementReceived).source)
        val job = AgentEvent.UserSupplementReceived(2, "命令完成", AgentRuntimeWire.SUPPLEMENT_SOURCE_BACKGROUND_JOB)
        assertEquals(job, AgentRuntimeWire.eventFromBundle(AgentRuntimeWire.eventToBundle(job)))
        assertEquals(job, AgentEventJsonCodec.decode(AgentEventJsonCodec.encode(job)))
    }

    @Test
    fun searchSuggestionsCapabilityIsOptionalAndHtmlIsNeverDurable() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "search", prompt = "测试", images = emptyList(),
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid", apiKey = "fixture", model = "fixture", systemPrompt = "",
                supportsSearchSuggestions = true,
            ),
        )
        val bundle = AgentRuntimeWire.toLegacyBundle(request)
        assertTrue(AgentRuntimeWire.runRequestFromBundle(bundle).config.supportsSearchSuggestions)
        bundle.remove("supports_search_suggestions")
        assertFalse(AgentRuntimeWire.runRequestFromBundle(bundle).config.supportsSearchSuggestions)

        val event = AgentEvent.SearchSuggestions(2, 4, "<div>搜索建议</div>")
        assertEquals(event, AgentRuntimeWire.eventFromBundle(AgentRuntimeWire.eventToBundle(event)))
        assertNull(event.recoveryProjection())
        assertEquals(event, event.replayProjection())
        assertThrows(IllegalArgumentException::class.java) { AgentEventJsonCodec.encode(event) }
        assertNull(AgentEventJsonCodec.decode("""{"type":"search_suggestions","round":2,"index":4,"html":"不得恢复"}"""))
        val oversized = AgentRuntimeWire.eventToBundle(event).apply {
            putString("html", "中".repeat(SearchSuggestionsPayload.MAX_HTML_BYTES))
        }
        assertNull(AgentRuntimeWire.eventFromBundle(oversized))
        assertFalse(event.toLogLine().contains("搜索建议"))
    }

    @Test
    fun oauthWireCarriesOnlyAuthenticationModeAndDropsLegacySecrets() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "oauth-wire", prompt = "测试", images = emptyList(),
            config = AgentModelClient.ModelConfig(
                providerId = "oauth-provider", authMode = ProviderAuthModes.OPENAI_CHATGPT,
                baseUrl = "https://api.openai.com/v1", apiKey = "fixture-must-not-cross-ipc",
                model = "fixture", systemPrompt = "",
            ),
        )
        val bundle = AgentRuntimeWire.toLegacyBundle(request)
        assertEquals(ProviderAuthModes.OPENAI_CHATGPT, bundle.getString("auth_mode"))
        assertEquals("", bundle.getString("api_key"))
        bundle.putString("api_key", "fixture-untrusted-bundle-secret")
        val restored = AgentRuntimeWire.runRequestFromBundle(bundle)
        assertEquals("", restored.config.apiKey)
        assertEquals(ProviderAuthModes.OPENAI_CHATGPT, restored.config.authMode)

        bundle.remove("auth_mode")
        val legacy = AgentRuntimeWire.runRequestFromBundle(bundle)
        assertEquals(ProviderAuthModes.API_KEY, legacy.config.authMode)
        assertEquals("fixture-untrusted-bundle-secret", legacy.config.apiKey)
    }

    @Test
    fun automaticCompactionSettingSurvivesIpcAndDefaultsForOldRequests() {
        val config = AgentModelClient.ModelConfig(
            baseUrl = "https://example.invalid", apiKey = "fixture", model = "fixture", systemPrompt = "",
            contextWindow = 900_000,
            reasoningEffort = ReasoningEffort.OFF,
        )
        for (enabled in listOf(false, true)) {
            val request = AgentRuntimeWire.RunRequest(
                runId = "automatic-compaction", prompt = "继续", config = config.copy(autoCompactionEnabled = enabled),
                images = emptyList(),
            )
            val bundle = AgentRuntimeWire.toLegacyBundle(request)
            assertEquals(request, AgentRuntimeWire.runRequestFromBundle(bundle))
            bundle.remove("auto_compaction_enabled")
            assertTrue(AgentRuntimeWire.runRequestFromBundle(bundle).config.autoCompactionEnabled)
        }
    }

    @Test
    fun compactionUsageIsOptionalAndOldMeasuredFieldsRemainReadable() {
        for (event in listOf(
            AgentEvent.ContextCompaction("manual", "started"),
            AgentEvent.ContextCompaction("automatic", "completed", tokensBefore = 765_000),
            AgentEvent.ContextCompaction("legacy", "completed", tokensBefore = 9_000, tokensAfter = 2_000),
            AgentEvent.ContextCompaction(
                operationId = "rich",
                phase = "completed",
                tokensBefore = 100_000,
                usage = AgentTokenUsage(
                    inputTokens = 98_000,
                    outputTokens = 1_200,
                    cachedTokens = 94_000,
                    cacheWriteTokens = 1_000,
                    requestKind = AgentTokenUsage.REQUEST_KIND_COMPACTION,
                ),
                archiveId = "fold-2",
            ),
        )) {
            val bundle = AgentRuntimeWire.eventToBundle(event)
            assertEquals(event.tokensBefore != null, bundle.containsKey("tokens_before"))
            assertEquals(event.tokensAfter != null, bundle.containsKey("tokens_after"))
            assertEquals(event, AgentRuntimeWire.eventFromBundle(bundle))
            assertEquals(event, AgentEventJsonCodec.decode(AgentEventJsonCodec.encode(event)))
        }
    }

    @Test
    fun screenshotsKeepExactBytesAndFormatAcrossDescriptorAndInlineTransport() {
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.argb(128, 96, 128, 192))
        }
        try {
            for ((format, mime) in listOf(
                Bitmap.CompressFormat.PNG to "image/png",
                Bitmap.CompressFormat.JPEG to "image/jpeg",
                Bitmap.CompressFormat.WEBP_LOSSLESS to "image/webp",
            )) {
                val original = ByteArrayOutputStream().use { output ->
                    assertTrue(bitmap.compress(format, 83, output))
                    output.toByteArray()
                }
                val image = AgentImageCodec.fromScreenBytes(original, "custom_capture_label", mime)
                val request = AgentRuntimeWire.RunRequest(
                    runId = "raw-screen", prompt = "解释当前屏幕", images = listOf(image),
                    config = AgentModelClient.ModelConfig(
                        baseUrl = "https://example.invalid", apiKey = "fixture", model = "fixture", systemPrompt = "",
                        reasoningEffort = ReasoningEffort.OFF,
                    ),
                )
                AgentRuntimeImageTransfer.prepare(RuntimeEnvironment.getApplication(), request.images).use { prepared ->
                    assertTrue(prepared.images.single().preserveOriginal)
                    val result = AgentRuntimeImageTransfer.materialize(AgentRuntimeWire.incomingRunRequestFromBundle(
                        AgentRuntimeWire.toBundle(request, prepared.images),
                    )).images.single()
                    assertEquals(mime, result.mimeType)
                    assertTrue(result.preserveOriginal)
                    assertEquals(32, result.width)
                    assertEquals(24, result.height)
                    assertArrayEquals(original, Base64.decode(result.reference.substringAfter("base64,"), Base64.DEFAULT))
                }
                val inline = AgentRuntimeWire.toLegacyBundle(request)
                assertEquals(request, AgentRuntimeWire.runRequestFromBundle(inline))
                val restored = AgentRuntimeImageTransfer.materialize(
                    AgentRuntimeWire.incomingRunRequestFromBundle(inline),
                ).images.single()
                assertEquals(mime, restored.mimeType)
                assertTrue(restored.preserveOriginal)
                assertArrayEquals(original, Base64.decode(restored.reference.substringAfter("base64,"), Base64.DEFAULT))
                val imageBundle = inline.getParcelableArrayList("images", android.os.Bundle::class.java)!!.single()
                imageBundle.remove("preserve_original")
                assertFalse(AgentRuntimeWire.runRequestFromBundle(inline).images.single().preserveOriginal)
            }
        } finally { bitmap.recycle() }
    }

    @Test
    fun assistantScreenContextRoundTripsSeparatelyFromPromptAndDefaultsForOldSenders() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "assistant-context", prompt = "这是什么？", images = emptyList(),
            config = AgentModelClient.ModelConfig(baseUrl = "https://example.invalid", apiKey = "test", model = "test", systemPrompt = "", reasoningEffort = ReasoningEffort.OFF),
            assistantScreenContext = "当前应用与画面内容",
        )
        val bundle = AgentRuntimeWire.toLegacyBundle(request)
        assertEquals(request, AgentRuntimeWire.runRequestFromBundle(bundle))
        bundle.remove("assistant_screen_context")
        val legacy = AgentRuntimeWire.runRequestFromBundle(bundle)
        assertEquals("", legacy.assistantScreenContext)
        assertEquals(request.prompt, legacy.prompt)
        assertThrows(IllegalArgumentException::class.java) {
            AgentRuntimeWire.toLegacyBundle(request.copy(assistantScreenContext = "x".repeat(24_001)))
        }
        bundle.putString("assistant_screen_context", "x".repeat(24_001))
        assertThrows(IllegalArgumentException::class.java) { AgentRuntimeWire.runRequestFromBundle(bundle) }
    }

    @Test
    fun replyRewriteTargetSurvivesRequestResultAndDrain() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "rewrite-1", prompt = "原回复", images = emptyList(),
            config = AgentModelClient.ModelConfig(baseUrl = "https://example.invalid", apiKey = "test", model = "test", systemPrompt = "",
                reasoningEffort = ReasoningEffort.OFF),
            operation = AgentRuntimeWire.OP_REWRITE_REPLY, rewriteTargetMessageId = "assistant-1",
        )
        assertEquals(request, AgentRuntimeWire.runRequestFromBundle(AgentRuntimeWire.toLegacyBundle(request)))
        val result = AgentRuntimeWire.RunResult("rewrite-1", true, "新回复", operation = AgentRuntimeWire.OP_REWRITE_REPLY,
            rewriteTargetMessageId = "assistant-1")
        assertEquals(result, AgentRuntimeWire.runResultFromBundle(AgentRuntimeWire.toBundle(result)))
        val completed = AgentRuntimeWire.CompletedRun(
            AgentRuntimeWire.EntryHandoff("rewrite-1", AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE, "conversation"), result, 1,
        )
        val drained = AgentRuntimeWire.completedRunsFromBundle(AgentRuntimeWire.completedRunsToBundle(listOf(completed))).single()
        assertEquals("assistant-1", drained.result.rewriteTargetMessageId)
        assertEquals(AgentRuntimeWire.OP_REWRITE_REPLY, drained.result.operation)
    }

    @Test
    fun replyRewriteDoesNotAcceptSteering() {
        val session = AgentRuntimeSession("rewrite-1", operation = AgentRuntimeWire.OP_REWRITE_REPLY)
        assertFalse(session.steer("额外请求"))
        assertNull(session.steer("额外请求") { AgentEvent.UserSupplementReceived(1, "额外请求") })
    }

    @Test
    fun contextSnapshotRoundTripsDirectlyAndDrainOnlyCarriesReference() {
        val snapshot = io.github.mangi.eta.agent.model.AgentContextSnapshot(
            operationId = "compact-1", consumedUserTurns = 4, coveredUserTurns = 3,
            messages = listOf(AgentModelClient.ConversationMessage("assistant", "摘要内容", contextSummary = true, compactedUserTurns = 3)),
        )
        val result = AgentRuntimeWire.RunResult("compact-1", true, "", contextSnapshot = snapshot,
            operation = AgentRuntimeWire.OP_COMPACT)
        assertEquals(result, AgentRuntimeWire.runResultFromBundle(AgentRuntimeWire.toBundle(result)))
        val completed = AgentRuntimeWire.CompletedRun(
            AgentRuntimeWire.EntryHandoff("compact-1", AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE, "conversation"), result, 1,
        )
        val drained = AgentRuntimeWire.completedRunsFromBundle(AgentRuntimeWire.completedRunsToBundle(listOf(completed))).single()
        assertNull(drained.result.contextSnapshot)
        assertEquals("compact-1", drained.result.contextSnapshotRef)
        val event = AgentEvent.ContextCompaction("operation", "completed", 9000, 2000)
        assertEquals(event, AgentEventJsonCodec.decode(AgentEventJsonCodec.encode(event)))
        val legacy = AgentRuntimeWire.toBundle(result).apply {
            remove("complete_result_json")
            remove("context_snapshot")
            remove("operation")
        }
        assertNull(AgentRuntimeWire.runResultFromBundle(legacy).contextSnapshot)
        assertEquals(AgentRuntimeWire.OP_CHAT, AgentRuntimeWire.runResultFromBundle(legacy).operation)
    }

    @Test
    fun modelSessionSurvivesIpcAndLegacyRequestsUseConversationIdentity() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "run-session", prompt = "测试",
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1", apiKey = "test-key",
                model = "test-model", systemPrompt = "", reasoningEffort = ReasoningEffort.OFF,
            ),
            images = emptyList(),
            modelSessionId = "stable-session",
            handoff = AgentRuntimeWire.EntryHandoff(
                id = "handoff", source = AgentRuntimeWire.AGENT_UI_HANDOFF_SOURCE,
                payload = AgentUiHandoffPayload("conversation-1").toJson(),
            ),
        )
        val bundle = AgentRuntimeWire.toLegacyBundle(request)
        assertEquals(request, AgentRuntimeWire.runRequestFromBundle(bundle))
        bundle.remove("model_session_id")
        assertEquals("conversation-1", AgentRuntimeWire.runRequestFromBundle(bundle).effectiveModelSessionId)
        bundle.remove("handoff")
        assertEquals("run-session", AgentRuntimeWire.runRequestFromBundle(bundle).effectiveModelSessionId)
    }

    @Test
    fun retryEventSurvivesIpcAndArchiveJson() {
        val event = AgentEvent.ModelRetryScheduled(7, 2, 3, 4_000, "MODEL_TIMEOUT")
        assertEquals(event, AgentRuntimeWire.eventFromBundle(AgentRuntimeWire.eventToBundle(event)))
        assertEquals(event, AgentEventJsonCodec.decode(AgentEventJsonCodec.encode(event)))
    }

    @Test
    fun attachResponsePreservesRunIdentityAndDecision() {
        val accepted = AgentRuntimeWire.attachRunResponseBundle("run-1", attached = true)
        val rejected = AgentRuntimeWire.attachRunResponseBundle("run-2", attached = false)

        assertEquals("run-1", AgentRuntimeWire.runIdFromBundle(accepted))
        assertTrue(AgentRuntimeWire.attachRunSucceeded(accepted))
        assertEquals("run-2", AgentRuntimeWire.runIdFromBundle(rejected))
        assertFalse(AgentRuntimeWire.attachRunSucceeded(rejected))
    }

    @Test
    fun oversizedLegacyInlineImageRequestIsRejectedBeforeMessengerSend() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "run-large-image",
            prompt = "分析图片",
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
                reasoningEffort = ReasoningEffort.OFF,
            ),
            images = listOf(
                AgentModelClient.ModelImage(
                    reference = "data:image/png;base64,${"A".repeat(500_000)}",
                    mimeType = "image/png",
                    bytes = 375_000,
                )
            ),
        )

        assertThrows(AgentRuntimeWire.PayloadTooLargeException::class.java) {
            AgentRuntimeWire.toLegacyBundle(request)
        }
    }

    @Test
    fun largeImageBodyUsesFileDescriptorAndStaysOutOfBinderBundle() {
        val random = kotlin.random.Random(7)
        val bitmap = Bitmap.createBitmap(
            IntArray(640 * 640) { random.nextInt() or 0xff000000.toInt() },
            640, 640, Bitmap.Config.ARGB_8888,
        )
        val imageBytes = try {
            ByteArrayOutputStream().use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally { bitmap.recycle() }
        assertTrue(imageBytes.size > 600_000)
        val dataUrl = "data:image/png;base64,${Base64.encodeToString(imageBytes, Base64.NO_WRAP)}"
        val request = AgentRuntimeWire.RunRequest(
            runId = "run-large-image",
            prompt = "分析图片",
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://example.invalid/v1",
                apiKey = "test-key",
                model = "test-model",
                systemPrompt = "",
                reasoningEffort = ReasoningEffort.OFF,
            ),
            images = listOf(
                AgentModelClient.ModelImage(
                    reference = dataUrl,
                    mimeType = "image/png",
                    bytes = imageBytes.size,
                    source = "test",
                )
            ),
        )

        AgentRuntimeImageTransfer.prepare(
            RuntimeEnvironment.getApplication(),
            request.images,
        ).use { prepared ->
            val bundle = AgentRuntimeWire.toBundle(request, prepared.images)
            val parcel = Parcel.obtain()
            try {
                parcel.writeBundle(bundle)
                assertTrue(parcel.dataSize() < 64_000)
            } finally {
                parcel.recycle()
            }

            val materialized = AgentRuntimeImageTransfer.materialize(
                AgentRuntimeWire.incomingRunRequestFromBundle(bundle)
            )
            assertEquals(request.copy(images = emptyList()), materialized.copy(images = emptyList()))
            assertEquals(imageBytes.size, prepared.images.single().bytes)
            val receivedImage = materialized.images.single()
            assertEquals("image/jpeg", receivedImage.mimeType)
            val decodedBytes = Base64.decode(receivedImage.reference.substringAfter("base64,"), Base64.DEFAULT)
            assertEquals(decodedBytes.size, receivedImage.bytes)
            val decodedBitmap = BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.size)
                ?: error("传输后的图片无法解码")
            try {
                assertEquals(640, decodedBitmap.width)
                assertEquals(640, decodedBitmap.height)
                assertEquals(decodedBitmap.width, receivedImage.width)
                assertEquals(decodedBitmap.height, receivedImage.height)
            } finally { decodedBitmap.recycle() }
            assertEquals(request.images.single().source, materialized.images.single().source)
        }
    }

    @Test
    fun localImageReferenceIsNotBase64EncodedUntilRuntimeIngestsIt() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "runtime-wire-source-${System.nanoTime()}.png")
        FileOutputStream(sourceFile).use { output ->
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(
                Bitmap.CompressFormat.PNG,
                100,
                output,
            )
        }
        try {
            val image = AgentImageCodec.fromTransferReference(
                context = context,
                value = sourceFile.absolutePath,
                source = "test_local",
            ) ?: error("测试图片解析失败")
            assertEquals(sourceFile.absolutePath, image.reference)
            val request = AgentRuntimeWire.RunRequest(
                runId = "run-local-image",
                prompt = "分析本地图片",
                config = AgentModelClient.ModelConfig(
                    baseUrl = "https://example.invalid/v1",
                    apiKey = "test-key",
                    model = "test-model",
                    systemPrompt = "",
                ),
                images = listOf(image),
            )

            AgentRuntimeImageTransfer.prepare(context, request.images).use { prepared ->
                assertNull(prepared.images.single().remoteUrl)
                assertTrue(prepared.images.single().fileDescriptor != null)
                val materialized = AgentRuntimeImageTransfer.materialize(
                    AgentRuntimeWire.incomingRunRequestFromBundle(
                        AgentRuntimeWire.toBundle(request, prepared.images)
                    )
                )
                assertTrue(materialized.images.single().reference.startsWith("data:image/"))
                assertTrue(materialized.images.single().reference.contains(";base64,"))
                val receivedImage = materialized.images.single()
                assertEquals("image/jpeg", receivedImage.mimeType)
                assertEquals(8, receivedImage.width)
                assertEquals(8, receivedImage.height)
                assertEquals(
                    Base64.decode(receivedImage.reference.substringAfter("base64,"), Base64.DEFAULT).size,
                    receivedImage.bytes,
                )
            }
        } finally {
            sourceFile.delete()
        }
    }

    @Test
    fun stagedAttachmentUsesZeroCopyDescriptorAndRespectsAnthropicBudget() {
        val context = RuntimeEnvironment.getApplication()
        val sourceFile = File(context.cacheDir, "anthropic-stage-src-${System.nanoTime()}.png")
        val random = kotlin.random.Random(19)
        val bitmap = Bitmap.createBitmap(
            IntArray(512 * 512) { random.nextInt() or 0xff000000.toInt() },
            512,
            512,
            Bitmap.Config.ARGB_8888,
        )
        try {
            FileOutputStream(sourceFile).use { output ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally {
            bitmap.recycle()
        }
        val staged = AgentImageCodec.stageAttachment(context, sourceFile.absolutePath, "user_attach")
            as AgentImageCodec.StageResult.Success
        sourceFile.delete()
        val stagedFile = File(staged.image.reference)
        try {
            val request = AgentRuntimeWire.RunRequest(
                runId = "run-anthropic-image",
                prompt = "分析图片",
                config = AgentModelClient.ModelConfig(
                    providerType = ProviderTypes.ANTHROPIC,
                    baseUrl = "https://example.invalid/v1",
                    apiKey = "test-key",
                    model = "claude-sonnet-5",
                    systemPrompt = "",
                ),
                images = listOf(staged.image),
            )
            AgentRuntimeImageTransfer.prepare(context, request.images).use { prepared ->
                assertTrue(prepared.images.single().fileDescriptor != null)
                val materialized = AgentRuntimeImageTransfer.materialize(
                    AgentRuntimeWire.incomingRunRequestFromBundle(
                        AgentRuntimeWire.toBundle(request, prepared.images),
                    ),
                )
                val received = materialized.images.single()
                assertEquals("image/jpeg", received.mimeType)
                assertEquals(512, received.width)
                assertEquals(512, received.height)
                assertTrue(received.bytes <= ModelImageBudget.ANTHROPIC.maxEncodedBytes)
            }
        } finally {
            stagedFile.delete()
        }
    }

    @Test
    fun completedRunDrainStaysUnderBinderTransactionBudget() {
        val runs = List(8) { index ->
            AgentRuntimeWire.CompletedRun(
                handoff = AgentRuntimeWire.EntryHandoff(
                    id = "run-$index",
                    source = "agent_ui",
                    payload = "conversation-$index",
                ),
                result = AgentRuntimeWire.RunResult(
                    runId = "run-$index",
                    ok = true,
                    content = "c".repeat(80_000),
                    reasoningContent = "r".repeat(40_000),
                    transcript = listOf(
                        AgentModelClient.ConversationMessage(
                            role = "assistant",
                            content = "t".repeat(80_000),
                        )
                    ),
                ),
                createdAt = index.toLong(),
            )
        }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(AgentRuntimeWire.completedRunsToBundle(runs))
            assertTrue(parcel.dataSize() < 900_000)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun legacyModelConfigJsonDefaultsBrowserToolsToEnabled() {
        val config = Json.decodeFromString<AgentModelClient.ModelConfig>(
            """{"baseUrl":"https://api.openai.com/v1","apiKey":"test-key","model":"gpt-test","systemPrompt":"你是手机 Agent"}"""
        )

        assertEquals(true, config.browserTools)
        assertEquals(true, config.deviceDirectTools)
        assertEquals(false, config.deviceSensitiveReadTools)
        assertEquals(false, config.deviceSensitiveActionTools)
    }

    @Test
    fun unknownReasoningEffortJsonFallsBackToDefault() {
        val config = Json.decodeFromString<AgentModelClient.ModelConfig>(
            """
            {
              "baseUrl":"https://api.openai.com/v1",
              "apiKey":"test-key",
              "model":"gpt-test",
              "systemPrompt":"system",
              "reasoningEffort":"future"
            }
            """.trimIndent()
        )

        assertEquals(ReasoningEffort.DEFAULT, config.reasoningEffort)
    }

    @Test
    fun runRequestBundleRoundTripPreservesConfigHistoryAndImages() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "run-1",
            prompt = "继续分析",
            config = AgentModelClient.ModelConfig(
                providerSourceType = "bailian",
                baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
                apiKey = "test-key",
                model = "qwen3-max",
                contextWindow = 262_144,
                systemPrompt = "你是手机 Agent",
                terminalTools = true,
                browserTools = true,
                deviceDirectTools = true,
                deviceSensitiveReadTools = true,
                deviceSensitiveActionTools = true,
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.HIGH,
                reasoningCapabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(ReasoningEffort.HIGH),
                    canDisable = true,
                ),
                extraBodyJson = """{"thinking_budget":256}""",
            ),
            images = listOf(
                AgentModelClient.ModelImage(
                    reference = "data:image/png;base64,abc",
                    mimeType = "image/png",
                    bytes = 123,
                    width = 1080,
                    height = 2400,
                    source = "screenshot",
                )
            ),
            history = listOf(
                AgentModelClient.ConversationMessage(
                    role = "user",
                    content = "上一轮问题",
                ),
                AgentModelClient.ConversationMessage(
                    role = "assistant",
                    content = "上一轮回答",
                ),
            ),
            handoff = AgentRuntimeWire.EntryHandoff(
                id = "handoff-1",
                source = "overlay",
                payload = """{"package":"com.tencent.mm"}""",
            ),
        )

        val bundle = AgentRuntimeWire.toLegacyBundle(request)
        assertEquals(true, bundle.containsKey("browser_tools"))
        assertEquals(true, bundle.getBoolean("browser_tools"))
        val roundTripped = AgentRuntimeWire.runRequestFromBundle(bundle)

        assertEquals(request, roundTripped)
        assertEquals(262_144, roundTripped.config.contextWindow)
        assertEquals(ReasoningEffort.HIGH, roundTripped.config.reasoningEffort)
    }

    @Test
    fun legacyRunRequestBundleDefaultsBrowserToolsToEnabled() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "run-legacy",
            prompt = "读取网页",
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://api.openai.com/v1",
                apiKey = "test-key",
                model = "gpt-test",
                systemPrompt = "你是手机 Agent",
                browserTools = false,
            ),
            images = emptyList(),
        )
        val legacyBundle = AgentRuntimeWire.toLegacyBundle(request).apply {
            remove("browser_tools")
            remove("context_window")
            remove("reasoning_effort")
            putBoolean("thinking_enabled", true)
        }

        val roundTripped = AgentRuntimeWire.runRequestFromBundle(legacyBundle)

        assertEquals(true, roundTripped.config.browserTools)
        assertNull(roundTripped.config.contextWindow)
        assertEquals(ReasoningEffort.DEFAULT, roundTripped.config.reasoningEffort)
    }

    @Test
    fun legacyRunRequestUsesSafeDeviceToolDefaults() {
        val request = AgentRuntimeWire.RunRequest(
            runId = "run-legacy-device-tools",
            prompt = "查看设备状态",
            config = AgentModelClient.ModelConfig(
                baseUrl = "https://api.openai.com/v1",
                apiKey = "test-key",
                model = "gpt-test",
                systemPrompt = "你是手机 Agent",
                deviceDirectTools = false,
                deviceSensitiveReadTools = true,
                deviceSensitiveActionTools = true,
            ),
            images = emptyList(),
        )
        val legacyBundle = AgentRuntimeWire.toLegacyBundle(request).apply {
            remove("device_direct_tools")
            remove("device_sensitive_read_tools")
            remove("device_sensitive_action_tools")
        }

        val config = AgentRuntimeWire.runRequestFromBundle(legacyBundle).config

        assertEquals(true, config.deviceDirectTools)
        assertEquals(false, config.deviceSensitiveReadTools)
        assertEquals(false, config.deviceSensitiveActionTools)
    }

    @Test
    fun browserToolArgumentsSummaryOmitsSensitiveInputAndUrlParts() {
        val summary = AgentModelClient.summarizeBrowserToolArguments(
            """{"action":"type","url":"https://user:password@example.com/private?q=token#fragment","text":"secret input"}"""
        )

        assertEquals("Enter content · example.com", summary)
    }

    @Test
    fun browserToolResultSummaryKeepsSafeMetadataAndFailureState() {
        val content = """{"ok":%s,"action":"get_readable","url":"https://user:password@example.com/private?q=token#fragment","title":"Example","text":"secret body","elements":[{},{}],"truncated":true}"""

        val failure = AgentModelClient.summarizeToolResult(
            toolName = "browser_use",
            result = AgentModelClient.ToolResult(content = content.format("false")),
        )
        assertEquals("Failed", failure)

        val success = AgentModelClient.summarizeToolResult(
            toolName = "browser_use",
            result = AgentModelClient.ToolResult(content = content.format("true")),
        )
        assertEquals("Article extracted · example.com · \"Example\" · ~11 chars · 2 elements · Truncated", success)

        listOf("user:password", "secret body", "private", "token", "ok=").forEach { leaked ->
            assertTrue("$leaked leaked: $success", !success.contains(leaked))
            assertTrue("$leaked leaked: $failure", !failure.contains(leaked))
        }
    }

    @Test
    fun openUriArgumentsSummaryOmitsPathCredentialsAndQuery() {
        val summary = AgentModelClient.summarizeOpenUriArguments(
            """{"uri":"https://user:password@example.com/private/access_token/value?q=secret#fragment"}"""
        )

        assertEquals("Open in external app · https · example.com", summary)
    }

    @Test
    fun eventBundleRoundTripPreservesReasoningAndUsage() {
        val events = listOf(
            AgentEvent.AssistantBlockStart(
                round = 2,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                startedAtEpochMs = 1_760_000_000_000L,
            ),
            AgentEvent.AssistantBlockDelta(
                round = 2,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                deltaChars = 4,
                delta = "思考",
            ),
            AgentEvent.AssistantBlockEnd(
                round = 2,
                kind = AgentEvent.AssistantBlockKind.THINKING,
                index = 0,
                contentChars = 4,
                replacementContent = "思考",
                elapsedMs = 4_200L,
            ),
            AgentEvent.AssistantReceived(
                round = 2,
                contentChars = 12,
                reasoningContent = "完整思考内容",
                toolNames = listOf("observe_screen", "input_text"),
            ),
            AgentEvent.UsageReceived(
                round = 2,
                usage = AgentTokenUsage(
                    contextTokens = 4096,
                    inputTokens = 1200,
                    outputTokens = 320,
                    reasoningTokens = 80,
                    cachedTokens = 900,
                    cacheWriteTokens = 150,
                    requestKind = AgentTokenUsage.REQUEST_KIND_CHAT,
                ),
            ),
            AgentEvent.ToolStarted(
                round = 2,
                toolCallId = "call_abc",
                name = "run_command",
                argsPreview = "执行命令 · Android · root",
                command = "pm list packages | head",
            ),
            AgentEvent.ToolFinished(
                round = 2,
                toolCallId = "call_abc",
                name = "observe_screen",
                resultSummary = "ok=true, chars=120",
                imageCount = 1,
                imageBytes = 2048,
                success = true,
            ),
            // 旧版本 Runtime 不发送 success 字段，缺省事件也必须完整往返
            AgentEvent.ToolFinished(
                round = 2,
                toolCallId = "call_legacy",
                name = "tap",
                resultSummary = "ok=false, chars=24",
                imageCount = 0,
                imageBytes = 0,
            ),
        )

        events.forEach { event ->
            assertEquals(event, AgentRuntimeWire.eventFromBundle(AgentRuntimeWire.eventToBundle(event)))
            assertEquals(event, AgentEventJsonCodec.decode(AgentEventJsonCodec.encode(event)))
        }
        val shortEnd = AgentEvent.AssistantBlockEnd(
            round = 1,
            kind = AgentEvent.AssistantBlockKind.THINKING,
            index = 0,
            contentChars = 2,
            elapsedMs = 500L,
        )
        assertEquals(shortEnd, AgentEventJsonCodec.decode(AgentEventJsonCodec.encode(shortEnd)))
    }

    @Test
    fun runResultBundleRoundTripPreservesReasoningContent() {
        val result = AgentRuntimeWire.RunResult(
            runId = "run-1",
            ok = true,
            content = "最终回答",
            reasoningContent = "先分析问题，再调用工具，最后总结。",
            transcript = listOf(
                AgentModelClient.ConversationMessage(
                    role = "assistant",
                    content = "最终回答",
                    reasoningContent = "先分析问题，再调用工具，最后总结。",
                )
            ),
        )

        val roundTripped = AgentRuntimeWire.runResultFromBundle(AgentRuntimeWire.toBundle(result))

        assertEquals(result, roundTripped)
    }

    @Test
    fun entryHandoffBundleRoundTripPreservesEntrySurfacePolicy() {
        val handoff = AgentRuntimeWire.EntryHandoff(
            id = "handoff-1",
            source = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
            payload = """{"userText":"打开微信"}""",
            dismissEntrySurfaceOnForegroundOperation = true,
        )

        val roundTripped = AgentRuntimeWire.entryHandoffFromBundle(AgentRuntimeWire.toBundle(handoff))

        assertEquals(handoff, roundTripped)
    }

    @Test
    fun entryHandoffDefaultsToKeepingEntrySurfaceVisible() {
        val handoff = AgentRuntimeWire.entryHandoffFromBundle(
            AgentRuntimeWire.toBundle(
                AgentRuntimeWire.EntryHandoff(
                    id = "handoff-1",
                    source = "app",
                    payload = "{}",
                )
            )
        )

        assertEquals(false, handoff.dismissEntrySurfaceOnForegroundOperation)
    }

    @Test
    fun missingDismissFlagDefaultsToKeepingEntrySurfaceVisible() {
        val bundle = AgentRuntimeWire.toBundle(
            AgentRuntimeWire.EntryHandoff(
                id = "handoff-1",
                source = AgentRuntimeWire.ETA_VOICE_HANDOFF_SOURCE,
                payload = "{}",
            )
        ).apply {
            remove("handoff_dismiss_entry_surface_on_foreground_operation")
        }

        val handoff = AgentRuntimeWire.entryHandoffFromBundle(bundle)

        assertEquals(false, handoff.dismissEntrySurfaceOnForegroundOperation)
    }

    @Test
    fun steerBundlesRoundTripTextAndAcceptanceStatus() {
        val requestBundle = AgentRuntimeWire.steerBundle("run-steer", "改用另一种实现")
        assertEquals("run-steer", AgentRuntimeWire.runIdFromBundle(requestBundle))
        assertEquals("改用另一种实现", AgentRuntimeWire.steerTextFromBundle(requestBundle))

        val acceptedBundle = AgentRuntimeWire.steerResponseBundle("run-steer", accepted = true, supplementIndex = 3)
        assertEquals("run-steer", AgentRuntimeWire.runIdFromBundle(acceptedBundle))
        assertEquals(true, AgentRuntimeWire.steerAcceptedFromBundle(acceptedBundle))
        assertEquals(3, AgentRuntimeWire.steerSupplementIndexFromBundle(acceptedBundle))

        val rejectedBundle = AgentRuntimeWire.steerResponseBundle("run-steer", accepted = false)
        assertEquals(false, AgentRuntimeWire.steerAcceptedFromBundle(rejectedBundle))
        assertEquals(0, AgentRuntimeWire.steerSupplementIndexFromBundle(rejectedBundle))
    }
}
