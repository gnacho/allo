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
 * Filing text shared from another app, on a phone with more than one book
 * (#121).
 *
 * Measured on a device before the fix: paired phone left on its own book,
 * `ACTION_SEND` with a link, and the filing screen offered Marta Offline and
 * nobody else. Typing "Ada" - who was in the database, one book over -
 * answered "Try another part of the name, a phone or an email."
 *
 * Real SQLite, because the question is which rows come back from which books
 * and where a new row lands.
 */
class ShareAcrossBooksTest {
    private val account = "/carddav/u/work/"
    private val other = "/carddav/u/shared/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account, other), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String, href: String = "$book$uid.vcf") {
        store.upsertContact(StoredContact(href, book, if (LocalBook.isLocal(book)) null else "\"e1\"", VCard.create(uid, name).write()))
    }

    /** What the device had: somebody of one's own, and an account with two people. */
    private fun pairedPhone() {
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        card(account, "uid-ada", "Ada Lovelace")
        card(account, "uid-byron", "Lord Byron")
        o.selectBook(LocalBook.ID)
    }

    @Test
    fun `the share screen offers everybody, whichever book is open`() {
        pairedPhone()

        assertEquals(
            listOf("Ada Lovelace", "Lord Byron", "Marta Offline"),
            o.contactListEverywhere().map { it.name },
        )
        assertEquals(listOf("Marta Offline"), o.contactList().map { it.name }, "the ordinary list stays one book's")
    }

    @Test
    fun `searching finds somebody in another book`() {
        // The measured failure, exactly: a name that is in the database being
        // answered with "try another part of the name".
        pairedPhone()

        assertEquals(listOf("Ada Lovelace"), o.contactListEverywhere("Ada").map { it.name })
        assertTrue(o.contactList("Ada").isEmpty(), "which is what the screen used to ask")
    }

    @Test
    fun `a row is filed in the book of the person it is about`() {
        pairedPhone()
        val ada = o.contactListEverywhere("Ada").single()

        o.addAbout(ada, Kind.NOTE, jsonObj("title" to "Articulo sobre Ada"))

        val filed = db.ocrmQueries.itemsOfContact(account, "uid-ada").executeAsList()
        assertEquals(listOf(account), filed.map { it.book }, "a row in another book would be an orphan")
        assertEquals(1, filed.size)
    }

    @Test
    fun `their book is opened, so their own sheet shows what was just filed`() {
        // `itemsOf` reads the open book. Filing into a book without opening it
        // would put the row somewhere the very next screen cannot see.
        pairedPhone()
        val ada = o.contactListEverywhere("Ada").single()

        o.addAbout(ada, Kind.NOTE, jsonObj("title" to "Articulo sobre Ada"))

        assertEquals(account, o.book.value)
        assertEquals(listOf("Articulo sobre Ada"), o.itemsOf("uid-ada").mapNotNull { it.data.string("title") })
    }

    @Test
    fun `filing on somebody in the open book changes nothing about the book`() {
        pairedPhone()
        val marta = o.contactListEverywhere("Marta").single()

        o.addAbout(marta, Kind.NOTE, jsonObj("title" to "Cafe sin red"))

        assertEquals(LocalBook.ID, o.book.value, "nobody asked to leave their own book")
        assertEquals(listOf("Cafe sin red"), o.itemsOf(marta.uid).mapNotNull { it.data.string("title") })
    }

    @Test
    fun `somebody in two books appears once, as the copy in the open book`() {
        // Two rows for one person is a list that cannot say which to tap, and
        // the copy to file on is the one where somebody already is: the row
        // then needs no book change at all.
        o.useWithoutAccount()
        card(LocalBook.ID, "uid-ada", "Ada Lovelace", href = LocalBook.ID + "mine.vcf")
        card(account, "uid-ada", "Ada Lovelace", href = account + "theirs.vcf")
        o.selectBook(LocalBook.ID)

        val found = o.contactListEverywhere("Ada")

        assertEquals(1, found.size)
        assertEquals(LocalBook.ID, found.single().book)

        o.selectBook(account)
        assertEquals(account, o.contactListEverywhere("Ada").single().book, "and the other way round")
    }

    @Test
    fun `a phone with no account is unaffected`() {
        o.useWithoutAccount()
        o.newContact("Marta Offline")

        assertEquals(o.contactList().map { it.name }, o.contactListEverywhere().map { it.name })
    }

    @Test
    fun `recently viewed reaches across books too`() {
        // The list shown before anything is typed. Scoped, it offered recent
        // people from one book while the search below offered everybody,
        // which is two different answers to the same question on one screen.
        pairedPhone()
        o.viewed(account + "uid-ada.vcf")

        assertEquals(listOf("Ada Lovelace"), o.recentsEverywhere().map { it.name })
        assertTrue(o.recents().isEmpty(), "the home screen's own list stays this book's")
    }

    @Test
    fun `a deleted card is not offered`() {
        pairedPhone()
        val byron = o.contactListEverywhere("Byron").single()
        o.deleteContact(byron.href)

        assertEquals(listOf("Ada Lovelace", "Marta Offline"), o.contactListEverywhere().map { it.name })
    }
}
