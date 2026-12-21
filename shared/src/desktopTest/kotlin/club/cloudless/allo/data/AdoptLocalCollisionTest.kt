package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.PendingOp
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
 * Moving the phone's own book into an account when a card cannot go (#132).
 *
 * `moveLocalContacts` is an `UPDATE OR IGNORE`, so a card whose key the
 * account already holds stays where it is. The rows used to leave anyway,
 * which left a sheet on the phone with a person on it and nothing written
 * about them - and a dialog telling somebody to merge by hand, which this app
 * has no way of doing. What stays, stays whole.
 */
class AdoptLocalCollisionTest {
    private val account = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private class Phone(book: String) {
        val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        val store = SqlStore(db)
        val o = Ocrm(
            db,
            Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(book), null))),
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            allowHttp = true,
        )
    }

    /**
     * Ada is in the account already and on the phone under the same uid - a
     * restored backup, or this phone having uploaded her from another device.
     * Bea is only on the phone. Both have rows written offline.
     */
    private fun collided(): Phone {
        val p = Phone(account)
        p.store.upsertContact(StoredContact("${account}uid-ada.vcf", account, "\"e1\"", VCard.create("uid-ada", "Ada Lovelace").write()))
        p.store.upsertContact(StoredContact("${LocalBook.ID}uid-ada.vcf", LocalBook.ID, null, VCard.create("uid-ada", "Ada local").write(), dirty = true, isNew = true))
        p.store.upsertContact(StoredContact("${LocalBook.ID}uid-bea.vcf", LocalBook.ID, null, VCard.create("uid-bea", "Bea Solo").write(), dirty = true, isNew = true))
        p.o.selectBook(LocalBook.ID)
        p.o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "Nota sin cuenta"))
        p.o.add(Kind.TASK, "uid-ada", jsonObj("title" to "Tarea sin cuenta"))
        p.o.add(Kind.NOTE, "uid-bea", jsonObj("title" to "Nota de Bea"))
        return p
    }

    @Test
    fun `the card that stays keeps its rows`() {
        val p = collided()

        p.o.adoptLocal(account)
        p.o.selectBook(LocalBook.ID)

        assertEquals(
            listOf(Kind.NOTE, Kind.TASK),
            p.o.itemsOf("uid-ada").map { it.kind }.sortedBy { it.wire },
            "her sheet on the phone still holds what was written about her",
        )
    }

    @Test
    fun `and the card that moved takes its own`() {
        val p = collided()

        p.o.adoptLocal(account)

        assertEquals(account, p.o.book.value, "the account's book is opened")
        assertEquals(listOf(Kind.NOTE), p.o.itemsOf("uid-bea").map { it.kind })
    }

    @Test
    fun `the counts are what happened, not what was asked for`() {
        val p = collided()

        val a = p.o.adoptLocal(account)

        assertEquals(1, a.contacts, "Bea moved")
        assertEquals(1, a.skipped, "Ada did not")
        assertEquals(1, a.items, "one row moved: Bea's. Ada's two stayed with her")
    }

    @Test
    fun `nothing of hers is queued towards an account she is not in`() {
        val p = collided()

        p.o.adoptLocal(account)

        val rows = p.o.allItemsEverywhere().associateBy { it.localId }
        val creates = p.store.pendingOps().filterIsInstance<PendingOp.Create>()
        assertEquals(3, creates.size, "one per row written offline")
        assertTrue(
            creates.all { op -> rows[op.localId]?.book == op.book },
            "every upload is filed in the book its row is in: " +
                creates.map { it.book to rows[it.localId]?.book },
        )
        assertEquals(
            2,
            creates.count { it.book == LocalBook.ID },
            "Ada's two stayed on the phone, not queued towards an account she is not in",
        )
    }

    @Test
    fun `the phone's book is still there, holding exactly what could not go`() {
        val p = collided()

        p.o.adoptLocal(account)
        p.o.selectBook(LocalBook.ID)

        assertEquals(listOf("Ada local"), p.o.contactList().map { it.name })
        assertEquals(1L to 2L, p.o.localCounts().let { it.first to it.second }, "one card, two rows")
    }

    @Test
    fun `with nothing in the way everything goes, book state and all`() {
        val p = Phone(account)
        p.store.upsertContact(StoredContact("${LocalBook.ID}uid-bea.vcf", LocalBook.ID, null, VCard.create("uid-bea", "Bea Solo").write(), dirty = true, isNew = true))
        p.o.selectBook(LocalBook.ID)
        p.o.add(Kind.NOTE, "uid-bea", jsonObj("title" to "Nota de Bea"))
        p.o.add(Kind.JOURNAL_ENTRY, null, jsonObj("text" to "Algo del libro, de nadie"))

        val a = p.o.adoptLocal(account)

        assertEquals(1, a.contacts)
        assertEquals(0, a.skipped)
        assertEquals(2, a.items, "the row about nobody belongs to the book, so it goes with it")
        assertEquals(emptyList(), p.store.contacts(LocalBook.ID))
        assertEquals(0L to 0L, p.o.localCounts().let { it.first to it.second })
    }

    @Test
    fun `a row about nobody still goes even when somebody stays`() {
        // It belongs to the book, not to a person, so there is nobody for it
        // to stay with.
        val p = collided()
        p.o.selectBook(LocalBook.ID)
        p.o.add(Kind.JOURNAL_ENTRY, null, jsonObj("text" to "Un dia sin nadie"))

        p.o.adoptLocal(account)

        assertEquals(
            listOf("Un dia sin nadie"),
            p.o.allItemsEverywhere().filter { it.contact == null && it.book == account }.mapNotNull { it.data.string("text") },
        )
    }

    @Test
    fun `moving again moves nothing and loses nothing`() {
        // The offer stays on screen while there is anything in the phone's
        // book, and pressing it a second time is the same collision again.
        val p = collided()
        p.o.adoptLocal(account)

        val again = p.o.adoptLocal(account)

        assertEquals(0, again.contacts)
        assertEquals(0, again.items)
        assertEquals(1, again.skipped)
        p.o.selectBook(LocalBook.ID)
        assertEquals(
            listOf(Kind.NOTE, Kind.TASK),
            p.o.itemsOf("uid-ada").map { it.kind }.sortedBy { it.wire },
            "still hers, still there",
        )
    }

    @Test
    fun `her rows are readable from the account's copy of her as well`() {
        // Same uid means the same person, so the account's Ada shows what is
        // filed under that uid in her own book. Nothing is hidden by staying.
        val p = collided()

        p.o.adoptLocal(account)

        assertEquals("Ada Lovelace", p.o.nameAnywhere("uid-ada"))
        assertEquals(2, p.o.allItemsEverywhere().count { it.contact == "uid-ada" }, "two rows, wherever they are read from")
    }
}
