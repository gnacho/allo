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
 * Being told which book somebody is in, rather than that the name was wrong
 * (#192).
 *
 * Measured on a device: five contacts over two books, `/carddav/u/work/` open,
 * `Nina Nueva` in `/carddav/u/family/`. Typing "Nina" answered "Try another
 * part of the name, a phone or an email." - about somebody the phone was
 * holding, two taps away. The same words #121 fixed for the screen that files
 * shared text.
 *
 * Real SQLite, because the question is which rows come back from which books.
 */
class SayWhichBookTheyAreInTest {
    private val work = "/carddav/u/work/"
    private val family = "/carddav/u/family/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(work, family), null)

    private class Secret(private val value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) {}
        override fun clear() {}
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String, href: String = "$book$uid.vcf", deleted: Boolean = false) {
        store.upsertContact(
            StoredContact(href, book, if (LocalBook.isLocal(book)) null else "\"e1\"", VCard.create(uid, name).write(), deleted = deleted),
        )
    }

    /** The device, exactly: the open book, and people in the one next to it. */
    private fun twoBooks() {
        card(work, "uid-byron", "Lord Byron")
        card(family, "uid-nina", "Nina Nueva")
        o.selectBook(work)
    }

    @Test
    fun `the measured failure`() {
        twoBooks()

        assertTrue(o.contactList("Nina").isEmpty(), "what the screen asks, and why it said the name was wrong")
        assertEquals(listOf("Nina Nueva"), o.contactsInOtherBooks("Nina").map { it.name })
        assertEquals(listOf(family), o.contactsInOtherBooks("Nina").map { it.book }, "and the screen can say where")
    }

    @Test
    fun `the open book is not repeated underneath itself`() {
        twoBooks()

        assertEquals(listOf("Lord Byron"), o.contactList("Byron").map { it.name })
        assertTrue(o.contactsInOtherBooks("Byron").isEmpty(), "he is in the list above, once")
    }

    @Test
    fun `somebody in both books cannot reach this list`() {
        twoBooks()
        card(work, "uid-ada", "Ada Lovelace")
        card(family, "uid-ada", "Ada Lovelace", href = "${family}theirs.vcf")

        assertEquals(listOf("Ada Lovelace"), o.contactList("Ada").map { it.name }, "found by the search that comes first")
        assertTrue(o.contactsInOtherBooks("Ada").isEmpty(), "so there is nothing left to say about her")
    }

    @Test
    fun `with nothing typed this is nothing`() {
        twoBooks()

        assertTrue(o.contactsInOtherBooks("").isEmpty(), "the list with no query is the open book, on purpose")
        assertTrue(o.contactsInOtherBooks("   ").isEmpty())
    }

    @Test
    fun `a deleted card is not somebody in another book`() {
        twoBooks()
        card(family, "uid-gone", "Gone Person", deleted = true)

        assertTrue(o.contactsInOtherBooks("Gone").isEmpty(), "a tombstone is not a person to go and find")
    }

    @Test
    fun `the phone's own book counts as one of the others`() {
        // The case this matters most in: somebody typed into the phone before
        // an account was added, then the account's book is the one open.
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        o.selectBook(work)

        assertTrue(o.contactList("Marta").isEmpty())
        assertEquals(listOf(LocalBook.ID), o.contactsInOtherBooks("Marta").map { it.book })
    }

    @Test
    fun `a phone with one book has no others to point at`() {
        val alone = Ocrm(
            OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) }),
            Secret(null),
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            allowHttp = true,
        )
        alone.useWithoutAccount()
        alone.newContact("Marta Offline")

        assertEquals(listOf("Marta Offline"), alone.contactList("Marta").map { it.name })
        assertTrue(alone.contactsInOtherBooks("Marta").isEmpty(), "and nowhere else to look")
    }

    @Test
    fun `tapping one of them needs nothing from this screen but the tap`() {
        // The row navigates and that is all it does (#194). The sheet opens
        // the book of whoever it is showing, which is where that decision
        // lives for every screen that reaches a person - and asking the caller
        // to open it as well was a second copy of it, with a gate rule holding
        // the copy in place.
        twoBooks()
        val nina = o.contactsInOtherBooks("Nina").single()
        o.addAbout(nina, Kind.TASK, jsonObj("title" to "Nina task"), openTheirBook = false)
        o.selectBook(work)

        assertTrue(o.itemsOf("uid-nina").isEmpty(), "her rows are her book's, and hers is not open")

        o.showBookOf(nina.href)

        assertEquals(family, o.book.value)
        assertEquals(listOf("Nina task"), o.itemsOf("uid-nina").map { it.data.string("title") })
    }

    @Test
    fun `an email finds somebody in another book too`() {
        // Whatever the search box can be given, this has to answer the same
        // way, or the hint would be right for a name and wrong for an email.
        card(
            family, "uid-grace", "Grace Hopper",
            href = "${family}grace.vcf",
        )
        store.upsertContact(
            StoredContact(
                "${family}grace.vcf", family, "\"e1\"",
                VCard.create("uid-grace", "Grace Hopper").write()
                    .replace("END:VCARD", "EMAIL:grace@example.com\r\nEND:VCARD"),
            ),
        )
        o.selectBook(work)

        assertEquals(listOf("Grace Hopper"), o.contactsInOtherBooks("grace@example.com").map { it.name })
    }
}
