package io.github.mangi.eta.agent.tool.personal

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrowserHistoryToolTest {
    @Test
    fun convertsWebKitTimeAndQueriesChromiumSqliteWithoutLeakingUrlSecrets() {
        val unixTime = 1_760_000_000_123L
        val webkit = (unixTime + 11_644_473_600_000L) * 1000
        assertEquals(unixTime, BrowserHistoryTool.webkitToUnixMillis(webkit))
        assertEquals(0L, BrowserHistoryTool.webkitToUnixMillis(0))
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE urls (url TEXT, title TEXT, visit_count INTEGER, last_visit_time INTEGER)")
            db.execSQL("INSERT INTO urls VALUES (?,?,?,?)", arrayOf<Any>("https://user:secret@example.org/report?token=PRIVATE#fragment", "Daily report", 4, webkit))
            db.execSQL("INSERT INTO urls VALUES (?,?,?,?)", arrayOf<Any>("https://example.org/old", "Old report", 3, webkit - 60_000_000L))
            val selected = BrowserHistoryTool.queryHistory(db, "REPORT", unixTime - 10_000L, 20).single()
            assertEquals("https://example.org/report", selected.getString("url"))
            assertEquals(4, selected.getInt("visit_count"))
            assertEquals(unixTime, selected.getLong("time"))
            assertTrue(BrowserHistoryTool.queryHistory(db, "PRIVATE", unixTime - 10_000L, 20).isEmpty())
            assertTrue(BrowserHistoryTool.queryHistory(db, "secret", unixTime - 10_000L, 20).isEmpty())
            assertTrue(BrowserHistoryTool.queryHistory(db, "%", unixTime - 10_000L, 20).isEmpty())
        }
    }

    @Test
    fun traversesAllChromiumBookmarkRootsAndNestedFolders() {
        val json = JSONObject("""
          {"roots":{
            "bookmark_bar":{"name":"Bar","children":[
              {"type":"folder","name":"Study","children":[
                {"type":"url","name":"Kotlin notes","url":"https://example.org/Kotlin?session=secret#private","date_added":"13300000000000000"}]}]},
            "other":{"name":"Other","children":[{"type":"url","name":"Other match","url":"http://example.org/kotlin#private"}]},
            "synced":{"name":"Mobile","children":[
              {"type":"url","name":"Synced match","url":"https://example.org/kotlin?key=SECRET"},
              {"type":"url","name":"Ignored bookmarklet","url":"javascript:alert(1)"}]}
          }}
        """.trimIndent())
        val rows = BrowserHistoryTool.parseBookmarks(json, "kotlin", 50)
        assertEquals(3, rows.size)
        assertEquals("Bar / Study", rows.first().getString("folder"))
        assertTrue(rows.all { it.getString("url").contains("example.org") })
        assertFalse(rows.toString().contains("secret", ignoreCase = true))
        assertEquals(1, BrowserHistoryTool.parseBookmarks(json, "synced", 20).size)
        assertTrue(BrowserHistoryTool.parseBookmarks(json, "secret", 20).isEmpty())
    }

    @Test
    fun snapshotsCheckBothMountNamespacesAndRejectSymlinkTargets() {
        val path = "/data/user/0/example/app_chrome/Default/History"
        val script = snapshotCommand(path, "/cache/test.db", 1024, includeSidecars = true)
        assertTrue(script.indexOf("source='$path'") < script.indexOf("/proc/1/root$path"))
        assertTrue(script.contains("[ ! -L \"\$source\" ] && [ -f \"\$source\" ]"))
        assertTrue(script.contains("[ ! -L \"\$sidecar\" ]"))
        assertTrue(script.contains("head -c 1025"))
        assertFalse(snapshotCommand(path, "/cache/test.json", 1024, includeSidecars = false).contains("-wal"))
    }
}
