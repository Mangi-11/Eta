package io.github.mangi.eta.agent.tool.personal

import android.database.sqlite.SQLiteDatabase
import io.github.mangi.eta.agent.model.catalog.AgentPatrolToolCatalog
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** 汇总 Weave 与 Moon+ Reader Pro 的本地阅读数据。 */
internal object ReadingProgressTool {
    fun execute(
        storage: Path, snapshots: AgentPrivateDatabaseTools, rootAvailable: Boolean, args: JSONObject,
    ): JSONObject {
        val limit = args.optInt("limit", 20).coerceIn(1, 50)
        val vault = ObsidianVaultTool.resolveVault(storage, args.optString("vault_path"))
        val weaveDir = vault?.resolve(".weave-epub-reader")?.takeIf { Files.isDirectory(it, NOFOLLOW_LINKS) }
        val weave = weaveDir?.resolve("library-state.json")?.let { readBoundedUtf8(it, 8 * 1024 * 1024) }
            ?.let { runCatching { parseWeave(JSONObject(it)) }.getOrNull() }
        val moon = if (rootAvailable) snapshots.readSqlite(
            "/data/user/{user}/com.flyersoft.moonreaderp/databases/mrbooks.db", 64L * 1024 * 1024,
        ) { parseMoon(it, limit) } else null
        val sources = listOf(source("weave", weave != null), source("moon_reader_pro", moon != null))
        return patrolResult(AgentPatrolToolCatalog.READING, (weave.orEmpty() + moon.orEmpty())
            .sortedByDescending { it.optLong("last_read_at") }.take(limit)).put("sources", JSONArray(sources))
    }

    internal fun parseWeave(json: JSONObject): List<JSONObject> {
        val books = json.getJSONObject("books")
        return books.keys().asSequence().take(2_000).mapNotNull { key ->
            val book = books.optJSONObject(key) ?: return@mapNotNull null
            val reading = book.optJSONObject("readingState")
            val position = reading?.optJSONObject("currentPosition")
            val stats = book.optJSONObject("readingStats") ?: reading?.optJSONObject("readingStats")
            val analytics = book.optJSONObject("analytics")
            val title = book.textField("displayTitle").ifBlank { book.textField("bookTitle") }
            JSONObject().put("source", "weave").put("title", title)
                .put("author", book.textField("bookAuthor"))
                .put("path", book.textField("bookPath", 512).ifBlank { key.take(512) })
                .put("percent", (position?.optDouble("percent")?.takeIf(Double::isFinite)
                    ?: book.optDouble("percent", 0.0)).takeIf(Double::isFinite)?.coerceIn(0.0, 100.0) ?: 0.0)
                .put("chapter_index", position?.optInt("chapterIndex", -1)?.takeIf { it >= 0 }
                    ?: book.optInt("chapterIndex").coerceAtLeast(0))
                .put("chapter_count", position?.optInt("chapterCount", -1)?.takeIf { it >= 0 }
                    ?: book.optInt("chapterCount").coerceAtLeast(0))
                .put("total_read_time", stats?.optLong("totalReadTime", book.optLong("totalReadTime"))
                    ?: book.optLong("totalReadTime"))
                .put("last_read_at", timestamp(stats?.opt("lastReadTime") ?: book.opt("lastReadTime")))
                .put("highlight_count", analytics?.optInt("highlightCount") ?: book.optInt("highlightCount"))
                .put("excerpt_note_count", analytics?.optInt("excerptNoteCount") ?: book.optInt("excerptNoteCount"))
        }.toList().sortedByDescending { it.optLong("last_read_at") }
    }

    internal fun parseMoon(db: SQLiteDatabase, limit: Int): List<JSONObject> {
        val books = columns(db, "books")
        val stats = columns(db, "statistics")
        val notes = columns(db, "notes")
        fun Set<String>.firstColumn(vararg names: String) = names.firstOrNull { it in this }
        val bookPath = books.firstColumn("filename", "file", "bookfile") ?: error("Moon+ Reader filename unavailable")
        val bookTitle = books.firstColumn("book", "bookname", "title", "name", "booktitle")
        val bookAuthor = books.firstColumn("author", "bookauthor")
        val noteKey = notes.firstColumn("filename", "book")
            ?.takeIf { setOf("lastchapter", "time", "note", "original").all(notes::contains) }
        val statistics = if (setOf("filename", "usedtime", "readwords", "dates").all(stats::contains))
            readMoonStatistics(db) else emptyMap()
        fun expression(column: String?): String = column?.let { "b.\"$it\"" } ?: "NULL"
        val maxNoteTime = if (noteKey == null) "NULL" else "n.latest_note"
        val noteJoin = if (noteKey == null) "" else
            "LEFT JOIN (SELECT $noteKey, MAX(time) AS latest_note FROM notes GROUP BY $noteKey) n ON n.$noteKey=b.$bookPath"
        val candidates = db.rawQuery(
            """SELECT ${expression(bookPath)}, ${expression(bookTitle)}, ${expression(bookAuthor)}, $maxNoteTime
               FROM books b $noteJoin ORDER BY b.rowid DESC LIMIT 4096""".trimIndent(), null,
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val filename = rows.getString(0) ?: continue
                    val notesAt = timestamp(rows.getString(3))
                    add(MoonBook(filename, rows.getString(1), rows.getString(2), statistics[filename], notesAt))
                }
            }
        }
        return candidates.sortedByDescending(MoonBook::lastReadAt).take(limit.coerceIn(1, 50)).map { book ->
            JSONObject().put("source", "moon_reader_pro").put("path", book.filename.take(512))
                .put("title", (book.title?.takeIf(String::isNotBlank) ?: book.filename.substringAfterLast('/')).take(300))
                .put("author", book.author.orEmpty().take(200))
                .put("last_read_at", book.lastReadAt)
                .apply {
                    book.statistics?.let { statistics ->
                        put("total_read_time", statistics.usedTime)
                        put("read_words", statistics.words)
                        statistics.percent?.let { put("percent", it) }
                    }
                    noteKey?.let { put("recent_notes", recentNotes(db, it, book.filename)) }
                }
        }
    }

    private data class MoonBook(
        val filename: String, val title: String?, val author: String?, val statistics: MoonStatistics?, val notesAt: Long,
    ) {
        val lastReadAt get() = maxOf(statistics?.lastReadAt ?: 0L, notesAt)
    }

    private data class MoonStatistics(
        val usedTime: Long = 0L, val words: Long = 0L, val lastReadAt: Long = 0L, val percent: Double? = null,
        val percentAt: Long = 0L,
    )

    private fun readMoonStatistics(db: SQLiteDatabase): Map<String, MoonStatistics> =
        db.rawQuery(
            "SELECT filename, usedTime, readWords, substr(dates,-8192) FROM statistics ORDER BY rowid DESC LIMIT 4096", null,
        ).use { rows ->
            val result = mutableMapOf<String, MoonStatistics>()
            while (rows.moveToNext()) {
                val path = rows.getString(0) ?: continue
                val existing = result[path] ?: MoonStatistics()
                var readAt = existing.lastReadAt
                var progressAt = existing.percentAt
                var percent = existing.percent
                for (line in rows.getString(3).orEmpty().lineSequence()) {
                    // Moon+ 的日期记录形如 epochDay|阅读时长@字数 #进度%。
                    val date = line.trim().substringBefore('|')
                    val day = date.toLongOrNull()
                    val at = if (day != null && day in 10_000L..100_000L && '|' in line) day * 86_400_000L
                        else timestamp(date)
                    if (at <= 0) continue
                    readAt = maxOf(readAt, at)
                    val position = line.substringAfter('#', "").substringBefore('%').trim().toDoubleOrNull()
                    if (at >= progressAt && position != null && position in 0.0..100.0) {
                        progressAt = at
                        percent = position
                    }
                }
                result[path] = MoonStatistics(existing.usedTime + rows.getLong(1), existing.words + rows.getLong(2),
                    readAt, percent, progressAt)
            }
            result
        }

    private fun recentNotes(db: SQLiteDatabase, key: String, path: String): JSONArray =
        db.rawQuery(
            "SELECT lastChapter, time, substr(note,1,360), substr(original,1,360) FROM notes WHERE $key=? ORDER BY time DESC LIMIT 3",
            arrayOf(path),
        ).use { rows ->
            JSONArray().apply {
                while (rows.moveToNext()) {
                    val chapter = rows.getString(0)?.take(120).orEmpty()
                    put(JSONObject().put("last_chapter", chapter.toIntOrNull() ?: chapter)
                        .put("time", timestamp(rows.getString(1))).put("note", rows.getString(2).orEmpty())
                        .put("original", rows.getString(3).orEmpty()))
                }
            }
        }

    private fun columns(db: SQLiteDatabase, table: String): Set<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(1).lowercase()) }
        }

    private fun timestamp(value: Any?): Long {
        val text = value?.toString().orEmpty()
        val numeric = text.toLongOrNull() ?: return runCatching { Instant.parse(text).toEpochMilli() }.getOrDefault(0L)
        return when {
            numeric < 0 -> 0
            numeric in 1_000_000_000L..9_999_999_999L -> numeric * 1_000L
            else -> numeric
        }
    }

    private fun source(name: String, available: Boolean) = JSONObject().put("id", name).put("available", available)
}
