package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A person waiting to be sent is counted as waiting (#180).
 *
 * Measured on a device first: a person added with the server down, and the
 * home screen reading `Offline · 0 changes pending` next to a sentence
 * promising that changes are saved and sent once the signal is back. The
 * database said `dirty = 1, etag = NULL` and `pending_op` was empty, which is
 * the whole of it - a person does not travel as an op, so the op queue could
 * not see her.
 *
 * The rule itself is not new: #112 drew it for notes, and said the per-row
 * label and the total have to agree about what waiting means. These are the
 * same questions asked about people.
 */
class UnsentPeopleCountedTest {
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
    fun `a person who has never been sent is waiting`() {
        val o = ocrm(ConnectionCode.encode(connection))
        o.newContact("Ada")

        val row = store.contacts(book).single()
        assertEquals(true, row.dirty, "written here, not yet there")
        assertEquals(null, row.etag)
        assertEquals(0L, store.pendingCount(), "no op carries a person, which is why the old counter said nothing")
        assertEquals(1L, store.waitingToSendCount())
    }

    @Test
    fun `a person in the phone's own book is not waiting for anything`() {
        val o = ocrm(null)
        o.useWithoutAccount()
        o.newContact("Marta")

        assertEquals(LocalBook.ID, store.contacts(LocalBook.ID).single().book)
        assertEquals(0L, store.waitingToSendCount(), "this book is never sent anywhere")
    }

    @Test
    fun `a person the server already has is not waiting`() {
        val o = ocrm(ConnectionCode.encode(connection))
        o.newContact("Ada")
        store.upsertContact(store.contacts(book).single().copy(etag = "\"v1\"", dirty = false, isNew = false))

        assertEquals("Ada", VCard.parse(store.contacts(book).single().vcard).first("FN")?.value, "the same person")
        assertEquals(0L, store.waitingToSendCount(), "sent, so waiting for nothing")
    }

    @Test
    fun `a person edited after being sent is waiting again`() {
        val o = ocrm(ConnectionCode.encode(connection))
        o.newContact("Ada")
        val sent = store.contacts(book).single().copy(etag = "\"v1\"", dirty = false, isNew = false)
        store.upsertContact(sent)
        assertEquals(0L, store.waitingToSendCount())

        store.upsertContact(sent.copy(dirty = true))
        assertEquals(1L, store.waitingToSendCount(), "an edit is as unsent as a creation")
    }

    @Test
    fun `a deletion that still has to reach the server is waiting`() {
        val o = ocrm(ConnectionCode.encode(connection))
        o.newContact("Ada")
        val sent = store.contacts(book).single().copy(etag = "\"v1\"", dirty = false, isNew = false)
        store.upsertContact(sent)

        store.upsertContact(sent.copy(deleted = true))
        assertEquals(
            1L, store.waitingToSendCount(),
            "the worst one to say nothing about: somebody believes they deleted her there",
        )
    }

    @Test
    fun `a deletion of somebody who was never uploaded is waiting for nobody`() {
        val o = ocrm(ConnectionCode.encode(connection))
        o.newContact("Ada")

        store.upsertContact(store.contacts(book).single().copy(deleted = true))
        assertEquals(
            0L, store.waitingToSendCount(),
            "push drops this row without asking the server anything, so nothing is pending",
        )
    }

    @Test
    fun `people and queued ops are counted together`() {
        val o = ocrm(ConnectionCode.encode(connection))
        val person = o.newContact("Ada")
        store.upsertContact(store.contacts(book).single().copy(etag = "\"v1\"", dirty = false, isNew = false))
        o.add(Kind.NOTE, VCard.parse(person.vcard).uid, jsonObj("title" to "Called her"))
        assertEquals(1L, store.waitingToSendCount(), "the note alone")

        o.newContact("Byron")
        assertEquals(2L, store.waitingToSendCount(), "a note and a person, not one or the other")
    }

    @Test
    fun `the number the screens read says it too`() {
        // The store answering is not the same as the screen being told. Both
        // places the home screen's number can come from are asked here: the
        // one built when the app opens with a database that already has an
        // unsent person in it, and the one refreshed after something changes.
        val o = ocrm(ConnectionCode.encode(connection))
        assertEquals(0L, o.sync.value.pending, "nothing yet")

        o.newContact("Ada")
        assertEquals(1L, o.sync.value.pending, "refreshed when something changed")

        assertEquals(
            1L, ocrm(ConnectionCode.encode(connection)).sync.value.pending,
            "and read from the database when the app opens on it",
        )
    }

    @Test
    fun `a person in a book nobody is paired with still counts as waiting`() {
        // Not the local book and not this connection's book either: the rows
        // of an account that was disconnected. They are still addressed to a
        // server, so they are still waiting - the counter asks what the row
        // is, not which pairing is current.
        val o = ocrm(ConnectionCode.encode(connection))
        o.newContact("Ada")
        store.upsertContact(
            StoredContact(
                href = "/carddav/u/old/byron.vcf",
                book = "/carddav/u/old/",
                etag = null,
                vcard = VCard.create("uid-byron", "Byron").write(),
                dirty = true,
                isNew = true,
            ),
        )

        assertEquals(2L, store.waitingToSendCount())
    }
}
