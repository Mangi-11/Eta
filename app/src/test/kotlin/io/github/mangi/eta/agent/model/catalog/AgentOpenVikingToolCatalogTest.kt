package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.format.AgentPersonalResultFormatter
import io.github.mangi.eta.agent.model.AgentSensitiveToolPolicy
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.memory.openviking.OpenVikingContextProjection
import io.github.mangi.eta.agent.memory.openviking.OpenVikingTextSafety
import io.github.mangi.eta.agent.memory.openviking.OpenVikingUriPolicy
import io.github.mangi.eta.agent.subagent.SubagentProfile
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.RootRequirement
import io.github.mangi.eta.data.model.OpenVikingSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentOpenVikingToolCatalogTest {
    @Test fun eightSchemasAreRegisteredWithoutRootAndSensitiveByDefault() {
        val tools = JSONArray().also { AgentOpenVikingToolCatalog.appendTo(it) }
        assertEquals(8, tools.length())
        for (index in 0 until tools.length()) {
            val f = tools.getJSONObject(index).getJSONObject("function")
            val name = f.getString("name")
            assertEquals(RootRequirement.NONE, AgentToolRequirements.find(name)!!.rootRequirement)
            assertTrue(AgentSensitiveToolPolicy.isSensitive(name))
            assertFalse(f.getJSONObject("parameters").getBoolean("additionalProperties"))
            assertFalse(f.toString().contains("api_key"))
        }
    }
    @Test fun configuredPermissionGatesAndSubagentsNeverGainWrites() {
        val s = OpenVikingSettings(enabled = true, baseUrl = "https://example.invalid", secretRevision = "fixture")
        assertEquals(7, AgentOpenVikingToolCatalog.allowedNames(s).size)
        assertFalse("ov_memory_forget" in AgentOpenVikingToolCatalog.allowedNames(s))
        assertTrue("ov_memory_forget" in AgentOpenVikingToolCatalog.allowedNames(s.copy(allowForget = true)))
        assertFalse("ov_memory_store" in AgentOpenVikingToolCatalog.allowedNames(s.copy(allowExplicitStore = false)))
        assertTrue(AgentOpenVikingToolCatalog.allowedNames(s.copy(enabled = false)).isEmpty())
        assertTrue(AgentOpenVikingToolCatalog.allowedNames(s.copy(toolsEnabled = false)).isEmpty())
        assertTrue(AgentOpenVikingToolCatalog.allowedNames(s.copy(secretRevision = "")).isEmpty())
        for (profile in SubagentProfile.BUILTIN_PROFILES) {
            AgentOpenVikingToolCatalog.writes.forEach { assertFalse(profile.isToolAllowed(it)) }
            AgentOpenVikingToolCatalog.reads.forEach { assertTrue(profile.isToolAllowed(it)) }
        }
    }
    @Test fun listingSupportsBothDefaultNamespacesAndRecursiveTraversal() {
        val function = JSONArray().also { AgentOpenVikingToolCatalog.appendTo(it) }
            .let { tools -> (0 until tools.length()).map { tools.getJSONObject(it).getJSONObject("function") } }
            .single { it.getString("name") == "ov_list" }
        val properties = function.getJSONObject("parameters").getJSONObject("properties")
        assertEquals(false, properties.getJSONObject("recursive").getBoolean("default"))
        assertTrue(function.getString("description").contains("viking://~/peers/<actor_peer>/memories"))
    }
    @Test fun recallReadAndListSchemasAdvertiseTheLargerBudgets() {
        val tools = JSONArray().also { AgentOpenVikingToolCatalog.appendTo(it) }
        val functions = (0 until tools.length()).map { tools.getJSONObject(it).getJSONObject("function") }
            .associateBy { it.getString("name") }
        fun check(tool: String, arg: String, default: Int, min: Int, max: Int) {
            val schema = functions.getValue(tool).getJSONObject("parameters").getJSONObject("properties").getJSONObject(arg)
            assertEquals(default, schema.getInt("default"))
            assertEquals(min, schema.getInt("minimum"))
            assertEquals(max, schema.getInt("maximum"))
        }
        check("ov_memory_recall", "max_tokens", 4_000, 64, 32_000)
        check("ov_read", "max_chars", 16_000, 128, 48_000)
        check("ov_list", "max_entries", 50, 1, 200)
        check("ov_list", "node_limit", 50, 1, 200)
    }

    @Test fun uriValidationRejectsTraversalCrossProtocolAndUnprovenActorOwnership() {
        assertEquals("viking://~/memories", OpenVikingUriPolicy.validate("viking://~/memories/"))
        for (uri in listOf("https://example.invalid", "file:///etc/passwd", "viking://~/memories/../secrets", "viking://~/memories/%2e%2e/x", "viking://~/memories/a?recursive=true", "viking://user@host/a")) {
            assertThrows(IllegalArgumentException::class.java) { OpenVikingUriPolicy.validate(uri) }
        }
        val file = "viking://agent/eta/memories/preference.md"
        val proof = JSONArray().put(JSONObject().put("uri", file).put("peer_id", "eta").put("is_dir", false))
        assertEquals(file, OpenVikingUriPolicy.verifiedForgetTarget(file, "eta", proof))
        assertThrows(IllegalArgumentException::class.java) { OpenVikingUriPolicy.verifiedForgetTarget(file, "other", proof) }
        assertThrows(IllegalArgumentException::class.java) { OpenVikingUriPolicy.verifiedForgetTarget(file, "eta", JSONArray()) }
        proof.getJSONObject(0).put("is_dir", true)
        assertThrows(IllegalArgumentException::class.java) { OpenVikingUriPolicy.verifiedForgetTarget(file, "eta", proof) }
        proof.getJSONObject(0).put("type", "file")
        assertThrows(IllegalArgumentException::class.java) { OpenVikingUriPolicy.verifiedForgetTarget(file, "eta", proof) }
        val resource = "viking://resources/memories/fact.md"
        val wrongSpace = JSONArray().put(JSONObject().put("uri", resource).put("peer_id", "eta").put("type", "file"))
        assertThrows(IllegalArgumentException::class.java) { OpenVikingUriPolicy.verifiedForgetTarget(resource, "eta", wrongSpace) }
        val directory = JSONArray().put(JSONObject().put("uri", "viking://agent/eta/memories/preferences").put("is_dir", true))
        assertEquals("viking://agent/eta/memories/preferences", OpenVikingUriPolicy.forgetChildDirectory("viking://agent/eta/memories/preferences/food.md", directory))
        assertNull(OpenVikingUriPolicy.forgetChildDirectory("viking://agent/other/memories/preferences/food.md", directory))
    }
    @Test fun forgetAcceptsAuthenticatedNativePeerListingsAndCamelCaseDirectoryFlags() {
        val alias = "viking://~/peers/eta/memories/preferences/food.md"
        val canonical = "viking://user/user-1/peers/eta/memories/preferences/food.md"
        val listing = JSONArray().put(JSONObject().put("uri", canonical).put("isDir", false).put("name", "food.md"))
        assertEquals(canonical, OpenVikingUriPolicy.verifiedForgetTarget(alias, "eta", listing))
        assertEquals(canonical, OpenVikingUriPolicy.verifiedForgetTarget(canonical, "eta", listing))
        assertThrows(IllegalArgumentException::class.java) {
            OpenVikingUriPolicy.verifiedForgetTarget("viking://~/peers/other/memories/preferences/food.md", "eta", listing)
        }
        val directory = JSONArray().put(JSONObject().put("uri", "viking://~/peers/eta/memories/preferences").put("isDir", true))
        assertEquals("viking://~/peers/eta/memories/preferences", OpenVikingUriPolicy.forgetChildDirectory(alias, directory))
        val userGlobal = JSONArray().put(JSONObject().put("uri", "viking://user/user-1/memories/identity.md").put("isDir", false))
        assertThrows(IllegalArgumentException::class.java) {
            OpenVikingUriPolicy.verifiedForgetTarget("viking://~/memories/identity.md", "eta", userGlobal)
        }
    }
    @Test fun explicitTextStripsInjectionSecretsAndLimitsRemotePayload() {
        val clean = OpenVikingTextSafety.clean("Fact\n<openviking-context>injected</openviking-context>\nAuthorization: Bearer fixture-key\napi_key=secret", "fixture-key")
        assertTrue(clean.contains("Fact")); assertFalse(clean.contains("injected")); assertFalse(clean.contains("fixture-key")); assertFalse(clean.contains("=secret"))
        val block = OpenVikingContextProjection.render("<relevant-memories>noise</relevant-memories>")
        assertFalse(block.contains("<relevant-memories>"))
        assertTrue(block.contains("&lt;/relevant-memories&gt;"))
    }
    @Test fun traceAndResultSummariesNeverContainArgumentsOrRemoteContent() {
        val trace = AgentTraceFormatter()
        for (name in AgentOpenVikingToolCatalog.names) {
            val args = """{"query":"private query","content":"private memory","uri":"viking://~/private"}"""
            val summary = trace.summarizeArguments(AgentModelClient.ToolCall("fixture", name, args))
            assertFalse(summary.contains("private"))
            assertFalse(AgentPersonalResultFormatter.summarize(name, JSONObject().put("ok", true).put("content", "private memory")).orEmpty().contains("private"))
        }
    }
}
