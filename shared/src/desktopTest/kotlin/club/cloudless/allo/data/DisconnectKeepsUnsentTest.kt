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
import kotlin.test.assertTrue

/**
 * Disconnecting an account keeps what the server never had (#168).
 *
 * The dialog says *"The token and this phone's copy of the account will be
 * deleted. What you wrote in this phone's own book stays."* Measured before
 * this: a person created here and not yet sent, a row the server refused with
 * a 400, and a row still queued were all deleted, and the dialog offered to
 * lose one of them -
 *
 *     pendingCount = 1   (what the dialog counted)
 *     rejected     = 1   (not counted)
 *     new contact  = isNew=true dirty=true   (not counted either)
 *     after        = contacts [] items [] backup (0, 0) export (0, 0)
 *
 * None of the three is a copy of the account. They are what somebody wrote
 * while it could not be reached, so they stay, in the book the sentence above
 * already promises to keep.
 */
class DisconnectKeepsUnsentTest {
    private val work = "/carddav/u/work/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(work), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    /** A card that came down from the server: it has an etag and is not new. */
    private fun fromServer(uid: String, name: String) = store.upsertContact(
        StoredContact("$work$uid.vcf", work, "etag-1", VCard.create(uid, name).write()),
    )

    private fun rowsNow() = db.ocrmQueries.booksWithRows().executeAsList()
        .flatMap { b -> db.ocrmQueries.itemsOfBook(b).executeAsList() }

    /** What a 4xx leaves behind: the op goes, the row stays, marked (#138). */
    private fun refuse(localId: String) {
        db.ocrmQueries.markItemRejected(1_700_000_000, 400, "el servidor dijo que no", null, localId)
        store.pendingOps().filter { it.localId == localId }.forEach { store.removeOp(it.opId) }
    }

    @Test
    fun `a person created here and never sent is still here afterwards`() {
        val made = o.newContact("Vera Rubin")
        assertTrue(made.isNew, "la escena exige una tarjeta nunca aceptada")

        o.disconnect()

        val left = db.ocrmQueries.allContacts().executeAsList()
        assertEquals(listOf("Vera Rubin"), left.map { it.name })
        assertEquals(listOf(LocalBook.ID), left.map { it.book }, "tiene que acabar en el libro del telefono")
    }

    @Test
    fun `a row the server refused is still here afterwards`() {
        fromServer("uid-ada", "Ada Lovelace")
        o.selectBook(work)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota que el servidor rechazo", "body" to ""))
        refuse(rowsNow().single().local_id)

        o.disconnect()

        assertEquals(1, rowsNow().size, "la unica copia que existia era esta")
        assertEquals(LocalBook.ID, rowsNow().single().book)
    }

    @Test
    fun `a row still queued is still here afterwards`() {
        fromServer("uid-ada", "Ada Lovelace")
        o.selectBook(work)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota todavia en la cola", "body" to ""))

        o.disconnect()

        assertEquals(LocalBook.ID, rowsNow().single().book)
    }

    @Test
    fun `the account's own cards and rows still go`() {
        // The other half of the promise, which has to keep being true: this is
        // a copy of what is on the server, and somebody asked for it to go.
        fromServer("uid-ada", "Ada Lovelace")
        o.selectBook(work)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota que el servidor ya tiene", "body" to ""))
        store.upsertItem(store.items(work).single().copy(remoteId = "42", etag = "etag-1"))

        o.disconnect()

        assertEquals(emptyList(), db.ocrmQueries.allContacts().executeAsList().map { it.name })
        assertEquals(emptyList(), rowsNow().map { it.local_id })
    }

    @Test
    fun `a card created and deleted here does not come back`() {
        // A tombstone of something the server never had is nothing to keep:
        // somebody made it and then changed their mind.
        store.upsertContact(
            StoredContact("${work}uid-ghost.vcf", work, null, VCard.create("uid-ghost", "Fantasma").write(), isNew = true, deleted = true),
        )

        o.disconnect()

        // Asked of the table without the usual `deleted = 0`, because a
        // tombstone moved into the phone's book would be invisible to every
        // other query and would come back the next time that book is moved into
        // an account.
        assertEquals(
            emptyList(),
            db.ocrmQueries.contactsInBook(LocalBook.ID).executeAsList().map { it.href },
        )
    }

    @Test
    fun `the dialog counts what is lost, not what is queued`() {
        // Three things that stay and one that does not, so a count of the queue
        // would say four, and the honest answer is one.
        fromServer("uid-ada", "Ada Lovelace")
        o.selectBook(work)
        o.newContact("Vera Rubin")
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "en la cola", "body" to ""))
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "rechazada", "body" to ""))
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "nunca enviada", "body" to ""))
        refuse(rowsNow().first { it.data_.contains("rechazada") }.local_id)
        val sent = store.items(work).first { it.data.toString().contains("en la cola") }
        store.upsertItem(sent.copy(remoteId = "42", etag = "etag-1"))
        o.edit(sent.localId, jsonObj("title" to "en la cola, editada", "body" to ""))

        // Two operations are queued - the create of the row nobody has taken
        // yet and the change to the one the server has - and only the second is
        // going anywhere.
        assertEquals(2, store.pendingCount(), "la escena exige dos en la cola")
        assertEquals(1, o.unsentLostOnDisconnect(), "solo el cambio sobre una fila que el servidor ya tiene")
    }

    @Test
    fun `a card edited or deleted here and not sent is counted`() {
        fromServer("uid-ada", "Ada Lovelace")
        fromServer("uid-vera", "Vera Rubin")
        fromServer("uid-lise", "Lise Meitner")
        o.editContact("${work}uid-ada.vcf") { it.set("NOTE", "edited here") }
        o.deleteContact("${work}uid-vera.vcf")

        assertEquals(2, o.unsentLostOnDisconnect())
    }

    @Test
    fun `a card the server never had is not counted, deleted or not`() {
        // Alive it stays in the phone's book, and deleted it is nothing to lose.
        o.newContact("Vera Rubin")
        o.deleteContact(o.newContact("Lise Meitner").href)

        assertEquals(0, o.unsentLostOnDisconnect())
    }

    @Test
    fun `what stays is in the backup and in the readable file afterwards`() {
        // The point of keeping it: it has to be reachable, not just present.
        o.newContact("Vera Rubin")
        o.selectBook(work)

        o.disconnect()

        assertEquals(1, o.backup().contacts.size)
        assertEquals(listOf("Vera Rubin"), o.everything().first.map { it.name })
    }
}
