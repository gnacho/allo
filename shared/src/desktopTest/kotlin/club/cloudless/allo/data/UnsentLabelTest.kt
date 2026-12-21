package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Which rows are waiting to be sent, and so wear the "not synced" label (#112).
 *
 * The point of asserting it here, against real SQLite, is that the label and
 * the counter on the sync screen have to agree: both answer "is this row
 * waiting", one per row and one as a total, and before this they did not.
 * A row in the phone's own book was counted by neither and labelled by one.
 */
class UnsentLabelTest {
    private val book = "/carddav/u/contacts/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(book), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)

    private fun ocrm(secret: String?) = Ocrm(
        db,
        Secret(secret),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    @Test
    fun `a note in the phone's own book is never waiting for anything`() {
        val o = ocrm(null)
        o.useWithoutAccount()
        val person = o.newContact("Marta")
        o.add(Kind.NOTE, VCard.parse(person.vcard).uid, jsonObj("title" to "Cafe sin red"))

        val note = store.items(LocalBook.ID).single()
        assertEquals(LocalBook.ID, note.book)
        assertFalse(note.waitingToSend, "this book is never sent anywhere, so nothing in it is late")
        assertEquals(0L, store.pendingCount(), "which is what the counter has always said")
    }

    @Test
    fun `a note in an account's book is waiting until the server has it`() {
        val o = ocrm(ConnectionCode.encode(connection))
        val person = o.newContact("Ada")
        o.add(Kind.NOTE, VCard.parse(person.vcard).uid, jsonObj("title" to "Called her"))

        val note = store.items(book).single()
        assertTrue(note.waitingToSend, "written here, not yet there")
        assertEquals(1L, store.pendingCount())

        store.upsertItem(note.copy(remoteId = "17"))
        assertFalse(store.items(book).single().waitingToSend, "the server has it now")
    }

    @Test
    fun `moving a note to an account makes it late, and the counter agrees`() {
        // The adoption offered on the settings screen. The same row, the same
        // null remote id, and the answer changes because the book did - which
        // is the whole of the rule.
        val o = ocrm(ConnectionCode.encode(connection))
        o.useWithoutAccount()
        val person = o.newContact("Marta")
        o.add(Kind.NOTE, VCard.parse(person.vcard).uid, jsonObj("title" to "Cafe sin red"))
        assertFalse(store.items(LocalBook.ID).single().waitingToSend)
        assertEquals(0L, store.pendingCount())

        o.adoptLocal(book)

        val note = store.items(book).single()
        assertEquals(null, note.remoteId, "nothing was uploaded by the move itself")
        assertTrue(note.waitingToSend)
        assertEquals(1L, store.pendingCount())
    }
}
