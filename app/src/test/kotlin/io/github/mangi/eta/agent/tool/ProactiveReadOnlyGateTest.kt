package io.github.mangi.eta.agent.tool

import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentPhoneToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentRecipeToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentToolDirectory
import io.github.mangi.eta.data.model.ProactiveTurnOrigin
import io.github.mangi.eta.data.model.ToolRecipe
import io.github.mangi.eta.data.model.ToolRecipeStep
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveReadOnlyGateTest {
    @Test
    fun automaticPatrolCatalogOpensReadsAndKeepsMutationToolsHidden() {
        val automatic = setOf(ProactiveTurnOrigin.HEARTBEAT, ProactiveTurnOrigin.FEED, ProactiveTurnOrigin.GOAL_CHECK)
        assertEquals(automatic, ProactiveTurnOrigin.entries.filter(ProactiveReadOnlyGate::appliesTo).toSet())
        val recipe = recipe("file_query", ToolRecipeStep.FileRead("/sdcard/notes.md"))
        val fileReads = setOf("read_file", "stat_file", "list_directory", "glob_files", "grep_files", "read_image")
        val blocked = setOf(
            "write_file", "edit_file", "terminal", "terminal_job", "terminal_daemon",
            "tap", "open_uri", "set_alarm", "set_timer", "set_volume", "media_control",
            "set_setting", "set_device_state", "app_state_control",
        ) + AgentRecipeToolCatalog.names + AgentPhoneToolCatalog.writes
        fun tools(inspect: Boolean, root: Boolean = true, sensitive: Boolean = true) = AgentToolDirectory.schemas(
            AgentToolDirectory.build(
                terminalTools = false, browserTools = true, deviceDirectTools = true,
                deviceSensitiveReadTools = sensitive, deviceSensitiveActionTools = true,
                skillGitHubDiscovery = false, skillGitHubInstall = false,
                memoryTools = false, memoryWritable = false, capabilities = AgentToolCapabilities(rootAvailable = root),
                localWebSearch = true, disabledTools = emptySet(), unattendedPatrol = true, readOnlyFileTools = inspect,
                recipesEnabled = inspect, recipeTools = JSONArray().put(recipe.toSchema()),
            ),
        ).keys
        val active = tools(true)
        assertTrue(active.containsAll(fileReads + AgentPatrolToolCatalog.names + recipe.modelToolName))
        assertTrue(setOf("device_status", "inspect_app", "browser_use").all { it in active })
        blocked.forEach { name ->
            assertTrue(name, ProactiveReadOnlyGate.blocksLocalTool(name))
            assertFalse(name, name in active)
        }
        val disabled = tools(false)
        assertTrue((fileReads + AgentPatrolToolCatalog.localNames + recipe.modelToolName).none { it in disabled })
        assertTrue(AgentPatrolToolCatalog.BATTERY in disabled)
        val noRoot = tools(true, root = false)
        assertTrue(noRoot.containsAll(setOf(AgentPatrolToolCatalog.OBSIDIAN, AgentPatrolToolCatalog.READING)))
        assertTrue(setOf(AgentPatrolToolCatalog.FOLO, AgentPatrolToolCatalog.BROWSER, AgentPatrolToolCatalog.BATTERY).none { it in noRoot })
        assertTrue(AgentPatrolToolCatalog.names.none { it in tools(true, sensitive = false) })
    }

    @Test
    fun verifiesEveryStepAndRecursivelyRejectsWritesMissingTargetsAndCycles() {
        val input = recipe("read_sources", ToolRecipeStep.FileRead("/sdcard/notes.md"),
            ToolRecipeStep.SettingsRead("system", "screen_brightness"), ToolRecipeStep.ContentQuery("content://example/data"),
            ToolRecipeStep.HttpRequest("https://example.org/api"), ToolRecipeStep.Literal("read"))
        val compose = recipe("composed_reader", ToolRecipeStep.Compose(input.name))
        assertTrue(ProactiveReadOnlyGate.recipeAllowed(compose, mapOf(input.name to input)))
        assertFalse(ProactiveReadOnlyGate.recipeAllowed(compose, mapOf(input.name to input)) { it !is ToolRecipeStep.SettingsRead })
        assertFalse(ProactiveReadOnlyGate.recipeAllowed(compose, emptyMap()))
        for (step in listOf(
            ToolRecipeStep.FileWrite("/sdcard/notes.md", "mutation"),
            ToolRecipeStep.SettingsWrite("system", "screen_brightness", "30"),
            ToolRecipeStep.HttpRequest("https://example.org/api", method = "POST"),
            ToolRecipeStep.HttpRequest("https://example.org/api", headers = mapOf("X-HTTP-Method-Override" to "DELETE")),
            ToolRecipeStep.RootShell("rm -rf /sdcard/notes"),
            ToolRecipeStep.RootShell("touch /sdcard/notes"),
            ToolRecipeStep.RootShell("getprop > /sdcard/device.txt"),
            ToolRecipeStep.RootShell("getprop\nsettings put system screen_brightness 0"),
            ToolRecipeStep.RootShell("getprop \$(touch /sdcard/notes)"),
            ToolRecipeStep.Compose(compose.name),
        )) {
            assertFalse(step.toString(), ProactiveReadOnlyGate.recipeAllowed(compose,
                mapOf(input.name to input.copy(steps = input.steps + step), compose.name to compose)))
        }
        assertTrue(ProactiveReadOnlyGate.stepAllowed(ToolRecipeStep.RootShell("getprop ro.build.version.sdk")))
        assertTrue(ProactiveReadOnlyGate.stepAllowed(ToolRecipeStep.RootShell("settings get global airplane_mode_on")))
    }

    @Test
    fun exposesFixedQueryWrapperForApprovalAndDeniesOtherShellSyntax() {
        val path = "/data/local/tmp/eta/projects/cxseat/bin/cxseat-android"
        val read = "sh $path query {{action}} {{day}} {{room_id}} {{start}} {{end}} {{reserve_id}}"
        assertTrue(ProactiveReadOnlyGate.stepAllowed(ToolRecipeStep.RootShell(read)))
        assertFalse(ProactiveReadOnlyGate.automaticShellAllowed(read))
        assertEquals(path, ProactiveReadOnlyGate.queryWrapper(read)?.path)
        val quoted = "sh $path query '{{action}}' '{{day}}' '{{room_id}}' '{{start}}' '{{end}}' '{{reserve_id}}'"
        assertTrue(ProactiveReadOnlyGate.stepAllowed(ToolRecipeStep.RootShell(quoted)))
        assertEquals(read, ProactiveReadOnlyGate.queryWrapper(quoted)?.template)
        listOf("sh $path grab {{action}}", "$read > /sdcard/output", "sh /a/../b query",
            "sh /;command query", "$read;touch /sdcard/output").forEach { shell ->
            assertFalse(shell, ProactiveReadOnlyGate.stepAllowed(ToolRecipeStep.RootShell(shell)))
        }
    }

    private fun recipe(name: String, vararg steps: ToolRecipeStep) = ToolRecipe(
        name, "Tool fixture", JSONObject().put("type", "object").put("properties", JSONObject()), steps.toList(),
    )
}
