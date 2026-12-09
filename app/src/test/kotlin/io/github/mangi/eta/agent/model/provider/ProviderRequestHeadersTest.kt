package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.data.model.CustomHeader
import io.github.mangi.eta.data.model.ProviderAuthModes
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRequestHeadersTest {
    @Test
    fun codexUsesEtaOriginatorAndTheRuntimeSession() {
        val builder = Headers.Builder()
        ProviderRequestHeaders.mergeInto(builder, "https://chatgpt.com/backend-api/codex", emptyList(),
            sessionId = "conversation-fixture", authMode = ProviderAuthModes.OPENAI_CHATGPT)
        val headers = builder.build()
        assertEquals("eta", headers["originator"])
        assertEquals("conversation-fixture", headers["session-id"])
        assertEquals("responses=experimental", headers["OpenAI-Beta"])
    }

    @Test
    fun grokSubscriptionDeclaresProtocolVersionAndManagedModelRouting() {
        val builder = Headers.Builder()
        ProviderRequestHeaders.mergeInto(
            builder, "https://cli-chat-proxy.grok.com/v1", emptyList(),
            authMode = ProviderAuthModes.XAI_GROK, model = "grok-fixture",
        )
        val headers = builder.build()
        assertEquals("xai-grok-cli", headers["X-XAI-Token-Auth"])
        assertEquals("grok-fixture", headers["x-grok-model-override"])
        assertEquals("Eta", headers["User-Agent"])
        assertEquals("1.0.77", headers["x-grok-client-version"])
    }

    @Test
    fun grokCatalogUsesVersionHeaderWithoutAModelOverride() {
        val builder = Headers.Builder()
        ProviderRequestHeaders.mergeInto(
            builder, "https://cli-chat-proxy.grok.com/v1", emptyList(),
            authMode = ProviderAuthModes.XAI_GROK,
        )
        assertEquals("1.0.77", builder.build()["x-grok-client-version"])
        assertNull(builder.build()["x-grok-model-override"])
    }

    @Test
    fun grokRoutingHeadersAreNotAddedToApiKeyOrCodexConnections() {
        for (mode in listOf(ProviderAuthModes.API_KEY, ProviderAuthModes.OPENAI_CHATGPT)) {
            val builder = Headers.Builder()
            ProviderRequestHeaders.mergeInto(
                builder, "https://api.x.ai/v1", emptyList(), authMode = mode, model = "fixture",
            )
            val headers = builder.build()
            assertNull(headers["x-grok-client-version"])
            assertNull(headers["x-grok-model-override"])
            assertNull(headers["X-XAI-Token-Auth"])
        }
    }

    @Test
    fun subscriptionRejectsCustomAuthenticationAndRoutingHeaders() {
        listOf("Authorization", "Cookie", "X-Grok-Client-Version", "X-Grok-Model-Override", "OpenAI-Project", "ChatGPT-Account-ID", "Originator", "Session-Id").forEach { name ->
            val failure = runCatching {
                ProviderRequestHeaders.mergeInto(
                    Headers.Builder(), "https://api.openai.com/v1", listOf(CustomHeader(name, "secret-fixture")),
                    authMode = ProviderAuthModes.OPENAI_CHATGPT,
                )
            }.exceptionOrNull()
            assertTrue(name, failure is IllegalArgumentException)
            assertTrue(failure?.message?.contains("secret-fixture") == false)
        }
    }

    @Test
    fun openCodeSessionIsStableAndIsolatedFromOtherConversations() {
        val first = headers("https://opencode.ai/zen/go/v1", "conversation-1")
        val retry = headers("https://opencode.ai/zen/go/v1", "conversation-1")
        val next = headers("https://opencode.ai/zen/go/v1", "conversation-2")
        assertEquals(first["x-opencode-session"], retry["x-opencode-session"])
        assertNotEquals(first["x-opencode-session"], next["x-opencode-session"])
        assertEquals("Eta", first["User-Agent"])
    }

    @Test
    fun sessionHeaderDoesNotLeakToUnrelatedHosts() {
        listOf("https://example.com/v1", "https://opencode.ai.example.com/v1").forEach {
            val built = headers(it, "conversation-1")
            assertNull(built["x-opencode-session"])
            assertNull(built["x-session-id"])
        }
    }

    @Test
    fun openRouterSessionAffinityHeaderIsStableAndRespectsExplicitCustomOverride() {
        val first = headers("https://openrouter.ai/api/v1", "conversation-1")
        val retry = headers("https://openrouter.ai/api/v1", "conversation-1")
        val next = headers("https://openrouter.ai/api/v1", "conversation-2")
        assertNotEquals(null, first["x-session-id"])
        assertEquals(first["x-session-id"], retry["x-session-id"])
        assertNotEquals(first["x-session-id"], next["x-session-id"])

        val custom = Headers.Builder().also {
            ProviderRequestHeaders.mergeInto(
                it,
                "https://openrouter.ai/api/v1",
                listOf(CustomHeader("X-Session-Id", "custom-affinity")),
                "conversation-1",
            )
        }.build()
        assertEquals(listOf("custom-affinity"), custom.values("x-session-id"))
    }

    @Test
    fun customUserAgentOverridesDefaultButSessionAndAuthStayManaged() {
        val builder = Headers.Builder().add("Authorization", "Bearer test-key")
        ProviderRequestHeaders.mergeInto(
            builder, "https://opencode.ai/zen/go/v1",
            listOf(
                CustomHeader("user-agent", "test-client"),
                CustomHeader("Authorization", "bad"),
                CustomHeader("X-OpenCode-Session", "fixed"),
            ),
            "conversation-1",
        )
        val result = builder.build()
        assertEquals("test-client", result["User-Agent"])
        assertEquals(1, result.values("User-Agent").size)
        assertEquals("Bearer test-key", result["Authorization"])
        assertNotEquals("fixed", result["x-opencode-session"])
    }

    @Test
    fun editorRejectsInvalidAndDuplicateHeadersWithoutEchoingValues() {
        assertNull(CustomHeaderFilter.validationError(listOf(CustomHeader("User-Agent", "test-client"))))
        listOf(
            listOf(CustomHeader("X-Test", "secret\r\nInjected: value")),
            listOf(CustomHeader("bad:name", "secret")),
            listOf(CustomHeader("Authorization", "secret")),
            listOf(CustomHeader("X-Test", "1"), CustomHeader(" x-test ", "2")),
        ).forEach { headers ->
            val error = CustomHeaderFilter.validationError(headers)
            assertTrue(error != null && !error.contains("secret"))
        }
    }

    private fun headers(url: String, session: String): Headers = Headers.Builder().also {
        ProviderRequestHeaders.mergeInto(it, url, emptyList(), session)
    }.build()
}
