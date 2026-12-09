package io.github.mangi.eta.data.provider

import io.github.mangi.eta.data.model.ApiProtocol
import io.github.mangi.eta.data.model.ReasoningEffort
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityCatalogParserTest {
    @Test
    fun acceptsHttpsBaseUrlAndRejectsUnsafeOrCompleteRequestUrls() {
        val provider = CommunityCatalogParser.parse(
            catalogJson("sample" to compatibleProvider("https://models.example.com/custom/v1")),
            CommunityCatalogSource.SNAPSHOT,
        ).providers.single()

        assertEquals("https://models.example.com/custom/v1", provider.baseUrl)

        listOf(
            "http://models.example.com/v1",
            "https://user:secret@models.example.com/v1",
            "https://models.example.com/v1?token=secret",
            "https://models.example.com/v1#fragment",
            "https://localhost/v1",
            "https://192.168.1.1/v1",
            "https://models.example.com/v1/chat/completions",
            "https://models.example.com/v1/responses",
        ).forEach { unsafeUrl ->
            assertThrows(unsafeUrl, IllegalArgumentException::class.java) {
                CommunityCatalogParser.parse(
                    catalogJson("sample" to compatibleProvider(unsafeUrl)),
                    CommunityCatalogSource.ONLINE,
                )
            }
        }
    }

    @Test
    fun knownNativeProviderUsesVerifiedEndpointAndExcludesModelLevelProviderOverride() {
        val models = JSONObject()
            .put("safe", chatModel())
            .put("routed", chatModel().put("provider", "untrusted-gateway"))
        val nativeProvider = JSONObject()
            .put("name", "xAI")
            .put("npm", "@ai-sdk/xai")
            .put("api", "https://untrusted.example.com/v1")
            .put("models", models)

        val provider = CommunityCatalogParser.parse(
            catalogJson("xai" to nativeProvider),
            CommunityCatalogSource.ONLINE,
        ).providers.single()

        assertEquals("https://api.x.ai/v1", provider.baseUrl)
        assertEquals(ApiProtocol.OPENAI_RESPONSES, provider.protocol)
        assertEquals(listOf("safe"), provider.models.map { it.modelId })

        nativeProvider.put("npm", "@ai-sdk/openai-compatible")
        val stillPinned = CommunityCatalogParser.parse(
            catalogJson("xai" to nativeProvider),
            CommunityCatalogSource.ONLINE,
        ).providers.single()
        assertEquals("https://api.x.ai/v1", stillPinned.baseUrl)
    }

    @Test
    fun keepsOnlyToolCapableTextResponsesFromActiveModels() {
        val models = JSONObject()
            .put("active", chatModel())
            .put("beta", chatModel().put("status", "beta"))
            .put("deprecated", chatModel().put("status", "deprecated"))
            .put("alpha", chatModel().put("status", "alpha"))
            .put("no-tools", chatModel().put("tool_call", false))
            .put("image-output", chatModel().put(
                "modalities",
                modalities(listOf("text"), listOf("image")),
            ))
            .put("image-only-input", chatModel().put(
                "modalities",
                modalities(listOf("image"), listOf("text")),
            ))
            .put("unknown-context", chatModel().put("limit", JSONObject().put("context", 0)))

        val provider = CommunityCatalogParser.parse(
            catalogJson("sample" to compatibleProvider("https://models.example.com/v1", models)),
            CommunityCatalogSource.SNAPSHOT,
        ).providers.single()

        assertEquals(setOf("active", "beta"), provider.models.map { it.modelId }.toSet())
        assertTrue(provider.models.all { it.inputModalities.contains("text") })
        assertFalse(provider.models.any { it.modelId == "deprecated" })
    }

    @Test
    fun mapsResponsesAnthropicAndSameHostModelProtocolOverrides() {
        val gatewayModels = JSONObject()
            .put("default-chat", chatModel())
            .put(
                "responses-model",
                chatModel().put("provider", JSONObject().put("npm", "@ai-sdk/openai")),
            )
            .put(
                "messages-model",
                chatModel().put(
                    "provider",
                    JSONObject()
                        .put("npm", "@ai-sdk/anthropic")
                        .put("api", "https://gateway.example.com/anthropic/v1"),
                ),
            )
            .put(
                "gemini-model",
                chatModel().put(
                    "provider",
                    JSONObject()
                        .put("npm", "@ai-sdk/google")
                        .put("api", "https://gateway.example.com/google/v1beta"),
                ),
            )
            .put(
                "cross-host-blocked",
                chatModel().put(
                    "provider",
                    JSONObject()
                        .put("npm", "@ai-sdk/anthropic")
                        .put("api", "https://evil.example.net/anthropic/v1"),
                ),
            )
            .put(
                "unsupported-sdk",
                chatModel().put("provider", JSONObject().put("npm", "@ai-sdk/bedrock")),
            )
        val raw = catalogJson(
            "gateway" to compatibleProvider("https://gateway.example.com/v1", gatewayModels),
            "resp" to JSONObject()
                .put("name", "Resp")
                .put("npm", "@ai-sdk/openai")
                .put("api", "https://resp.example.com/v1")
                .put("models", JSONObject().put("m1", chatModel())),
            "msg" to JSONObject()
                .put("name", "Msg")
                .put("npm", "@ai-sdk/anthropic")
                .put("api", "https://msg.example.com/anthropic/v1")
                .put("models", JSONObject().put("m2", chatModel())),
        )

        val providers = CommunityCatalogParser.parse(raw, CommunityCatalogSource.SNAPSHOT)
            .providers
            .associateBy { it.id }

        assertEquals(ApiProtocol.OPENAI_RESPONSES, providers.getValue("resp").protocol)
        assertEquals(ApiProtocol.ANTHROPIC_MESSAGES, providers.getValue("msg").protocol)
        val gateway = providers.getValue("gateway")
        assertEquals(ApiProtocol.OPENAI_CHAT_COMPLETIONS, gateway.protocol)
        assertEquals(
            listOf(
                ApiProtocol.OPENAI_CHAT_COMPLETIONS,
                ApiProtocol.ANTHROPIC_MESSAGES,
                ApiProtocol.OPENAI_RESPONSES,
                ApiProtocol.GEMINI_GENERATE_CONTENT,
            ),
            gateway.availableProtocols,
        )
        val byId = gateway.models.associateBy { it.modelId }
        assertEquals(setOf("default-chat", "responses-model", "messages-model", "gemini-model"), byId.keys)
        assertNull(byId.getValue("default-chat").protocolOverride)
        assertEquals(ApiProtocol.OPENAI_RESPONSES, byId.getValue("responses-model").protocolOverride)
        assertNull(byId.getValue("responses-model").baseUrlOverride)
        assertEquals(ApiProtocol.ANTHROPIC_MESSAGES, byId.getValue("messages-model").protocolOverride)
        assertEquals("https://gateway.example.com/anthropic/v1", byId.getValue("messages-model").baseUrlOverride)
        assertEquals(ApiProtocol.GEMINI_GENERATE_CONTENT, byId.getValue("gemini-model").protocolOverride)
        assertEquals("https://gateway.example.com/google/v1beta", byId.getValue("gemini-model").baseUrlOverride)
    }

    @Test
    fun parsesReasoningOptionsOutputLimitAndProviderShape() {
        val models = JSONObject()
            .put(
                "effort-mandatory",
                chatModel()
                    .put("limit", JSONObject().put("context", 4_194_304).put("output", 4_194_304))
                    .put(
                        "reasoning_options",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "effort")
                                .put("values", JSONArray(listOf("low", "high", "max"))),
                        ),
                    ),
            )
            .put(
                "effort-with-none-and-default",
                chatModel()
                    .put("limit", JSONObject().put("context", 262_144).put("output", 0))
                    .put(
                        "reasoning_options",
                        JSONArray().put(
                            JSONObject()
                                .put("type", "effort")
                                .put("values", JSONArray(listOf("none", "default", "low", "medium", "high"))),
                        ),
                    ),
            )
            .put(
                "anthropic-toggle-budget",
                chatModel()
                    .put("provider", JSONObject().put("npm", "@ai-sdk/anthropic"))
                    .put(
                        "reasoning_options",
                        JSONArray()
                            .put(JSONObject().put("type", "toggle"))
                            .put(
                                JSONObject()
                                    .put("type", "effort")
                                    .put("values", JSONArray(listOf("minimal", "low", "high", "xhigh"))),
                            )
                            .put(JSONObject().put("type", "budget_tokens").put("max", 262_144)),
                    ),
            )
            .put(
                "always-on-empty",
                chatModel().put("reasoning_options", JSONArray()),
            )
            .put(
                "shape-responses",
                chatModel().put("provider", JSONObject().put("shape", "responses")),
            )
            .put(
                "interleaved-details",
                chatModel().put("interleaved", JSONObject().put("field", "reasoning_details")),
            )
            .put(
                "interleaved-unknown",
                chatModel().put("interleaved", JSONObject().put("field", "unsupported_field")),
            )
            .put(
                "non-reasoning",
                chatModel()
                    .put("reasoning", false)
                    .put("reasoning_options", JSONArray().put(JSONObject().put("type", "toggle"))),
            )
        val raw = catalogJson("sample" to compatibleProvider("https://models.example.com/v1", models))
        val byId = CommunityCatalogParser.parse(raw, CommunityCatalogSource.ONLINE)
            .providers.single().models.associateBy { it.modelId }

        val mandatory = byId.getValue("effort-mandatory")
        assertEquals(4_194_304, mandatory.maxOutputTokens)
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH, ReasoningEffort.MAX),
            mandatory.reasoningCapabilities?.supportedEfforts,
        )
        assertEquals(true, mandatory.reasoningCapabilities?.mandatory)
        assertEquals(false, mandatory.reasoningCapabilities?.canDisable)

        val withNone = byId.getValue("effort-with-none-and-default")
        assertNull(withNone.maxOutputTokens)
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH),
            withNone.reasoningCapabilities?.supportedEfforts,
        )
        assertEquals(false, withNone.reasoningCapabilities?.mandatory)
        assertEquals(true, withNone.reasoningCapabilities?.canDisable)

        val anthropic = byId.getValue("anthropic-toggle-budget")
        assertEquals(
            listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            anthropic.reasoningCapabilities?.supportedEfforts,
        )
        assertEquals(true, anthropic.reasoningCapabilities?.canDisable)
        assertEquals(true, anthropic.reasoningCapabilities?.supportsBudget)
        assertEquals(262_144, anthropic.reasoningCapabilities?.maxBudgetTokens)

        val alwaysOn = byId.getValue("always-on-empty").reasoningCapabilities
        assertEquals(emptyList<ReasoningEffort>(), alwaysOn?.supportedEfforts)
        assertEquals(true, alwaysOn?.mandatory)
        assertEquals(false, alwaysOn?.canDisable)

        val shaped = byId.getValue("shape-responses")
        assertEquals(ApiProtocol.OPENAI_RESPONSES, shaped.protocolOverride)
        assertNull(shaped.reasoningCapabilities)

        assertEquals("reasoning_details", byId.getValue("interleaved-details").reasoningField)
        assertNull(byId.getValue("interleaved-unknown").reasoningField)
        assertNull(byId.getValue("non-reasoning").reasoningCapabilities)
    }

    private fun catalogJson(vararg providers: Pair<String, JSONObject>): String =
        JSONObject().apply {
            providers.forEach { (id, provider) -> put(id, provider) }
        }.toString()

    private fun compatibleProvider(
        api: String,
        models: JSONObject = JSONObject().put("chat-model", chatModel()),
    ): JSONObject = JSONObject()
        .put("name", "Sample")
        .put("npm", "@ai-sdk/openai-compatible")
        .put("api", api)
        .put("models", models)

    private fun chatModel(): JSONObject = JSONObject()
        .put("name", "Chat Model")
        .put("tool_call", true)
        .put("attachment", true)
        .put("reasoning", true)
        .put("limit", JSONObject().put("context", 128_000))
        .put("modalities", modalities(listOf("text"), listOf("text")))

    private fun modalities(input: List<String>, output: List<String>): JSONObject = JSONObject()
        .put("input", JSONArray(input))
        .put("output", JSONArray(output))
}
