package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * An address book the server does not have, and the books next to it.
 *
 * Measured on the real `syncNow` against a server that answers 404 for one
 * collection and normally for the other: with the missing book named first in
 * the pairing code, the sync left the loop over the books and the healthy one
 * was not asked a single question - not its cards, not the module, not the
 * files. Named second, the same server and the same fault synced it fine. So
 * whether a book that is there got synced depended on the order the pairing
 * code happened to list them in, it did not heal by itself, and the one screen
 * about it said "that address book" without naming which (#262).
 *
 * Real SQLite and the real `Ocrm`, because the thing being measured is which
 * requests a sync makes and what it leaves behind, not what a function returns.
 */
class MissingBookDoesNotStopTheRestTest {
    private val gone = "/carddav/u/gone/"
    private val work = "/carddav/u/work/"
    private val alsoGone = "/carddav/u/also-gone/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(gone, work), null)

    private class Secret(private val value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) {}
        override fun clear() {}
    }

    private val seen = mutableListOf<String>()

    private lateinit var store: SqlStore

    /**
     * @param books what the pairing code names, in order.
     * @param unauthorized a token the server has stopped accepting, to check
     *   which of the two things a screen ends up saying.
     */
    private fun ocrm(books: List<String>, unauthorized: Boolean = false): Ocrm {
        val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        store = SqlStore(db)
        return Ocrm(
            db,
            Secret(ConnectionCode.encode(connection.copy(books = books))),
            HttpClient(
                MockEngine { request ->
                    val path = request.url.encodedPath
                    seen += path
                    val xml = headersOf("Content-Type", "application/xml")
                    when {
                        unauthorized && path.startsWith(work) ->
                            respond("", HttpStatusCode.Unauthorized, xml)
                        path.startsWith(gone) || path.startsWith(alsoGone) ->
                            respond("""<d:error xmlns:d="DAV:"/>""", HttpStatusCode.NotFound, xml)
                        else -> respond(
                            """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"></d:multistatus>""",
                            HttpStatusCode.MultiStatus,
                            xml,
                        )
                    }
                },
            ),
            allowHttp = true,
        )
    }

    private fun asked(book: String) = seen.any { it.startsWith(book) }

    @Test
    fun `the measured failure - the book that is still there is synced anyway`() = runTest {
        val state = ocrm(listOf(gone, work)).syncNow()

        assertTrue(asked(work), "the other book was never asked a single question")
        assertEquals("missing-book", state.error)
    }

    @Test
    fun `the answer may not depend on the order the pairing code lists them in`() = runTest {
        val first = ocrm(listOf(gone, work)).syncNow()
        val firstSeen = seen.toList()
        seen.clear()
        val second = ocrm(listOf(work, gone)).syncNow()

        assertEquals(firstSeen.toSet(), seen.toSet(), "the same server and the same fault, in another order")
        assertEquals(first.error, second.error)
        assertEquals(first.missingBooks, second.missingBooks)
    }

    @Test
    fun `the screen is told which book is missing`() = runTest {
        val state = ocrm(listOf(gone, work)).syncNow()

        assertEquals(listOf(gone), state.missingBooks, "`that address book` names nothing when two are paired")
    }

    @Test
    fun `every missing book is named, not just the first`() = runTest {
        val state = ocrm(listOf(gone, work, alsoGone)).syncNow()

        assertEquals(listOf(gone, alsoGone), state.missingBooks)
        assertTrue(asked(work), "the one book that is there still syncs")
    }

    @Test
    fun `a revoked token is what gets said, not which book was missing on the way there`() = runTest {
        val state = ocrm(listOf(gone, work), unauthorized = true).syncNow()

        assertEquals("unauthorized", state.error, "the thing to do about it is not to go and look at a book")
        assertEquals(listOf(gone), state.missingBooks, "still known, in case the screen wants it")
    }

    @Test
    fun `nothing filed under the missing book is touched`() = runTest {
        val o = ocrm(listOf(gone, work))
        store.upsertContact(StoredContact("${gone}ada.vcf", gone, "\"e1\"", VCard.create("uid-ada", "Ada Lovelace").write()))
        store.upsertContact(
            StoredContact("${gone}byron.vcf", gone, null, VCard.create("uid-byron", "Lord Byron").write(), dirty = true, isNew = true),
        )

        o.syncNow()

        val rows = store.contacts(gone)
        assertEquals(2, rows.size, "a book that is not on the server is not a book to empty")
        assertTrue(rows.any { it.dirty }, "and what was waiting to be sent is still waiting")
        assertFalse(rows.any { it.deleted })
    }

    @Test
    fun `a book that is not there is not recorded as having synced`() = runTest {
        ocrm(listOf(gone, work)).syncNow()

        assertEquals(null, store.lastSync(gone), "there was nothing there to have synced with")
    }
}
