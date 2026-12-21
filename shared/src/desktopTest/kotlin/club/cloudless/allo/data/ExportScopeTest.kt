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
 * What "Export everything" covers (#116).
 *
 * Against real SQLite, because the whole question is which rows come back from
 * which books, and a fake store would answer whatever the test told it to.
 *
 * Measured before the fix, same database, changing only the open book:
 *
 * ```
 * open local:default/   -> people [Marta Offline]  items [Cafe sin red]
 * open /carddav/u/work/ -> people [Ada Lovelace]   items [Called her]
 * backup()              -> both, as it always did
 * ```
 */
class ExportScopeTest {
    private val book = "/carddav/u/work/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(book), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val ocrm = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    /** A card and a note written with no account, and a card and a note in the account. */
    private fun bothBooks() {
        ocrm.useWithoutAccount()
        val marta = ocrm.newContact("Marta Offline")
        ocrm.add(Kind.NOTE, VCard.parse(marta.vcard).uid, jsonObj("title" to "Cafe sin red"))

        store.upsertContact(StoredContact(book + "ada.vcf", book, "\"e1\"", VCard.create("uid-ada", "Ada Lovelace").write()))
        ocrm.selectBook(book)
        ocrm.add(Kind.NOTE, "uid-ada", jsonObj("title" to "Called her"))
    }

    private fun exported(): Pair<List<String>, List<String?>> {
        val (people, items) = ocrm.everything()
        return people.map { it.name }.sorted() to items.map { it.data.string("title") }.sortedBy { it }
    }

    @Test
    fun `the file holds every book, whichever one is open`() {
        bothBooks()

        ocrm.selectBook(LocalBook.ID)
        val fromOwn = exported()
        ocrm.selectBook(book)
        val fromAccount = exported()

        assertEquals(listOf("Ada Lovelace", "Marta Offline") to listOf("Cafe sin red", "Called her"), fromOwn)
        assertEquals(fromOwn, fromAccount, "an export is not a view of what somebody was looking at")
    }

    @Test
    fun `it holds as much as a backup does`() {
        // The two files answer different questions - one is readable, one is
        // restorable - but neither of them is allowed to be a file about one
        // book. Tombstones are the one thing only the backup keeps.
        bothBooks()

        val (people, items) = ocrm.everything()
        val backup = ocrm.backup()

        assertEquals(backup.contacts.map { it.href.substringAfterLast('/') }.size, people.size)
        assertEquals(backup.items.size, items.size)
    }

    @Test
    fun `somebody in two books is one person, with the rows of both under them`() {
        // A card adopted into an account, or shared into one, can be in two
        // books at once. Listing them twice is the kind of wrong that gets a
        // file mistrusted, and `markdown` groups rows by UID, so the rows
        // gather under the one entry by themselves.
        ocrm.useWithoutAccount()
        val card = VCard.create("uid-ada", "Ada Lovelace").write()
        store.upsertContact(StoredContact(LocalBook.ID + "ada.vcf", LocalBook.ID, null, card))
        store.upsertContact(StoredContact(book + "ada.vcf", book, "\"e1\"", card))
        ocrm.add(Kind.NOTE, "uid-ada", jsonObj("title" to "written here"))
        ocrm.selectBook(book)
        ocrm.add(Kind.NOTE, "uid-ada", jsonObj("title" to "written there"))

        val (people, items) = ocrm.everything()

        assertEquals(listOf("Ada Lovelace"), people.map { it.name })
        assertEquals(listOf("uid-ada"), people.map { it.uid })
        assertEquals(listOf("written here", "written there"), items.mapNotNull { it.data.string("title") }.sorted())
    }

    @Test
    fun `a row pointing at nobody is still written out`() {
        // The rule that was already here and has to survive this: an export is
        // the one place an orphan appears, because somebody typed it.
        ocrm.useWithoutAccount()
        ocrm.add(Kind.NOTE, "uid-of-a-card-long-gone", jsonObj("title" to "about somebody not here"))

        val (people, items) = ocrm.everything()

        assertEquals(emptyList(), people.map { it.name })
        assertEquals(listOf("about somebody not here"), items.mapNotNull { it.data.string("title") })
    }

    @Test
    fun `two people with the same name are two people`() {
        // Deduplicating is by UID and has to stay that way. Namesakes are
        // ordinary - a father and a son, two colleagues - and one of them
        // vanishing from the file is the failure this whole issue was about,
        // in a smaller shape that nothing else here would notice.
        ocrm.useWithoutAccount()
        store.upsertContact(StoredContact(LocalBook.ID + "one.vcf", LocalBook.ID, null, VCard.create("uid-one", "Ana Ruiz").write()))
        store.upsertContact(StoredContact(book + "two.vcf", book, "\"e1\"", VCard.create("uid-two", "Ana Ruiz").write()))

        val (people, _) = ocrm.everything()

        assertEquals(listOf("uid-one", "uid-two"), people.map { it.uid }.sorted())
    }

    @Test
    fun `a phone with no account exports its one book`() {
        ocrm.useWithoutAccount()
        ocrm.newContact("Marta Offline")

        assertEquals(listOf("Marta Offline"), ocrm.everything().first.map { it.name })
    }
}
