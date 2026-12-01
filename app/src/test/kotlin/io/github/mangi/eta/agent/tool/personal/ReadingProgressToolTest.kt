package io.github.mangi.eta.agent.tool.personal

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReadingProgressToolTest {
    @Test
    fun readsNestedWeaveProgressAndAnalyticsInRecentOrder() {
        val rows = ReadingProgressTool.parseWeave(JSONObject("""
            {"books":{
              "old.epub":{"bookTitle":"Old","readingStats":{"lastReadTime":"2025-01-01T00:00:00Z"}},
              "new.epub":{"displayTitle":"New","bookTitle":"Original","bookAuthor":"Author",
                "bookPath":"library/new.epub","chapterCount":8,
                "readingState":{"currentPosition":{"percent":41.5,"chapterIndex":2},
                  "readingStats":{"lastReadTime":1760000000123,"totalReadTime":901}},
                "analytics":{"highlightCount":4,"excerptNoteCount":3}}
            }}
        """.trimIndent()))
        assertEquals(listOf("New", "Old"), rows.map { it.getString("title") })
        val first = rows.first()
        assertEquals("Author", first.getString("author"))
        assertEquals("library/new.epub", first.getString("path"))
        assertEquals(41.5, first.getDouble("percent"), 0.0)
        assertEquals(2, first.getInt("chapter_index"))
        assertEquals(8, first.getInt("chapter_count"))
        assertEquals(901L, first.getLong("total_read_time"))
        assertEquals(1760000000123L, first.getLong("last_read_at"))
        assertEquals(4, first.getInt("highlight_count"))
        assertEquals(3, first.getInt("excerpt_note_count"))
    }

    @Test
    fun joinsMoonBooksWithStatisticsAndRecentNotesUsingRealSqlite() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE books (filename TEXT, book TEXT, author TEXT)")
            db.execSQL("CREATE TABLE statistics (filename TEXT, usedTime INTEGER, readWords INTEGER, dates TEXT)")
            db.execSQL("CREATE TABLE notes (book TEXT, filename TEXT, lastChapter INTEGER, time INTEGER, note TEXT, original TEXT)")
            db.execSQL("INSERT INTO books VALUES ('/old.epub','Old','A'),('/new.epub','New','B')")
            db.execSQL("INSERT INTO statistics VALUES (?,?,?,?)", arrayOf<Any>("/old.epub", 10, 100, "20299|10@100 #14%"))
            db.execSQL("INSERT INTO statistics VALUES (?,?,?,?)", arrayOf<Any>("/new.epub", 20, 210,
                "20300|5@99 #18%\n20301|15@111 #41.5%\n"))
            db.execSQL("INSERT INTO notes VALUES ('New','/new.epub',3,1760000000323,'Note','Passage'),('New','/new.epub',2,1760000000253,'Earlier','Text')")
            val newBook = ReadingProgressTool.parseMoon(db, 1).single()
            assertEquals("New", newBook.getString("title"))
            assertEquals(20L, newBook.getLong("total_read_time"))
            assertEquals(210L, newBook.getLong("read_words"))
            assertEquals(41.5, newBook.getDouble("percent"), 0.0)
            assertEquals(20_299L * 86_400_000L, ReadingProgressTool.parseMoon(db, 2)[1].getLong("last_read_at"))
            assertEquals(1760000000323L, newBook.getLong("last_read_at"))
            val latest = newBook.getJSONArray("recent_notes").getJSONObject(0)
            assertEquals(3, latest.getInt("last_chapter"))
            assertEquals("Note", latest.getString("note"))
            assertEquals("Passage", latest.getString("original"))
        }
    }
}
