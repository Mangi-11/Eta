package io.github.mangi.eta.agent.model.catalog

import io.github.mangi.eta.agent.tool.AgentConsolidatedTools
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentDeviceToolCatalogTest {
    @Test
    fun riskGroupsExposeOnlyTheirOwnToolsAndSubActions() {
        val none = catalog(false, false, false)
        val direct = catalog(true, false, false)
        val reads = catalog(false, true, false)
        val actions = catalog(false, false, true)

        assertFalse("alarm" in none.toolNames())
        assertFalse("device_info" in none.toolNames())
        assertFalse("device_control" in none.toolNames())

        assertTrue("device_info" in direct.toolNames())
        assertTrue("device_control" in direct.toolNames())
        assertTrue("alarm" in direct.toolNames())
        assertEquals(setOf("create_alarm", "create_timer"), direct.enumValues("alarm", "action"))
        assertTrue("app" in direct.enumValues("device_info", "target"))
        assertFalse("logcat" in direct.enumValues("device_info", "target"))
        assertFalse("setting" in direct.enumValues("device_info", "target"))
        assertFalse(direct.properties("device_info").has("scan_lines"))
        assertFalse("personal_search" in direct.toolNames())
        assertFalse("read_credentials" in direct.toolNames())

        assertTrue("device_info" in reads.toolNames())
        assertEquals(setOf("setting", "logcat"), reads.enumValues("device_info", "target"))
        assertFalse(reads.properties("device_info").has("package_name"))
        assertTrue("personal_search" in reads.toolNames())
        assertTrue("personal_activity" in reads.toolNames())
        assertTrue("read_credentials" in reads.toolNames())
        assertTrue("read_personal_item" in reads.toolNames())
        assertTrue("summarize_bills" in reads.toolNames())
        assertEquals(setOf("list_calendars", "search", "read"), reads.enumValues("calendar", "action"))
        assertEquals(setOf("list_alarms", "list_timers"), reads.enumValues("alarm", "action"))
        assertEquals(setOf("search", "read"), reads.enumValues("note", "action"))
        assertEquals(setOf("sms_code", "wifi"), reads.enumValues("read_credentials", "kind"))
        assertEquals(
            setOf("app_usage", "recent_apps", "health", "location", "environment"),
            reads.enumValues("personal_activity", "kind"),
        )
        assertTrue(
            setOf(
                "notification_history", "active_notifications", "messages", "contacts",
                "clipboard_history", "system_memories", "saved_places", "personal_orders",
                "bills", "flights", "qq_chat_images", "wechat_chat_images",
            ).all { it in reads.enumValues("personal_search", "source") },
        )
        assertFalse("calendar_events" in reads.enumValues("personal_search", "source"))
        assertFalse("notes" in reads.enumValues("personal_search", "source"))
        assertFalse("read_image" in reads.toolNames())
        assertFalse("send_message" in reads.toolNames())
        assertFalse("personal_context" in reads.toolNames())
        assertFalse("device_control" in reads.toolNames())

        assertTrue("device_control" in actions.toolNames())
        assertEquals(
            setOf("sound_mode", "dnd", "hotspot", "switch", "setting", "app_state"),
            actions.enumValues("device_control", "action"),
        )
        assertEquals(
            setOf("create", "batch_create", "update", "delete"),
            actions.enumValues("calendar", "action"),
        )
        assertEquals(setOf("update_time", "set_enabled", "delete"), actions.enumValues("alarm", "action"))
        assertEquals(setOf("create", "delete"), actions.enumValues("note", "action"))
        assertFalse("send_message" in actions.toolNames())

        val all = catalog(true, true, true).toolNames()
        AgentConsolidatedTools.legacyToolNames.forEach { legacy ->
            assertFalse("遗留拆分子工具不应再出现在模型目录：$legacy", legacy in all)
        }
        assertFalse("search_coloros_notes" in all)
        assertFalse("search_coloros_memories" in all)
    }

    private fun catalog(
        direct: Boolean,
        reads: Boolean,
        actions: Boolean,
    ): JSONArray = AgentToolCatalog.build(
        terminalTools = false,
        browserTools = false,
        deviceDirectTools = direct,
        deviceSensitiveReadTools = reads,
        deviceSensitiveActionTools = actions,
    )

    private fun JSONArray.toolNames(): Set<String> =
        (0 until length()).mapTo(mutableSetOf()) { index ->
            getJSONObject(index).getJSONObject("function").getString("name")
        }

    private fun JSONArray.properties(name: String): JSONObject =
        (0 until length())
            .map { getJSONObject(it).getJSONObject("function") }
            .single { it.getString("name") == name }
            .getJSONObject("parameters")
            .getJSONObject("properties")

    private fun JSONArray.enumValues(name: String, property: String): Set<String> {
        val array = properties(name).getJSONObject(property).getJSONArray("enum")
        return (0 until array.length()).mapTo(linkedSetOf()) { array.getString(it) }
    }
}
