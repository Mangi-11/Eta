package io.github.mangi.eta.agent.model.provider.openai

import io.github.mangi.eta.agent.model.AgentMessage
import io.github.mangi.eta.agent.model.AgentToolDefinition
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.model.CustomBody
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ReasoningEffort
import java.io.ByteArrayInputStream
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexResponsesRequestTest {
    @Test
    fun codexUsesFlatToolsAndStatelessResponsesHistory() {
        val messages = listOf(
            AgentMessage.assistant(
                toolCalls = listOf(AgentModelClient.ToolCall("call_a", "read_file", "{}")),
            ),
            AgentMessage.ToolResult(toolCallId = "call_a", content = "fixture"),
        )
        val request = OpenAiResponsesProvider.buildRequestJson(config(), messages, tools())
        val tool = request.getJSONArray("tools").getJSONObject(0)
        assertEquals("function", tool.getString("type"))
        assertEquals("read_file", tool.getString("name"))
        val input = request.getJSONArray("input")
        assertEquals("read_file", input.getJSONObject(0).getString("name"))
        assertFalse(input.getJSONObject(0).has("namespace"))
        assertEquals("call_a", input.getJSONObject(1).getString("call_id"))
        assertFalse(request.getBoolean("store"))
        assertTrue(request.getBoolean("stream"))
        assertTrue(request.getBoolean("parallel_tool_calls"))
        assertEquals("reasoning.encrypted_content", request.getJSONArray("include").getString(0))
    }

    @Test
    fun codexRequestEncodesAdvertisedMaxForModelsBeyondTheInitialPresets() {
        for (model in listOf("gpt-6.1-sol", "remote-model-alias")) {
            val request = OpenAiResponsesProvider.buildRequestJson(
                config().copy(
                    model = model,
                    reasoningEffort = ReasoningEffort.MAX,
                    reasoningCapabilities = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.MAX)),
                ),
                emptyList(),
                tools(),
            )
            assertEquals("max", request.getJSONObject("reasoning").getString("effort"))
            assertTrue(request.getBoolean("stream"))
        }
    }

    @Test
    fun codexRejectsUnsupportedOverridesAndLeavesApiKeyBehaviorIntact() {
        listOf("temperature", "top_p", "max_output_tokens", "max_tokens", "background", "conversation").forEach { field ->
            val failure = assertThrows(IllegalArgumentException::class.java) {
                OpenAiResponsesProvider.buildRequestJson(
                    config().copy(customBody = listOf(CustomBody(field, JsonPrimitive(1)))),
                    emptyList(),
                    tools(),
                )
            }
            assertTrue(failure.message.orEmpty().contains(field))
        }
        val apiRequest = OpenAiResponsesProvider.buildRequestJson(
            config().copy(
                authMode = ProviderAuthModes.API_KEY,
                maxOutputTokens = 16_384,
                extraBodyJson = """{"temperature":0.2}""",
            ),
            emptyList(),
            tools(),
        )
        assertEquals(0.2, apiRequest.getDouble("temperature"), 0.0)
        assertEquals(16_384, apiRequest.getInt("max_output_tokens"))

        val codexWithModelOutputCap = OpenAiResponsesProvider.buildRequestJson(
            config().copy(maxOutputTokens = 16_384),
            emptyList(),
            tools(),
        )
        assertTrue(!codexWithModelOutputCap.has("max_output_tokens"))

        val responsesMinFloor = OpenAiResponsesProvider.buildRequestJson(
            config().copy(authMode = ProviderAuthModes.API_KEY, maxOutputTokens = 8),
            emptyList(),
            tools(),
        )
        assertEquals(16, responsesMinFloor.getInt("max_output_tokens"))
    }

    @Test
    fun doneEventPreservesFunctionCallsAndOpaqueReasoningForTheNextTurn() {
        val output = JSONArray(
            """[
          {"type":"reasoning","id":"rs_a","encrypted_content":"opaque-fixture","summary":[]},
          {"type":"function_call","id":"fc_a","call_id":"call_a","name":"read_file","arguments":"{}","status":"completed"}
        ]""",
        )
        val assistant = readDone(JSONObject().put("status", "completed").put("output", output))
        assertEquals("tool_calls", assistant.rawStopReason)
        assertEquals("read_file", assistant.toolCalls.single().name)
        val request = OpenAiResponsesProvider.buildRequestJson(config(), listOf(assistant), tools())
        assertEquals("opaque-fixture", request.getJSONArray("input").getJSONObject(0).getString("encrypted_content"))
    }

    @Test
    fun doneEventDoesNotTurnFailedOrIncompleteResponsesIntoSuccess() {
        assertThrows(AgentModelFailure::class.java) {
            readDone(JSONObject("""{"status":"failed","error":{"code":"server_error","message":"fixture"}}"""))
        }
        val incomplete = readDone(JSONObject("""{"status":"incomplete","incomplete_details":{"reason":"max_output_tokens"},"output":[]}"""))
        assertEquals("length", incomplete.rawStopReason)
        assertThrows(AgentModelFailure::class.java) { readDone(JSONObject().put("output", JSONArray())) }
    }

    private fun readDone(response: JSONObject): AgentMessage.Assistant {
        val event = JSONObject().put("type", "response.done").put("response", response)
        return OpenAiResponsesProvider.readStreamingResponse(
            ByteArrayInputStream("data: $event\n\n".toByteArray()),
            AgentRunController(),
            {},
        )
    }

    private fun config() = AgentModelClient.ModelConfig(
        providerId = "account",
        baseUrl = "https://chatgpt.com/backend-api/codex",
        apiKey = "",
        model = "fixture",
        systemPrompt = "fixture",
        authMode = ProviderAuthModes.OPENAI_CHATGPT,
        openAiEndpointMode = OpenAiEndpointMode.RESPONSES,
    )

    private fun tools() = listOf(
        AgentToolDefinition.of(
            name = "read_file",
            description = "读取文件",
            parameters = JSONObject().put("type", "object").put("properties", JSONObject()),
        ),
    )
}
