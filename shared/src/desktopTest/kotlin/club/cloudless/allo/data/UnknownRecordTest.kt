package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Unknown
import club.cloudless.allo.db.OcrmDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The record of what a build could not read, against real SQLite (#144).
 *
 * Here rather than with the core tests because what is asserted lives in the
 * two columns and the one statement that writes them: a list kept as text, a
 * minimum taken across syncs, and two NULLs meaning "nothing was skipped". The
 * in-memory fake would agree with whatever Kotlin said and prove nothing about
 * any of it.
 */
class UnknownRecordTest {
    private val book = "/carddav/u/contacts/"

    private lateinit var db: OcrmDatabase

    private fun store(): SqlStore {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        db = OcrmDatabase(driver)
        return SqlStore(db)
    }

    @Test
    fun `a book nothing was skipped in has no record`() {
        val store = store()
        assertNull(store.unknown(book), "a book never synced")
        store.setCursor(book, 7)
        assertNull(store.unknown(book), "and a book synced with nothing to skip")
    }

    @Test
    fun `it survives being written and read back`() {
        val store = store()
        store.noteUnknown(book, 12, "mood")
        assertEquals(Unknown(12, listOf("mood")), store.unknown(book))
    }

    @Test
    fun `the oldest sequence number wins, whatever order they arrive in`() {
        val store = store()
        store.noteUnknown(book, 12, "mood")
        store.noteUnknown(book, 4, "weather")
        store.noteUnknown(book, 30, "mood")
        assertEquals(Unknown(4, listOf("mood", "weather")), store.unknown(book), "names once each")
    }

    @Test
    fun `clearing it leaves nothing behind for the next skip to inherit`() {
        val store = store()
        store.noteUnknown(book, 12, "mood")
        store.clearUnknown(book)
        assertNull(store.unknown(book))

        // The one that matters: an empty list read back as a list with one
        // blank name in it would make every later sync rewind, because a blank
        // name is not a kind and the record would never clear.
        store.noteUnknown(book, 20, "weather")
        assertEquals(Unknown(20, listOf("weather")), store.unknown(book))
    }

    @Test
    fun `a record with no names in it is no record at all`() {
        // Not something this app writes - it clears both columns together -
        // but the shape has to be read safely all the same, because a blank
        // name is not a kind and never will be, so a record holding one could
        // never clear itself and would stop every rewind after it. Written
        // straight through the query, since nothing above can produce it.
        val store = store()
        store.setCursor(book, 9)
        db.ocrmQueries.setUnknown(5, "", book)

        assertEquals(Unknown(5, emptyList()), store.unknown(book), "no names, not one blank name")
    }

    @Test
    fun `it does not disturb the cursor it sits next to`() {
        val store = store()
        store.setCursor(book, 9)
        store.noteUnknown(book, 5, "mood")
        assertEquals(9, store.cursor(book))
        store.clearUnknown(book)
        assertEquals(9, store.cursor(book), "and clearing it is not a rewind either")
    }

    @Test
    fun `it is kept per book`() {
        val store = store()
        val other = "/carddav/u/work/"
        store.noteUnknown(book, 5, "mood")
        assertNull(store.unknown(other), "one book's newer server is not another's")
        store.noteUnknown(other, 8, "weather")
        assertEquals(Unknown(5, listOf("mood")), store.unknown(book))
        assertEquals(Unknown(8, listOf("weather")), store.unknown(other))
    }

    @Test
    fun `writing it does not need the book to have been synced first`() {
        // `noteUnknown` is reached from inside a pull, which has a row by then,
        // but the row is created here all the same: a column written against a
        // book with no row would be an update of nothing, silently.
        val store = store()
        store.noteUnknown("/carddav/u/brand-new/", 3, "mood")
        assertEquals(Unknown(3, listOf("mood")), store.unknown("/carddav/u/brand-new/"))
    }
}
