package io.github.mangi.eta.agent.model.catalog

import org.json.JSONArray
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentFileVisionToolCatalogTest {
    @Test
    fun readImageFollowsFileToolsInsteadOfPersonalDataReads() {
        assertFalse("read_image" in names(terminalTools = false, sensitiveReads = true))
        assertTrue("read_image" in names(terminalTools = true, sensitiveReads = false))
        assertFalse("show_image" in names(terminalTools = false, sensitiveReads = true))
        assertTrue("show_image" in names(terminalTools = true, sensitiveReads = false))
        val readDescription = toolDescription("read_image")
        assertTrue(readDescription.contains("同一轮最多调用一次"))
        assertTrue(readDescription.contains("下一轮读取下一张"))
        assertTrue(readDescription.contains("不会在用户聊天界面显示"))
        assertTrue(readDescription.contains("show_image"))
        val showDescription = toolDescription("show_image")
        assertTrue(showDescription.contains("直接展示在用户聊天界面中"))
        assertTrue(showDescription.contains("read_image"))
    }

    private fun toolDescription(name: String): String {
        val tools = AgentToolCatalog.build(terminalTools = true, browserTools = false)
        return (0 until tools.length())
            .map(tools::getJSONObject)
            .first { it.getJSONObject("function").getString("name") == name }
            .getJSONObject("function")
            .getString("description")
    }

    private fun names(terminalTools: Boolean, sensitiveReads: Boolean): Set<String> =
        AgentToolCatalog.build(
            terminalTools = terminalTools,
            browserTools = false,
            deviceDirectTools = false,
            deviceSensitiveReadTools = sensitiveReads,
            deviceSensitiveActionTools = false,
        ).toolNames()

    private fun JSONArray.toolNames(): Set<String> =
        (0 until length()).mapTo(mutableSetOf()) { index ->
            getJSONObject(index).getJSONObject("function").getString("name")
        }
}
