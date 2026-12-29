package io.github.mangi.eta.agent.tool

import android.content.Context
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.mcp.server.McpExposureTier
import io.github.mangi.eta.agent.mcp.server.McpServerToolBridge
import io.github.mangi.eta.agent.mcp.server.McpServerToolPolicy
import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import io.github.mangi.eta.agent.model.format.AgentTraceFormatter
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.subagent.SubagentToolGuard
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AgentLogger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentConsolidatedToolsTest {
    @Test
    fun specsCoverSeventyFourLegacyToolsWithZeroOverlap() {
        assertEquals(8, AgentConsolidatedTools.specs.size)
        assertEquals(74, AgentConsolidatedTools.legacyToolNames.size)
        assertEquals(12, AgentConsolidatedTools.DEVICE_INFO.members.size)
        assertEquals(11, AgentConsolidatedTools.DEVICE_CONTROL.members.size)
        assertEquals(7, AgentConsolidatedTools.CALENDAR.members.size)
        assertEquals(7, AgentConsolidatedTools.ALARM.members.size)
        assertEquals(4, AgentConsolidatedTools.NOTE.members.size)
        assertEquals(26, AgentConsolidatedTools.PERSONAL_SEARCH.members.size)
        assertEquals(5, AgentConsolidatedTools.PERSONAL_ACTIVITY.members.size)
        assertEquals(2, AgentConsolidatedTools.READ_CREDENTIALS.members.size)

        // personal_search 不与 calendar / note 重复。
        assertNull(AgentConsolidatedTools.PERSONAL_SEARCH.member("calendar_events"))
        assertNull(AgentConsolidatedTools.PERSONAL_SEARCH.member("notes"))
        assertEquals("search_calendar_events", AgentConsolidatedTools.CALENDAR.member("search")?.legacyName)
        assertEquals("search_notes", AgentConsolidatedTools.NOTE.member("search")?.legacyName)
    }

    @Test
    fun resolveRemapsCollidingArgumentsAndRejectsInvalidSelectors() {
        val deviceSwitch = AgentConsolidatedTools.resolve(
            "device_info",
            JSONObject().put("target", "switch").put("switch_target", "wifi"),
        ) as AgentConsolidatedTools.Resolution.Matched
        assertEquals("get_device_state", deviceSwitch.legacyName)
        assertEquals("wifi", deviceSwitch.legacyArgs.getString("target"))
        assertFalse(deviceSwitch.legacyArgs.has("switch_target"))

        val media = AgentConsolidatedTools.resolve(
            "device_control",
            JSONObject().put("action", "media").put("media_action", "play_pause"),
        ) as AgentConsolidatedTools.Resolution.Matched
        assertEquals("media_control", media.legacyName)
        assertEquals("play_pause", media.legacyArgs.getString("action"))
        assertFalse(media.legacyArgs.has("media_action"))

        val appState = AgentConsolidatedTools.resolve(
            "device_control",
            JSONObject().put("action", "app_state").put("package_name", "example.app").put("app_action", "freeze"),
        ) as AgentConsolidatedTools.Resolution.Matched
        assertEquals("app_state_control", appState.legacyName)
        assertEquals("freeze", appState.legacyArgs.getString("action"))
        assertEquals("example.app", appState.legacyArgs.getString("package_name"))
        assertFalse(appState.legacyArgs.has("app_action"))

        val invalid = AgentConsolidatedTools.resolve(
            "device_info",
            JSONObject().put("target", "nonexistent"),
        )
        assertTrue(invalid is AgentConsolidatedTools.Resolution.InvalidSelector)

        val missing = AgentConsolidatedTools.resolve("calendar", JSONObject())
        assertTrue(missing is AgentConsolidatedTools.Resolution.InvalidSelector)
    }

    @Test
    fun capabilityProjectionNarrowsEnumsPrunesUnusedPropertiesAndFiltersHardwareTargets() {
        val full = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            skillGitHubDiscovery = true,
            skillGitHubInstall = true,
            memoryTools = true,
            capabilities = AgentToolCapabilities(
                rootAvailable = true,
                lsposedAvailable = true,
                nfcAvailable = false,
                nightLightAvailable = false,
                flashlightAvailable = false,
            ),
        )
        val deviceInfoProps = full.properties("device_info")
        assertFalse("flashlight" in full.enumValues("device_info", "target"))
        val switchTargets = deviceInfoProps.getJSONObject("switch_target").getJSONArray("enum").toString()
        assertFalse(switchTargets.contains("nfc"))
        assertFalse(switchTargets.contains("night_light"))

        val deviceControlProps = full.properties("device_control")
        assertFalse("flashlight" in full.enumValues("device_control", "action"))
        val controlTargets = deviceControlProps.getJSONObject("target").getJSONArray("enum").toString()
        assertFalse(controlTargets.contains("nfc"))
        assertFalse(controlTargets.contains("night_light"))

        // 无 Root、无 ColorOS 且无通知/定位/使用权时，只保留真正可用的子动作并裁剪无归属参数。
        val restricted = AgentToolCatalog.build(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            capabilities = AgentToolCapabilities(
                rootAvailable = false,
                colorOs = false,
                notificationsAllowed = false,
                usageAllowed = false,
                locationAllowed = false,
                calendarReadable = false,
                calendarWritable = false,
            ),
        )
        assertEquals(
            setOf("status", "network", "app", "flashlight", "sound", "setting"),
            restricted.enumValues("device_info", "target"),
        )
        assertFalse(restricted.properties("device_info").has("scan_lines"))
        assertFalse(restricted.properties("device_info").has("switch_target"))
        assertEquals(
            setOf("volume", "media", "flashlight", "sound_mode"),
            restricted.enumValues("device_control", "action"),
        )
        assertFalse(restricted.properties("device_control").has("app_action"))
        assertFalse(restricted.properties("device_control").has("namespace"))
        assertEquals(setOf("environment"), restricted.enumValues("personal_activity", "kind"))
        assertFalse(restricted.properties("personal_activity").has("days"))
        assertFalse("personal_search" in restricted.toolNames())
        assertFalse("calendar" in restricted.toolNames())
        assertFalse("note" in restricted.toolNames())
        assertFalse("read_credentials" in restricted.toolNames())
    }

    @Test
    fun legacyDisabledChildToolsNarrowConsolidatedSchemaAndReEnablingClearsChildren() {
        val partialDisabled = setOf("read_sms_code")
        assertTrue(Prefs.isToolEnabledInSet("read_credentials", partialDisabled))
        assertFalse(Prefs.isToolEnabledInSet("read_sms_code", partialDisabled))
        assertTrue(Prefs.isToolEnabledInSet("wifi_credentials", partialDisabled))

        val partialCatalog = AgentToolCatalog.build(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = false,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = false,
            disabledTools = partialDisabled,
        )
        assertEquals(setOf("wifi"), partialCatalog.enumValues("read_credentials", "kind"))
        assertFalse(partialCatalog.properties("read_credentials").has("max_age_minutes"))

        val allChildrenDisabled = setOf("read_sms_code", "wifi_credentials")
        assertFalse(Prefs.isToolEnabledInSet("read_credentials", allChildrenDisabled))
        val reEnabled = Prefs.applyToolToggle(allChildrenDisabled, listOf("read_credentials"), enabled = true)
        assertTrue(reEnabled.isEmpty())
        assertTrue(Prefs.isToolEnabledInSet("read_credentials", reEnabled))
        assertTrue(Prefs.isToolEnabledInSet("read_sms_code", reEnabled))
    }

    @Test
    fun localToolsEnforcePerSubActionRiskGroupsRootAndInvalidSelector() {
        val context = RuntimeEnvironment.getApplication() as Context
        AgentLocalTools(
            context = context,
            logger = NoOpLogger,
            browserRunId = "consolidated-test",
            deviceDirectToolsEnabled = { true },
            deviceSensitiveReadToolsEnabled = { false },
            deviceSensitiveActionToolsEnabled = { false },
            rootAvailable = { false },
        ).use { tools ->
            val missing = JSONObject(
                tools.execute(AgentModelClient.ToolCall("c1", "device_info", "{}")).content,
            )
            assertEquals("INVALID_ARGUMENT", missing.getString("code"))

            val rootBlocked = JSONObject(
                tools.execute(
                    AgentModelClient.ToolCall("c2", "device_control", """{"action":"setting","namespace":"system","key":"k","value":"v"}"""),
                ).content,
            )
            assertEquals("ROOT_REQUIRED", rootBlocked.getString("code"))

            val sensitiveReadBlocked = JSONObject(
                tools.execute(
                    AgentModelClient.ToolCall("c3", "device_info", """{"target":"setting","namespace":"system","key":"k"}"""),
                ).content,
            )
            assertEquals("DEVICE_SENSITIVE_READ_TOOLS_DISABLED", sensitiveReadBlocked.getString("code"))

            val sensitiveActionBlocked = JSONObject(
                tools.execute(
                    AgentModelClient.ToolCall("c4", "device_control", """{"action":"sound_mode","mode":"silent"}"""),
                ).content,
            )
            assertEquals("DEVICE_SENSITIVE_ACTION_TOOLS_DISABLED", sensitiveActionBlocked.getString("code"))

            val directStatus = JSONObject(
                tools.execute(
                    AgentModelClient.ToolCall("c5", "device_info", """{"target":"status"}"""),
                ).content,
            )
            assertTrue(directStatus.getBoolean("ok"))
        }
    }

    @Test
    fun readonlySubagentGuardAllowsReadsAndBlocksWritesWithinConsolidatedTools() {
        assertEquals(
            ToolExecutionDecision.Allow,
            SubagentToolGuard.evaluate("device_info", """{"target":"status"}""", readonly = true),
        )
        assertEquals(
            ToolExecutionDecision.Allow,
            SubagentToolGuard.evaluate("calendar", """{"action":"search","query":"开会"}""", readonly = true),
        )
        assertEquals(
            ToolExecutionDecision.Allow,
            SubagentToolGuard.evaluate("alarm", """{"action":"list_alarms"}""", readonly = true),
        )
        assertEquals(
            ToolExecutionDecision.Allow,
            SubagentToolGuard.evaluate("note", """{"action":"read","note_id":"u1"}""", readonly = true),
        )
        assertEquals(
            ToolExecutionDecision.Allow,
            SubagentToolGuard.evaluate("personal_search", """{"source":"notification_history"}""", readonly = true),
        )

        listOf(
            "device_control" to """{"action":"volume","stream":"media","percent":50}""",
            "device_control" to """{}""",
            "calendar" to """{"action":"create","title":"x"}""",
            "calendar" to """{"action":"delete","event_id":"1"}""",
            "alarm" to """{"action":"create_alarm","hour":7,"minute":0}""",
            "alarm" to """{"action":"delete","alarm_id":"1"}""",
            "note" to """{"action":"create","content":"x"}""",
            "note" to """{"action":"delete","note_id":"u1"}""",
        ).forEach { (tool, args) ->
            val decision = SubagentToolGuard.evaluate(tool, args, readonly = true)
            assertTrue("$tool($args) 应在只读子智能体中被拦截", decision is ToolExecutionDecision.Reject)
            assertEquals("SUBAGENT_READONLY_LOCKED", (decision as ToolExecutionDecision.Reject).code)
        }
    }

    @Test
    fun mcpPolicyAndBridgeClassifyAndProjectMultiTierConsolidatedTools() {
        assertEquals(
            setOf(McpExposureTier.BASIC, McpExposureTier.PERSONAL),
            McpServerToolPolicy.tiersOf("device_info"),
        )
        assertEquals(
            setOf(McpExposureTier.DEVICE_CONTROL, McpExposureTier.SYSTEM_MODIFY),
            McpServerToolPolicy.tiersOf("device_control"),
        )
        assertEquals(
            McpExposureTier.DEVICE_CONTROL,
            McpServerToolPolicy.tierOf("device_control", JSONObject().put("action", "volume")),
        )
        assertEquals(
            McpExposureTier.SYSTEM_MODIFY,
            McpServerToolPolicy.tierOf("device_control", JSONObject().put("action", "setting")),
        )
        assertEquals(
            McpExposureTier.PERSONAL,
            McpServerToolPolicy.tierOf("personal_search"),
        )
        assertEquals(
            McpExposureTier.CREDENTIALS,
            McpServerToolPolicy.tierOf("read_credentials"),
        )

        val catalog = AgentToolCatalog.build(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
        )
        val controlFn = (0 until catalog.length())
            .map { catalog.getJSONObject(it).getJSONObject("function") }
            .single { it.getString("name") == "device_control" }
        assertEquals(
            setOf(McpExposureTier.DEVICE_CONTROL, McpExposureTier.SYSTEM_MODIFY),
            McpServerToolBridge.tiersOf(controlFn),
        )
        val deviceControlOnly = AgentConsolidatedTools.filterFunction(controlFn) { member ->
            McpServerToolPolicy.tierOf(member.legacyName) == McpExposureTier.DEVICE_CONTROL
        }
        assertNotNull(deviceControlOnly)
        assertEquals(
            setOf(McpExposureTier.DEVICE_CONTROL),
            McpServerToolBridge.tiersOf(requireNotNull(deviceControlOnly)),
        )
        assertFalse("setting" in AgentConsolidatedTools.activeSelectors(requireNotNull(deviceControlOnly)))
    }

    @Test
    fun traceFormatterResolvesConsolidatedArgumentsAndResults() {
        val context = RuntimeEnvironment.getApplication()
        val formatter = AgentTraceFormatter()
        val searchCall = AgentModelClient.ToolCall(
            id = "s1",
            name = "personal_search",
            argumentsJson = """{"source":"notification_history","query":"快递"}""",
        )
        val legacySearchCall = AgentModelClient.ToolCall(
            id = "s1",
            name = "search_notification_history",
            argumentsJson = """{"query":"快递"}""",
        )
        assertEquals(formatter.summarizeArguments(legacySearchCall), formatter.summarizeArguments(searchCall))
        val searchResult = AgentModelClient.ToolResult("""{"ok":true,"items":[{},{}]}""")
        assertEquals(
            formatter.summarizeResult("search_notification_history", searchResult),
            formatter.summarizeResult(searchCall, searchResult),
        )

        val brightnessCall = AgentModelClient.ToolCall(
            id = "b1",
            name = "device_control",
            argumentsJson = """{"action":"brightness","percent":80}""",
        )
        val legacyBrightnessCall = AgentModelClient.ToolCall(
            id = "b1",
            name = "set_brightness",
            argumentsJson = """{"percent":80}""",
        )
        assertEquals(formatter.summarizeArguments(legacyBrightnessCall), formatter.summarizeArguments(brightnessCall))
        val brightnessResult = AgentModelClient.ToolResult("""{"ok":true,"verified":true,"before":30,"after":80}""")
        assertEquals(
            formatter.summarizeResult("set_brightness", brightnessResult),
            formatter.summarizeResult(brightnessCall, brightnessResult),
        )

        val fallbackCall = AgentModelClient.ToolCall(
            id = "bad",
            name = "device_info",
            argumentsJson = """{}""",
        )
        assertEquals(
            context.getString(R.string.ui_misc_tool_device_info),
            formatter.summarizeArguments(fallbackCall),
        )
    }

    @Test
    fun fullCatalogToolCountReflectsConsolidatedSurface() {
        val full = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            skillGitHubDiscovery = true,
            skillGitHubInstall = true,
            memoryTools = true,
            capabilities = AgentToolCapabilities(rootAvailable = true, lsposedAvailable = true),
        )
        val names = full.toolNames()
        assertEquals(61, names.size)
        assertTrue("show_image" in names)
        assertTrue(
            setOf(
                "app_functions",
                "device_info", "device_control",
                "calendar", "alarm", "note",
                "personal_search", "personal_activity", "read_credentials",
                "read_personal_item", "summarize_bills",
                "mind_read", "mind_update", "mind_write_brief", "mind_forget",
            ).all { it in names },
        )
        assertTrue(AgentConsolidatedTools.legacyToolNames.none { it in names })
    }

    private fun JSONArray.toolNames(): Set<String> =
        (0 until length()).mapTo(linkedSetOf()) { getJSONObject(it).getJSONObject("function").getString("name") }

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

    private object NoOpLogger : AgentLogger {
        override fun debug(message: () -> String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, throwable: Throwable?) = Unit
    }
}
