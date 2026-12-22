package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.PendingOp
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Moving the phone's book into an account sends the rows it brings (#170).
 *
 * A card is made new to the server by a mark on the row, which
 * `moveLocalContacts` writes on the way through. A row has no such mark: what
 * makes a row new to a server is an entry in the outbox. Measured before this,
 * with two rows kept by #168 and then an account connected again:
 *
 *     kept ops    = []
 *     adoption    = Adoption(contacts=1, items=2, skipped=0)
 *     after items = [… remote=null rej=true, … remote=null rej=false]
 *     after ops   = []            <- nothing would ever send them
 *     after cards = [/carddav/u/work/….vcf new=true dirty=true]
 *
 * The rows were on the phone, in the backup and in the readable file, and were
 * never going to be on the server.
 */
class MovedRowsAreSentTest {
    private val work = "/carddav/u/work/"

    private fun store(): SqlStore {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        return SqlStore(OcrmDatabase(driver))
    }

    private fun SqlStore.putContact(book: String, uid: String, name: String) =
        upsertContact(StoredContact(book + uid + ".vcf", book, "etag-of-$uid", VCard.create(uid, name).write()))

    /** A row nobody has queued: what a refusal or a disconnect leaves behind. */
    private fun SqlStore.putOrphan(book: String, localId: String, title: String, rejected: Boolean = false) =
        upsertItem(
            Item(
                localId, null, Kind.NOTE, book, null, jsonObj("title" to title), 0,
                rejectedAt = if (rejected) 1_700_000_000 else null,
                rejectedStatus = if (rejected) 400 else null,
                rejectedReason = if (rejected) "el servidor dijo que no" else null,
            ),
        )

    private fun SqlStore.opsFor(localId: String) = pendingOps().filter { it.localId == localId }

    @Test
    fun `a row the server refused is queued for the account it moves into`() {
        val store = store()
        store.putOrphan(LocalBook.ID, "n-refused", "rechazada", rejected = true)

        store.adoptLocalInto(LocalBook.ID, work)

        val op = store.opsFor("n-refused").single()
        assertTrue(op is PendingOp.Create, "una fila que el servidor no tiene se envia como create")
        assertEquals(work, (op as PendingOp.Create).book, "hacia el libro al que acaba de llegar")
    }

    @Test
    fun `the refusal is not carried over to a server that has not answered`() {
        // The sheet would otherwise go on saying "refused by the server" about a
        // row now queued for a different one, which has said nothing yet.
        val store = store()
        store.putOrphan(LocalBook.ID, "n-refused", "rechazada", rejected = true)

        store.adoptLocalInto(LocalBook.ID, work)

        assertFalse(assertNotNull(store.item("n-refused")).rejected)
        assertEquals(emptyList(), store.rejectedItems().map { it.localId })
    }

    @Test
    fun `a row kept when an account was disconnected is queued for the next one`() {
        // The whole point of #168 keeping it, end to end: kept with no queue of
        // its own, then an account connected again and the book moved into it.
        val store = store()
        store.putOrphan(work, "n-queued", "en la cola")
        store.enqueue(PendingOp.Create(1, "n-queued", Kind.NOTE, work, null, jsonObj("title" to "en la cola")))
        store.wipe()
        assertEquals(LocalBook.ID, assertNotNull(store.item("n-queued")).book, "#168 la conserva")
        assertEquals(emptyList(), store.pendingOps().map { it.localId }, "y su cola se fue con la cuenta")

        store.adoptLocalInto(LocalBook.ID, work)

        assertEquals(1, store.opsFor("n-queued").size)
    }

    @Test
    fun `a row that already had an operation is not sent twice`() {
        // The ordinary case, which worked and has to keep working: a row written
        // in the phone's own book while nothing was connected is queued when it
        // is written, and `moveLocalOps` points that op at the new book.
        val store = store()
        store.putOrphan(LocalBook.ID, "n-own", "escrita en modo local")
        store.enqueue(PendingOp.Create(1, "n-own", Kind.NOTE, LocalBook.ID, null, jsonObj("title" to "escrita en modo local")))

        store.adoptLocalInto(LocalBook.ID, work)

        assertEquals(1, store.opsFor("n-own").size, "una sola, no la suya mas otra")
    }

    @Test
    fun `a row the account already has is not sent again`() {
        val store = store()
        store.upsertItem(Item("n-theirs", "42", Kind.NOTE, LocalBook.ID, null, jsonObj("title" to "ya la tienen"), 0))

        store.adoptLocalInto(LocalBook.ID, work)

        assertEquals(emptyList(), store.opsFor("n-theirs"))
    }

    @Test
    fun `a row already in the account's book is left alone`() {
        // Only the rows this move brings in. A create refused in the account's
        // own book was refused by *this* server, and sending it again unasked
        // would be arguing with an answer.
        val store = store()
        store.putOrphan(work, "n-theirs-refused", "rechazada alli", rejected = true)
        store.putOrphan(LocalBook.ID, "n-mine", "mia")

        store.adoptLocalInto(LocalBook.ID, work)

        assertEquals(emptyList(), store.opsFor("n-theirs-refused"), "nadie pidio reenviarla")
        assertTrue(assertNotNull(store.item("n-theirs-refused")).rejected, "y sigue diciendo lo que paso")
        assertEquals(1, store.opsFor("n-mine").size)
    }

    @Test
    fun `a row that could not move is not queued for a book it is not in`() {
        // A uid collision keeps a person in the phone's book, and their rows stay
        // with them (#132). Queueing a create would send them to a book they are
        // not in.
        val store = store()
        store.putContact(work, "uid-ada", "Ada Lovelace")
        store.putContact(LocalBook.ID, "uid-ada", "Ada, la de aqui")
        store.upsertItem(Item("n-stays", null, Kind.NOTE, LocalBook.ID, "uid-ada", jsonObj("title" to "se queda"), 0))

        val moved = store.adoptLocalInto(LocalBook.ID, work)

        assertEquals(1, moved.skipped, "la escena exige una colision")
        assertEquals(LocalBook.ID, assertNotNull(store.item("n-stays")).book)
        assertEquals(emptyList(), store.opsFor("n-stays"))
    }

    @Test
    fun `two rows get two operations, not one id twice`() {
        val store = store()
        store.putOrphan(LocalBook.ID, "n-one", "una")
        store.putOrphan(LocalBook.ID, "n-two", "otra")

        store.adoptLocalInto(LocalBook.ID, work)

        val ops = store.pendingOps()
        assertEquals(2, ops.size)
        assertEquals(2, ops.map { it.opId }.distinct().size, "dos ops distintas, no una pisando a la otra")
    }
}
