package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.tool.AgentToolRequirements
import io.github.mangi.eta.agent.tool.RootRequirement
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentWebToolCatalogTest {
    @Test
    fun publicWebToolsNeedNeitherRootNorAccessibility() {
        listOf("web_search", "fetch_url").forEach { name ->
            val requirement = requireNotNull(AgentToolRequirements.find(name))
            assertEquals(RootRequirement.NONE, requirement.rootRequirement)
            assertEquals(false, requirement.accessibility)
        }
    }

    @Test
    fun fetchUrlSchemaIsPortableFlatObjectWithoutRootCombinators() {
        val tools = JSONArray().also { AgentWebToolCatalog.appendTo(it) }
        val fetchUrl = (0 until tools.length())
            .map { tools.getJSONObject(it).getJSONObject("function") }
            .single { it.getString("name") == "fetch_url" }
        val params = fetchUrl.getJSONObject("parameters")

        assertEquals("object", params.getString("type"))
        assertFalse(params.getBoolean("additionalProperties"))
        listOf("oneOf", "anyOf", "allOf").forEach { combinator ->
            assertFalse(params.has(combinator))
        }
        val properties = params.getJSONObject("properties")
        listOf("url", "document_id", "offset_chars", "max_chars").forEach { prop ->
            assertTrue(properties.has(prop))
        }
    }
}
