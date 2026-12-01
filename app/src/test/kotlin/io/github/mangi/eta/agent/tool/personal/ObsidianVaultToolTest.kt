package io.github.mangi.eta.agent.tool.personal

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ObsidianVaultToolTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun inspectsRecentTodosAndCaseInsensitiveSearchWhileSkippingHiddenFiles() {
        val vault = File(temporary.root, "Documents/Obsidian Vault").apply { mkdirs() }
        File(vault, "Older.md").apply { writeText("# Older"); setLastModified(1_000_000L) }
        File(vault, "Newest.md").apply {
            writeText("# Project\n- [x] Done\n- [ ] Call the library\nSomething else")
            setLastModified(2_000_000L)
        }
        listOf(".git", ".obsidian", ".trash", ".weave-epub-reader", ".assets").forEach { name ->
            File(vault, "$name/Hidden.md").apply { parentFile!!.mkdirs(); writeText("- [ ] Call the library") }
        }
        File(vault, "Huge.md").writeText("x".repeat(262_145))
        val tool = ObsidianVaultTool(temporary.root.toPath())
        val recent = tool.execute(JSONObject())
        assertEquals(3, recent.getInt("scanned_files"))
        assertEquals(2, recent.getInt("count"))
        assertTrue(recent.getBoolean("scan_limited"))
        assertEquals("Newest", recent.getJSONArray("items").getJSONObject(0).getString("title"))
        val todo = tool.execute(JSONObject().put("mode", "todos")).getJSONArray("items")
        assertEquals(1, todo.length())
        assertEquals(3, todo.getJSONObject(0).getInt("line"))
        assertEquals("Call the library", todo.getJSONObject(0).getString("text"))
        val search = tool.execute(JSONObject().put("mode", "search").put("query", "LIBRARY"))
        assertEquals(1, search.getInt("count"))
        assertEquals("Newest.md", search.getJSONArray("items").getJSONObject(0).getString("path"))
    }

    @Test
    fun rejectsTraversalAndAcceptsCustomVaultInSharedStorage() {
        val storage = temporary.newFolder("shared")
        val vault = File(storage, "Custom vault").apply { mkdirs() }
        File(vault, "A.md").writeText("notes")
        val tool = ObsidianVaultTool(storage.toPath())
        assertTrue(tool.execute(JSONObject().put("vault_path", vault.absolutePath)).getBoolean("ok"))
        for (path in listOf("../elsewhere", "Custom vault/../Custom vault", temporary.root.absolutePath)) {
            assertFalse(tool.execute(JSONObject().put("vault_path", path)).getBoolean("ok"))
        }
        assertFalse(tool.execute(JSONObject().put("mode", "search")).getBoolean("ok"))
    }
}
