package io.github.mangi.eta.config

import android.app.Application
import io.github.mangi.eta.agent.runtime.recipesEnabledForRun
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class ToolLoadingPreferencesTest {
    @Before
    fun setUp() {
        Prefs.initLocal(RuntimeEnvironment.getApplication())
        clear()
    }

    @After
    fun clear() {
        Prefs.localAgentPreferences()!!.edit().clear().commit()
    }

    @Test
    fun defaultsAndExplicitPreferencesAreLocal() {
        assertEquals("search", Prefs.toolLoadingMode())
        for (mode in listOf("off", "group", "search")) {
            Prefs.setToolLoadingMode(mode)
            assertEquals(mode, Prefs.localAgentPreferences()!!.getString(Prefs.Keys.AGENT_TOOL_LOADING_MODE, null))
        }
        Prefs.setToolLoadingMode("unknown")
        assertEquals("search", Prefs.toolLoadingMode())
        assertTrue(Prefs.isEnabled(Prefs.Keys.AGENT_SELF_AUTHOR_TOOLS))
        assertTrue(recipesEnabledForRun(null, roleplay = false))
        assertFalse(recipesEnabledForRun(null, roleplay = true))
        Prefs.localAgentPreferences()!!.edit().putBoolean(Prefs.Keys.AGENT_SELF_AUTHOR_TOOLS, false).apply()
        assertFalse(recipesEnabledForRun(null, roleplay = false))
        assertTrue(Prefs.mcpToolExposureDeferred())
        Prefs.setMcpToolExposureDeferred(false)
        assertFalse(Prefs.mcpToolExposureDeferred())
        assertFalse(Prefs.localAgentPreferences()!!.getBoolean(Prefs.Keys.AGENT_MCP_EXPOSURE_DEFERRED, true))
        Prefs.setMcpToolExposureDeferred(true)
        assertTrue(Prefs.mcpToolExposureDeferred())
    }

    @Test
    fun activeConversationKeepsItsModeUntilCompaction() {
        assertEquals("search", Prefs.resolveToolLoadingMode("a"))
        Prefs.setNativeToolGroups("a", setOf("screen", "recipe:daily"), frozen = true)
        Prefs.setToolLoadingMode("group")
        assertEquals("group", Prefs.resolveToolLoadingMode(""))
        assertEquals("search", Prefs.resolveToolLoadingMode("a"))
        Prefs.unlockToolLoadingModeAtCompaction("b")
        assertEquals("search", Prefs.resolveToolLoadingMode("a"))
        assertEquals(Prefs.NativeToolGroups(setOf("screen", "recipe:daily"), true), Prefs.nativeToolGroups("a"))
        Prefs.unlockToolLoadingModeAtCompaction("a")
        assertEquals(null, Prefs.nativeToolGroups("a"))
        assertEquals("group", Prefs.resolveToolLoadingMode("a"))
        Prefs.setToolLoadingMode("off")
        assertEquals("group", Prefs.resolveToolLoadingMode("a"))
        assertEquals("off", Prefs.resolveToolLoadingMode("b"))
        assertEquals("group", Prefs.resolveToolLoadingMode("a", frozenMode = "group"))
    }
}
