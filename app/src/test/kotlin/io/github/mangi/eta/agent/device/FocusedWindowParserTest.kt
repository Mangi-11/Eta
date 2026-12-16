package io.github.mangi.eta.agent.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusedWindowParserTest {
    @Test
    fun `uses focused app when current focus is null`() {
        val parsed = FocusedWindowParser.parse(
            """
            mCurrentFocus=null
            mFocusedApp=ActivityRecord{abc u0 com.example.app/.MainActivity t42}
            """.trimIndent(),
        )

        assertEquals("com.example.app", parsed?.packageName)
        assertEquals("com.example.app/.MainActivity", parsed?.component)
        assertEquals(0, parsed?.userId)
    }

    @Test
    fun `extracts cloned multi-user id from focused window`() {
        val parsed = FocusedWindowParser.parse(
            "mCurrentFocus=Window{1a2b3c4 u999 com.tencent.mm/com.tencent.mm.ui.LauncherUI}",
        )

        assertEquals("com.tencent.mm", parsed?.packageName)
        assertEquals("com.tencent.mm/com.tencent.mm.ui.LauncherUI", parsed?.component)
        assertEquals(999, parsed?.userId)
    }

    @Test
    fun `similar package names remain distinct`() {
        val parsed = FocusedWindowParser.parse(
            "mCurrentFocus=Window{abc u0 com.foobar/.MainActivity}",
        )

        assertEquals("com.foobar", parsed?.packageName)
    }

    @Test
    fun `missing focus returns null`() {
        assertNull(FocusedWindowParser.parse("WINDOW MANAGER WINDOWS"))
    }
}
