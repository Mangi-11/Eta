package io.github.mangi.eta.agent.runtime.ipc

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AgentUiHandoffPayloadTest {
    @Test fun explicitPromptMessageIdRoundTripsAndSupplementStillTakesPrecedence() {
        val edited = AgentUiHandoffPayload("conversation", promptMessageId = "user-run-original")
        val restored = AgentUiHandoffPayload.from(edited.toJson())
        assertEquals(edited, restored)
        assertEquals("user-run-original", restored.promptMessageId("run-regenerated"))

        val supplement = edited.copy(promptSupplement = AgentUiHandoffPayload.Supplement(3, "Follow-up", 1))
        val continued = AgentUiHandoffPayload.from(supplement.toJson())
        assertEquals("user-run-regenerated-supplement-3", continued.promptMessageId("run-regenerated"))
    }

    @Test fun blankPromptMessageIdIsOmittedAndLegacyPayloadsUseTheRunId() {
        val blankId = AgentUiHandoffPayload("conversation", promptMessageId = " ")
        assertFalse(JSONObject(blankId.toJson()).has("promptMessageId"))
        for (legacy in listOf(
            blankId.toJson(),
            """{"type":"agent_ui_handoff","version":3,"conversationId":"conversation"}""",
            "conversation",
        )) {
            val restored = AgentUiHandoffPayload.from(legacy)
            assertEquals("conversation", restored.conversationId)
            assertEquals("user-run-original", restored.promptMessageId("run-original"))
        }
    }
}
