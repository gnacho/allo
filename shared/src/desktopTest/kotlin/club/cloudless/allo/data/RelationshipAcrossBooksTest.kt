package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Relationships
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
 * A relationship whose two ends live in different books (#133).
 *
 * The row is one row about two people, and which book it sits in is not
 * something either of them chose: an account with two address books, a
 * relationship made in opencloud-contacts that crosses them, or a card that
 * stayed in the phone's own book while its rows left for the account. Read
 * from the open book only, it appeared on one sheet and nowhere else - so the
 * sheet that could have fixed it said there was nothing to fix.
 */
class RelationshipAcrossBooksTest {
    private val account = "/carddav/u/mine/"
    private val other = "/carddav/u/other/"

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
            Secret(books.takeIf { it.isNotEmpty() }?.let { ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", it.toList(), null)) }),
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            allowHttp = true,
        )

        fun card(book: String, uid: String, name: String) {
            store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", VCard.create(uid, name).write()))
        }
    }

    /** Ada in the account, Bea in the phone's own book, one `friend` row filed under Ada. */
    private fun crossed(): Phone {
        val p = Phone(account)
        p.card(account, "uid-ada", "Ada Lovelace")
        p.card(LocalBook.ID, "uid-bea", "Bea Solo")
        p.o.selectBook(account)
        p.o.add(Kind.RELATIONSHIP, "uid-ada", jsonObj("type" to "friend", "other" to "uid-bea"))
        return p
    }

    @Test
    fun `the other end's sheet shows the relationship too`() {
        val p = crossed()

        p.o.selectBook(LocalBook.ID)

        assertEquals(
            listOf("uid-ada" to "friend"),
            p.o.relationshipsAbout("uid-bea").map { it.other to it.type },
            "one row, two people, both sheets",
        )
    }

    @Test
    fun `and it is in her rows, turned round`() {
        val p = crossed()

        p.o.selectBook(LocalBook.ID)
        val rows = p.o.itemsOf("uid-bea")

        assertEquals(listOf(Kind.RELATIONSHIP), rows.map { it.kind })
        assertEquals("uid-bea", rows.single().contact, "read from her side")
        assertEquals("uid-ada", rows.single().data.string("other"))
    }

    @Test
    fun `the end it is filed under still sees it once and only once`() {
        val p = crossed()

        p.o.selectBook(account)

        assertEquals(1, p.o.itemsOf("uid-ada").count { it.kind == Kind.RELATIONSHIP }, "not twice")
        assertEquals(listOf("uid-bea" to "friend"), p.o.relationshipsAbout("uid-ada").map { it.other to it.type })
    }

    @Test
    fun `a row filed in a book that is not open is still hers`() {
        // The shape #132 leaves behind: her card in one book, her own
        // relationship row in another.
        val p = Phone(account)
        p.card(LocalBook.ID, "uid-ada", "Ada Lovelace")
        p.card(account, "uid-bea", "Bea Solo")
        p.o.selectBook(account)
        p.o.add(Kind.RELATIONSHIP, "uid-ada", jsonObj("type" to "friend", "other" to "uid-bea"))

        p.o.selectBook(LocalBook.ID)

        assertEquals(1, p.o.itemsOf("uid-ada").count { it.kind == Kind.RELATIONSHIP }, "her sheet holds her row")
        assertEquals("uid-ada", p.o.itemsOf("uid-ada").single().contact)
    }

    @Test
    fun `the name is there to be read, in whichever book they are`() {
        // What the screen builds `nameOf` from. `Somebody not in this address
        // book` about somebody one book along was an answer the app had.
        val p = crossed()

        p.o.selectBook(account)

        assertEquals(
            listOf("Ada Lovelace", "Bea Solo"),
            p.o.peopleEverywhere().map { it.name }.sorted(),
        )
        assertTrue("uid-bea" in p.o.peopleEverywhere().map { it.uid })
    }

    @Test
    fun `the duplicate rule sees the row it is checking against`() {
        // Recording the inverse of something the server already holds comes
        // back a 400 and the create is dropped, so a check that cannot see the
        // row is typing that disappears a sync later.
        val p = crossed()

        p.o.selectBook(LocalBook.ID)
        val existing = p.o.relationshipsAbout("uid-bea")

        assertEquals(
            Relationships.Problem.DUPLICATE,
            Relationships.check(
                type = Relationships.inverseOf("friend"),
                other = "uid-ada",
                otherName = null,
                contact = "uid-bea",
                existing = existing,
            ),
            "the pair is already recorded, whichever book holds it: $existing",
        )
    }

    @Test
    fun `two books of the same account are both read`() {
        // Nothing here is about the phone's own book in particular: an account
        // with two address books crosses them the same way.
        val p = Phone(account, other)
        p.card(account, "uid-ada", "Ada Lovelace")
        p.card(other, "uid-bea", "Bea Solo")
        p.o.selectBook(account)
        p.o.add(Kind.RELATIONSHIP, "uid-ada", jsonObj("type" to "friend", "other" to "uid-bea"))

        p.o.selectBook(other)

        assertEquals(listOf("uid-ada" to "friend"), p.o.relationshipsAbout("uid-bea").map { it.other to it.type })
    }

    @Test
    fun `a relationship pointing at nobody is still nobody's`() {
        // The orphan rule is not loosened by reading more books: a uid no card
        // holds stays off every sheet.
        val p = Phone(account)
        p.card(account, "uid-ada", "Ada Lovelace")
        // Somebody has to be left alive: with nothing in the address book at
        // all, `Orphans` refuses to call anything an orphan on purpose, so an
        // address book that failed to read cannot cascade into offering to
        // delete everything stored against it.
        p.card(LocalBook.ID, "uid-bea", "Bea Solo")
        p.o.selectBook(account)
        p.o.add(Kind.RELATIONSHIP, "uid-ada", jsonObj("type" to "friend", "other" to "uid-nobody"))
        p.store.removeContact("${account}uid-ada.vcf")

        p.o.selectBook(LocalBook.ID)

        assertEquals(emptyList(), p.o.relationshipsAbout("uid-nobody"), "nobody's row, nobody's sheet")
        assertEquals(emptyList(), p.o.itemsOf("uid-nobody"))
    }

    @Test
    fun `the diary stays one book's, on purpose`() {
        // Not everything widens: a journal entry belongs to the book it was
        // written in, which is why Kind.JOURNAL_ENTRY is bookScoped.
        val p = crossed()
        p.o.selectBook(account)
        p.o.add(Kind.JOURNAL_ENTRY, null, jsonObj("text" to "Un dia", "mentions" to listOf("uid-ada")))

        p.o.selectBook(LocalBook.ID)

        assertEquals(
            emptyList(),
            p.o.itemsOf("uid-ada").filter { it.kind == Kind.JOURNAL_ENTRY },
            "the diary of one book is not read from another",
        )
    }
}
