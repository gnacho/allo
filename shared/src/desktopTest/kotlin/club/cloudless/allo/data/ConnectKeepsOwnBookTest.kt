package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Which book somebody is looking at after they connect an account (#111).
 *
 * Against real SQLite, because the answer depends on what the tables hold:
 * a fake store would answer whatever the test told it to, and the question
 * is exactly "is there anything in the phone's own book".
 *
 * Measured on a device before the fix, fresh install, "Use without an
 * account", one contact and one note, then a pairing code:
 *
 * ```
 * before: Contacts -> Marta Offline     Home -> 1 People, timeline with the note
 * after:  Contacts -> "No contacts yet" Home -> 0 People, "Nothing here yet"
 * table:  both rows still in local:default/, untouched
 * ```
 */
class ConnectKeepsOwnBookTest {
    private val book = "/carddav/u/contacts/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(book), null)

    private class Secret(private var value: String? = null) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })

    /** A server that answers the one PROPFIND `connect` makes before it keeps anything. */
    private fun ocrm() = Ocrm(
        db,
        Secret(),
        HttpClient(MockEngine { respond("<d:multistatus xmlns:d=\"DAV:\"/>", HttpStatusCode.MultiStatus) }),
        allowHttp = true,
    )

    private suspend fun connect(o: Ocrm) = o.connect(ConnectionCode.encode(connection))

    @Test
    fun `a phone with nothing of its own goes straight to the account`() = runTest {
        val o = ocrm()
        assertEquals(Ocrm.ConnectResult.Ok, connect(o))
        assertEquals(book, o.book.value, "nothing was written here, so there is nothing to stay for")
    }

    @Test
    fun `a phone with contacts of its own keeps showing them`() = runTest {
        val o = ocrm()
        o.useWithoutAccount()
        o.newContact("Marta Offline")

        assertEquals(Ocrm.ConnectResult.Ok, connect(o))

        assertEquals(LocalBook.ID, o.book.value)
        assertEquals(listOf("Marta Offline"), o.people().map { it.name }, "and she is still on the screen")
        assertEquals(listOf(LocalBook.ID, book), o.books(), "with the account's book one tap away")
    }

    @Test
    fun `a phone with only entries of its own keeps showing them too`() = runTest {
        // Notes without a contact of their own - a journal kept before pairing
        // is as much somebody's writing as a card is.
        val o = ocrm()
        o.useWithoutAccount()
        o.add(Kind.JOURNAL_ENTRY, null, jsonObj("title" to "First day"))

        assertEquals(Ocrm.ConnectResult.Ok, connect(o))

        assertEquals(LocalBook.ID, o.book.value)
        assertEquals(1, o.itemsOfKind(Kind.JOURNAL_ENTRY).size)
    }

    @Test
    fun `choosing to start without an account and writing nothing is not a reason to stay`() = runTest {
        // The local book exists - that is how "use without an account" is
        // remembered - but it is empty, so there is nothing to be taken away
        // from and the account is what was just asked for.
        val o = ocrm()
        o.useWithoutAccount()

        assertEquals(Ocrm.ConnectResult.Ok, connect(o))

        assertEquals(book, o.book.value)
    }

    @Test
    fun `a refused code changes nothing`() = runTest {
        val o = ocrm()
        o.useWithoutAccount()
        o.newContact("Marta Offline")

        val r = o.connect("not a code at all")

        assertEquals(true, r is Ocrm.ConnectResult.BadCode)
        assertEquals(LocalBook.ID, o.book.value)
    }
}
