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
 * Deleting somebody who is the far end of a relationship (#146).
 *
 * Against real SQLite rather than the in-memory fake, because what is asserted
 * is which rows the queries reach: the relationship is filed under the other
 * person, in whichever book it happens to sit, so neither
 * `itemsOfContact(book, uid)` nor a read of the open book finds it.
 *
 * A relationship is read from both ends - that was #133 - and this is the way
 * out saying the same thing: a row about two people is left over when either of
 * them goes.
 */
class DeleteFarEndTest {
    private val account = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private class Phone(vararg books: String) {
        val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        val store = SqlStore(db)
        val o = Ocrm(
            db,
            Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", books.toList(), null))),
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            allowHttp = true,
        )

        fun card(book: String, uid: String, name: String) {
            store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", VCard.create(uid, name).write()))
        }

        /** Everything on the server already, so what is queued next is only
         *  what the deletion did. */
        fun settle() {
            store.pendingOps().forEach { store.removeOp(it.opId) }
            o.books().forEach { b ->
                store.items(b).forEach { store.upsertItem(it.copy(remoteId = "r-${it.localId}", etag = "\"e\"")) }
            }
        }
    }

    /** Ada and Byron in one book, one `father` row filed under Byron. */
    private fun oneBook(): Phone {
        val p = Phone(account)
        p.card(account, "uid-ada", "Ada Lovelace")
        p.card(account, "uid-byron", "Byron Lovelace")
        p.o.selectBook(account)
        p.o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "cafe con Ada", "body" to ""))
        p.o.add(Kind.RELATIONSHIP, "uid-byron", jsonObj("type" to "father", "other" to "uid-ada"))
        p.settle()
        return p
    }

    @Test
    fun `deleting a person takes the relationship that pointed at them`() {
        val p = oneBook()

        p.o.deleteContact(account + "uid-ada.vcf")

        assertEquals(emptyList(), p.store.items(account), "her note and the row about her, both gone")
        assertEquals(
            emptyList(),
            p.o.relationshipsAbout("uid-byron").map { it.other },
            "and his sheet has nothing left pointing at nobody",
        )
    }

    @Test
    fun `the server is told about the row it knows`() {
        val p = oneBook()

        p.o.deleteContact(account + "uid-ada.vcf")

        // Two rows were on the server: her note and the relationship. Both have
        // to be deleted there too, or the next pull brings the relationship
        // straight back and there is nobody left for it to be about.
        assertEquals(
            2,
            p.store.pendingOps().count { it is PendingOp.Delete },
            "one delete for each row: ${p.store.pendingOps()}",
        )
        assertTrue(
            p.store.pendingOps().any { it is PendingOp.Delete && it.kind == Kind.RELATIONSHIP },
            "including the relationship",
        )
    }

    @Test
    fun `it reaches a relationship filed in another book`() {
        // Her card in the account, him in the phone's own book, the row filed
        // under him there. Read from the account book alone it does not exist,
        // which is exactly the shape #133 was about.
        val p = Phone(account)
        p.card(account, "uid-ada", "Ada Lovelace")
        p.card(LocalBook.ID, "uid-byron", "Byron Lovelace")
        p.o.selectBook(LocalBook.ID)
        p.o.add(Kind.RELATIONSHIP, "uid-byron", jsonObj("type" to "father", "other" to "uid-ada"))
        p.settle()
        p.o.selectBook(account)

        p.o.deleteContact(account + "uid-ada.vcf")

        assertEquals(emptyList(), p.store.items(LocalBook.ID), "the other book's row went too")
    }

    @Test
    fun `a relationship between two other people is left alone`() {
        val p = oneBook()
        p.card(account, "uid-cole", "Cole Lovelace")
        p.o.add(Kind.RELATIONSHIP, "uid-byron", jsonObj("type" to "brother", "other" to "uid-cole"))
        p.settle()

        p.o.deleteContact(account + "uid-ada.vcf")

        assertEquals(
            listOf("uid-cole"),
            p.o.relationshipsAbout("uid-byron").map { it.other },
            "his brother is nothing to do with her",
        )
    }

    @Test
    fun `deleting both ends at once is not an error`() {
        val p = oneBook()

        // One action from where somebody is standing, and the second deletion
        // walks over rows the first already took.
        assertEquals(2, p.o.deleteContacts(listOf(account + "uid-ada.vcf", account + "uid-byron.vcf")))
        assertEquals(emptyList(), p.store.items(account))
        assertEquals(emptyList(), p.o.contactList().map { it.uid })
    }

    @Test
    fun `a card deleted somewhere else leaves the relationship to be offered`() {
        val p = oneBook()

        // The other road: her card goes in another client and the deletion
        // arrives by sync, so there is no tombstone and nothing of hers was
        // taken on the way.
        p.db.ocrmQueries.removeContact(account + "uid-ada.vcf")

        assertEquals(
            setOf(Kind.NOTE, Kind.RELATIONSHIP),
            p.o.orphansEverywhere().map { it.kind }.toSet(),
            "both are left over, and the review says so",
        )
        assertEquals(
            emptyList(),
            p.o.relationshipsAbout("uid-byron").map { it.other },
            "and neither reaches his sheet in the meantime",
        )
        assertEquals(
            emptyList(),
            p.o.itemsOf("uid-byron").map { it.kind },
            "the sheet itself, which reads its own rows separately",
        )
        assertEquals(
            emptyList(),
            p.o.itemsOfAnywhere("uid-byron").map { it.kind },
            "and the screen a ringing phone puts up, which reads them again",
        )

        p.o.removeOrphans()

        assertEquals(emptyList(), p.store.items(account))
        assertEquals(emptyList(), p.o.orphansEverywhere(), "nothing left to offer twice")
    }

    @Test
    fun `a relationship crossing two books is not offered as left over`() {
        // The guard on the rule above: both people are on this phone, in
        // different books. Judged against the open book alone she would look
        // gone, and the review would offer to delete a good row.
        val p = Phone(account)
        p.card(account, "uid-ada", "Ada Lovelace")
        p.card(LocalBook.ID, "uid-bea", "Bea Solo")
        p.o.selectBook(account)
        p.o.add(Kind.RELATIONSHIP, "uid-ada", jsonObj("type" to "friend", "other" to "uid-bea"))
        p.settle()

        assertEquals(emptyList(), p.o.orphansEverywhere(), "nobody is missing")
        assertEquals(emptyList(), p.o.orphans(), "not even asked about one book")
        assertEquals(listOf("uid-bea"), p.o.relationshipsAbout("uid-ada").map { it.other })
        assertEquals(1, p.o.itemsOfKind(Kind.RELATIONSHIP).size, "and the list of them in this book")
        assertEquals(
            listOf(Kind.RELATIONSHIP),
            p.o.itemsOf("uid-ada").map { it.kind },
            "and her own sheet, where the row is filed: #133 the other way round",
        )
        assertEquals(
            listOf(Kind.RELATIONSHIP),
            p.o.itemsOfAnywhere("uid-ada").map { it.kind },
            "and what a ringing phone would say about her",
        )
        p.o.selectBook(LocalBook.ID)
        assertEquals(listOf("uid-ada"), p.o.relationshipsAbout("uid-bea").map { it.other }, "and from her end")
    }
}
