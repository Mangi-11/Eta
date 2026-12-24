package io.github.mangi.eta.agent.context

import io.github.mangi.eta.agent.device.BoundedRootCommandExecutor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DmpSqliteProtocolTest {
    @Test
    fun resolvesValidDatabasePathsAndRejectsTraversal() {
        assertEquals(
            "/data/user/0/com.oplus.dmp/databases/com.coloros.note#note-mini-search.db",
            DmpSqliteProtocol.resolveDatabasePath(0, "com.coloros.note#note"),
        )
        assertEquals(
            "/data/user/10/com.oplus.dmp/databases/calendarTodo-mini-search.db",
            DmpSqliteProtocol.resolveDatabasePath(10, "calendarTodo"),
        )
        listOf(
            "../notes",
            "a/b",
            "a\\b",
            ".",
            "..",
            "a#b#c",
            "a..b",
            "",
            "notes;DROP",
        ).forEach { bad ->
            assertFalse(bad, DmpSqliteProtocol.isValidResource(bad))
            assertNull(bad, DmpSqliteProtocol.resolveDatabasePath(0, bad))
        }
        assertNull(DmpSqliteProtocol.resolveDatabasePath(-1, "calendarTodo"))
    }

    @Test
    fun detectsPlaintextSqliteHeaderAndRejectsEncryptedBytes() {
        val header = "SQLite format 3\u0000extra".toByteArray(Charsets.US_ASCII)
        assertTrue(DmpSqliteProtocol.isPlaintextSqliteHeader(header))
        assertFalse(DmpSqliteProtocol.isPlaintextSqliteHeader("SQLite format 3".toByteArray(Charsets.US_ASCII)))
        assertFalse(DmpSqliteProtocol.isPlaintextSqliteHeader(ByteArray(16) { 0x42 }))
    }

    @Test
    fun buildsParameterizedAliasesAndClausesForMetainfo() {
        val query = DmpQuery(
            resource = "com.coloros.note#note",
            projection = listOf(
                DmpProjection("id", "docID", 64),
                DmpProjection("title", "titleCom", 512),
            ),
            selection = "(valid = 1) AND (recycle_timeCom = 0)",
            sortOrder = "CAST(update_timeCom AS INTEGER) DESC, docID DESC",
            limit = 11,
            offset = 20,
        )
        assertEquals(
            "SELECT (docID) AS eta_c0, (titleCom) AS eta_c1 FROM metainfo " +
                "WHERE ((valid = 1) AND (recycle_timeCom = 0)) " +
                "ORDER BY CAST(update_timeCom AS INTEGER) DESC, docID DESC LIMIT 11 OFFSET 20",
            DmpSqliteProtocol.buildSql(query),
        )
    }

    @Test
    fun truncatesOnUnicodeCodePointBoundaries() {
        assertEquals("你好😀" to true, DmpSqliteProtocol.truncateCellText("你好😀世界", 3))
        assertEquals("你好😀" to false, DmpSqliteProtocol.truncateCellText("你好😀", 3))
    }

    @Test
    fun roundTripsRequestsAndResultsIncludingNullEmptyAndTruncation() {
        val query = DmpQuery(
            resource = "standard_data#flight",
            projection = listOf(DmpProjection("id", "docID", 64), DmpProjection("title", "titleCom", 256)),
            selection = "valid = 1",
            sortOrder = "docID DESC",
            limit = 5,
            offset = 2,
        )
        val encodedReq = DmpSqliteProtocol.encodeRequest(0, query)
        val decodedReq = DmpSqliteProtocol.decodeRequest(encodedReq)
        assertEquals(DmpSqliteProtocol.Request(0, query), decodedReq)

        val success = DmpQueryResult.Success(
            rows = listOf(mapOf("id" to "7", "title" to null), mapOf("id" to "8", "title" to "")),
            truncatedFields = setOf("title"),
        )
        assertEquals(success, DmpSqliteProtocol.decodeResult(DmpSqliteProtocol.encodeResult(success)))

        val missing = DmpQueryResult.Failure("DMP_COLUMN_MISSING", "caption_content0Com")
        assertEquals(missing, DmpSqliteProtocol.decodeResult(DmpSqliteProtocol.encodeResult(missing)))
    }

    @Test
    fun classifiesMissingColumnOnlyWhenReferenced() {
        val query = DmpQuery("gallery", listOf(DmpProjection("caption", "caption_content0Com")))
        assertEquals(
            "caption_content0Com",
            DmpSqliteProtocol.classifyMissingColumn(query, "no such column: caption_content0Com (code 1 SQLITE_ERROR)"),
        )
        assertNull(
            DmpSqliteProtocol.classifyMissingColumn(query, "no such column: unrelatedCom"),
        )
        assertTrue(DmpSqliteProtocol.hasMissingTable("android.database.sqlite.SQLiteException: no such table: metainfo"))
    }

    @Test
    fun transportExecutesViaAppProcessAndHandlesEncryptedAndRootErrors() {
        val query = DmpQuery("calendarTodo", listOf(DmpProjection("id", "COUNT(docID)", 16)), selection = "0", limit = 1)
        val successStdout = DmpSqliteProtocol.MARKER + DmpSqliteProtocol.encodeResult(
            DmpQueryResult.Success(listOf(mapOf("id" to "0"))),
        ).toString() + "\n"
        var capturedCommand = ""
        var capturedInput = ""
        val transport = RootSqliteDmpQueryTransport(
            userId = 0,
            apkPath = "/data/app/eta/base.apk",
        ) { command, _, _, input ->
            capturedCommand = command
            capturedInput = input.toString(Charsets.UTF_8)
            BoundedRootCommandExecutor.Result(0, successStdout, "", false, false)
        }
        assertEquals(DmpQueryResult.Success(listOf(mapOf("id" to "0"))), transport.query(query))
        assertTrue(capturedCommand.contains("app_process /system/bin io.github.mangi.eta.agent.context.DmpSqliteQueryMain"))
        assertEquals("calendarTodo", JSONObject(capturedInput).getString("resource"))

        val encrypted = RootSqliteDmpQueryTransport(0, "/data/app/eta/base.apk") { _, _, _, _ ->
            val line = DmpSqliteProtocol.MARKER + DmpSqliteProtocol.encodeResult(
                DmpQueryResult.Failure("DMP_DATABASE_ENCRYPTED"),
            )
            BoundedRootCommandExecutor.Result(0, line, "", false, false)
        }
        assertEquals(DmpQueryResult.Failure("DMP_DATABASE_ENCRYPTED"), encrypted.query(query))

        val rootDenied = RootSqliteDmpQueryTransport(0, "/data/app/eta/base.apk") { _, _, _, _ ->
            BoundedRootCommandExecutor.Result.failed("ROOT_REQUIRED")
        }
        assertEquals(DmpQueryResult.Failure("ROOT_REQUIRED"), rootDenied.query(query))
    }

    @Test
    fun fallbackTransportSwitchesOnNoCursorAndPreservesAccessDenied() {
        var primaryCalls = 0
        var fallbackCalls = 0
        val noCursorFallback = FallbackDmpQueryTransport(
            primary = {
                primaryCalls++
                DmpQueryResult.Failure("DMP_NO_CURSOR")
            },
            fallback = {
                fallbackCalls++
                DmpQueryResult.Success(listOf(mapOf("id" to "1")))
            },
        )
        val q = DmpQuery("calendarTodo", listOf(DmpProjection("id", "docID")))
        assertEquals(DmpQueryResult.Success(listOf(mapOf("id" to "1"))), noCursorFallback.query(q))
        assertEquals(DmpQueryResult.Success(listOf(mapOf("id" to "1"))), noCursorFallback.query(q))
        // Once DMP_NO_CURSOR is observed, subsequent queries go directly to the SQLite snapshot transport.
        assertEquals(1, primaryCalls)
        assertEquals(2, fallbackCalls)

        var deniedFallbackCalls = 0
        val accessDenied = FallbackDmpQueryTransport(
            primary = { DmpQueryResult.Failure("DMP_ACCESS_DENIED") },
            fallback = {
                deniedFallbackCalls++
                DmpQueryResult.Success(emptyList())
            },
        )
        assertEquals(DmpQueryResult.Failure("DMP_ACCESS_DENIED"), accessDenied.query(q))
        assertEquals(0, deniedFallbackCalls)
    }
}
