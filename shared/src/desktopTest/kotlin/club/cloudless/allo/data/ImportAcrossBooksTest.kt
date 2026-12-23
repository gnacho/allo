package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Import
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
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
 * Importing from the phone's address book with more than one book (#125).
 *
 * Measured before the fix, real SQLite, Ada in the account with a number and
 * an address, the same person offered by the phone:
 *
 * ```
 * open book = local:default/      plan.isNew = true   match = null
 * open book = /carddav/u/work/    plan.isNew = false  match = uid-ada
 * ```
 *
 * Same person, same numbers, same database, opposite answers - and the first
 * one writes a second card with a new UID.
 */
class ImportAcrossBooksTest {
    private val account = "/carddav/u/work/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(db, Secret(ConnectionCode.encode(connection)), HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), allowHttp = true)

    private val fromPhone = Import.Person(
        id = "phone-1",
        name = "Ada Lovelace",
        phones = listOf(Import.Entry("+34 600 11 12 22")),
        emails = listOf(Import.Entry("ada@example.org")),
    )

    private fun card(book: String, uid: String, name: String, tel: String?, email: String?, href: String = "$book$uid.vcf") {
        val c = VCard.create(uid, name)
        if (tel != null) c.set("TEL", tel)
        if (email != null) c.set("EMAIL", email)
        store.upsertContact(StoredContact(href, book, if (LocalBook.isLocal(book)) null else "\"e1\"", c.write()))
    }

    /** The measured situation: own book open, the person already in the account. */
    private fun sheIsInTheAccount() {
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        card(account, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = "ada@example.org")
        o.selectBook(LocalBook.ID)
    }

    @Test
    fun `completing a card that is here is not a contact copied`() {
        // Measured on a device before this, real import, real database: a
        // note added to Lucia in the phone's own address book, ticked under
        // "Already here, missing something", and afterwards "1 contact
        // copied" with seven contacts before and seven after (#288). The two
        // things an import does needed two tallies, because the screen says
        // the word "copied" to somebody who then goes looking for a new name.
        card(LocalBook.ID, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = null)
        o.selectBook(LocalBook.ID)

        val stranger = Import.Person(id = "phone-2", name = "Grace Hopper", phones = listOf(Import.Entry("+34 655 00 01 11")))
        val known = o.knownForImport()
        val completing = Import.plan(fromPhone, known)
        val copying = Import.plan(stranger, known)
        assertFalse(completing.isNew, "she is already here")
        assertTrue(copying.isNew, "the other one is not")

        val onlyCompleting = o.importPeople(listOf(completing))
        assertEquals(Import.Written(created = 0, completed = 1), onlyCompleting, "nothing was copied")

        val before = o.contactListEverywhere().size
        val onlyCopying = o.importPeople(listOf(copying))
        assertEquals(Import.Written(created = 1, completed = 0), onlyCopying, "and this one was not a completion")
        assertEquals(before + 1, o.contactListEverywhere().size, "the copy is the one that makes a new card")
    }

    @Test
    fun `somebody already in another book is not a new person`() {
        sheIsInTheAccount()

        val plan = Import.plan(fromPhone, o.knownForImport())

        assertFalse(plan.isNew, "she is in the database, with this very number")
        assertEquals("uid-ada", plan.match)
    }

    @Test
    fun `importing her writes no second card`() {
        // The actual damage: a duplicate with a new UID, which divides her
        // history, lists her twice in the export and puts a second copy of her
        // into the phone's own address book through the mirror.
        sheIsInTheAccount()
        val before = o.contactListEverywhere().size

        o.importPeople(listOf(Import.plan(fromPhone, o.knownForImport())))

        assertEquals(before, o.contactListEverywhere().size)
        assertEquals(1, o.contactListEverywhere().count { it.name == "Ada Lovelace" })
    }

    @Test
    fun `a fill lands on her card in the other book`() {
        // `hrefByUid` was the open book's, so a matched plan found no href and
        // was skipped without a word: ticked, not counted, nothing written.
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        card(account, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = null)
        o.selectBook(LocalBook.ID)

        val plan = Import.plan(fromPhone, o.knownForImport())
        assertTrue(plan.additions > 0, "the phone has an address her card has not")

        assertEquals(Import.Written(completed = 1), o.importPeople(listOf(plan)), "a skipped plan was not even counted")

        val hers = o.contactListEverywhere().single { it.uid == "uid-ada" }
        assertEquals(account, hers.book, "completed where she is, not copied to where the app was")
        assertEquals(listOf("ada@example.org"), hers.card.all("EMAIL").map { it.value })
    }

    /** A book this phone has rows in and the pairing does not name (#218). */
    private val dropped = "/carddav/u/family/"

    @Test
    fun `somebody in a book the pairing stopped naming is not a new person`() {
        // The fourth door into the same room: #140 the backup, #166 the
        // archive, #172 the way back in, and this one. Measured on a device
        // first - her card under a book not in `book_state`, her number in the
        // phone, and the importer offering her under "Not here yet".
        o.useWithoutAccount()
        card(dropped, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = "ada@example.org")
        o.selectBook(LocalBook.ID)

        val plan = Import.plan(fromPhone, o.knownForImport())

        assertFalse(plan.isNew, "she is in the database, under a book nobody is listing")
        assertEquals("uid-ada", plan.match)
    }

    @Test
    fun `importing her from a dropped book writes no second card`() {
        o.useWithoutAccount()
        card(dropped, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = null)
        o.selectBook(LocalBook.ID)

        val plan = Import.plan(fromPhone, o.knownForImport())
        assertTrue(plan.additions > 0, "the phone has an email her card has not")
        assertEquals(Import.Written(completed = 1), o.importPeople(listOf(plan)), "the other half: no href, no write, no word said")

        // One of her, completed where she is. Two cards for one person is the
        // damage: what is written against one is not on the other, and the one
        // that syncs is not necessarily the one being looked at.
        val hers = (store.contacts(dropped) + store.contacts(LocalBook.ID))
            .filter { VCard.parse(it.vcard).formattedName == "Ada Lovelace" }
        assertEquals(1, hers.size, "two cards for one person: ${hers.map { it.book }}")
        assertEquals(dropped, hers.single().book, "completed where she is")
    }

    @Test
    fun `a genuinely new person goes in the open book`() {
        // Not the question #121 and #123 had to answer: importing happens with
        // somebody looking at a book they chose, and a new card belongs in it.
        sheIsInTheAccount()
        val stranger = Import.Person(id = "phone-2", name = "Hedy Lamarr", phones = listOf(Import.Entry("+34600999888")))

        o.importPeople(listOf(Import.plan(stranger, o.knownForImport())))

        assertEquals(
            LocalBook.ID,
            o.contactListEverywhere().single { it.name == "Hedy Lamarr" }.book,
        )
    }

    @Test
    fun `importing does not move the open book`() {
        // One import can touch people in several books and there is nobody to
        // navigate to afterwards, so nothing here is a reason to move.
        o.useWithoutAccount()
        card(account, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = null)
        o.selectBook(LocalBook.ID)

        o.importPeople(listOf(Import.plan(fromPhone, o.knownForImport())))

        assertEquals(LocalBook.ID, o.book.value)
        assertEquals(LocalBook.ID, store.lastOpenedBook())
    }

    @Test
    fun `somebody in two books is recognised once, as the copy in the open book`() {
        o.useWithoutAccount()
        card(LocalBook.ID, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = null, href = LocalBook.ID + "mine.vcf")
        card(account, "uid-ada", "Ada Lovelace", tel = "+34600111222", email = null, href = account + "theirs.vcf")

        assertEquals(1, o.knownForImport().count { it.uid == "uid-ada" }, "twice is a duplicate reported as a match")

        o.importPeople(listOf(Import.plan(fromPhone, o.knownForImport())))

        val filled = o.contactListEverywhere().single { it.uid == "uid-ada" }
        assertEquals(LocalBook.ID, filled.book, "completed where the app already is")
        assertEquals(listOf("ada@example.org"), filled.card.all("EMAIL").map { it.value })
    }

    @Test
    fun `a deleted card does not count as already here`() {
        sheIsInTheAccount()
        o.selectBook(account)
        o.deleteContact(account + "uid-ada.vcf")
        o.selectBook(LocalBook.ID)

        assertTrue(Import.plan(fromPhone, o.knownForImport()).isNew)
    }

    @Test
    fun `a phone with no account imports exactly as it did`() {
        o.useWithoutAccount()
        card(LocalBook.ID, "uid-marta", "Marta Offline", tel = "+34600111222", email = null)

        assertEquals("uid-marta", Import.plan(fromPhone, o.knownForImport()).match)
    }
}
