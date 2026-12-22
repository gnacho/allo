package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Item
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
 * What the backup holds (#140).
 *
 * It read `books()`, which is the phone's own book plus the ones the pairing
 * code named. A row can outlive that list, and when it does nothing shows it
 * and nothing saves it. Measured, one contact and one note in
 * `/carddav/u/mine/` and then the same database with a pairing that names
 * another book:
 *
 * ```
 * books() after            = [local:default/, /carddav/u/other/]
 * rows on screen after     = []
 * contacts on screen after = []
 * still in the database    = 1 row in /carddav/u/mine/
 * backup items             = 0
 * backup contacts          = 0
 * ```
 *
 * The screens are not the problem: a book the account no longer names is not
 * somewhere to list people from. A file offered as "everything, so a new phone
 * can be put back the way this one is" having none of it is.
 */
class BackupEveryBookTest {
    private val paired = "/carddav/u/mine/"
    private val elsewhere = "/carddav/u/other/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)

    private fun ocrm(vararg books: String) = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", books.toList(), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String) {
        store.upsertContact(
            StoredContact("$book$uid.vcf", book, "\"e1\"", VCard.create(uid, name).write()),
        )
    }

    private fun note(book: String, localId: String, title: String, uid: String) {
        store.upsertItem(Item(localId, "r-$localId", Kind.NOTE, book, uid, jsonObj("title" to title, "book" to book), 1000L))
    }

    /** What somebody wrote while that book was paired. */
    private fun writtenWhilePaired() {
        card(paired, "uid-ada", "Ada Lovelace")
        note(paired, "L1", "lo que escribi en esa libreta", "uid-ada")
    }

    @Test
    fun `a book the pairing no longer names is still in the backup`() {
        writtenWhilePaired()

        // The next launch after re-pairing with a code that names another book.
        val after = ocrm(elsewhere)

        // This read used to answer nothing here, and the test said so - "not on
        // screen, which is the old behaviour" - because #140 was only arguing
        // that the backup must carry what the screen cannot see. #219 took the
        // other half: a book with rows in it is a book somebody's notes are in,
        // so the screen sees them too now, and the backup still carries them.
        assertEquals(
            listOf("lo que escribi en esa libreta"),
            after.itemsOfKindEverywhere(Kind.NOTE).map { it.data.string("title") },
            "on screen now, because a book with rows is still a book (#219)",
        )
        val backup = after.backup()
        assertEquals(listOf("lo que escribi en esa libreta"), backup.items.map { it.data.string("title") })
        assertEquals(listOf("Ada Lovelace"), backup.contacts.map { VCard.parse(it.vcard).formattedName })
    }

    @Test
    fun `a book that differs only by a trailing slash is not lost either`() {
        // What `PrmSync` writes is `row.string("book") ?: book`, so the book is
        // whatever the payload says. `/carddav/u/mine` and `/carddav/u/mine/`
        // are two books to every query here.
        card("/carddav/u/mine", "uid-ada", "Ada Lovelace")
        note("/carddav/u/mine", "L1", "la misma libreta sin barra", "uid-ada")

        val backup = ocrm(paired).backup()

        assertEquals(listOf("la misma libreta sin barra"), backup.items.map { it.data.string("title") })
        assertEquals(listOf("Ada Lovelace"), backup.contacts.map { VCard.parse(it.vcard).formattedName })
    }

    @Test
    fun `the phone's own book and the paired ones are still there, once each`() {
        writtenWhilePaired()
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        note(LocalBook.ID, "L2", "escrito sin cuenta", "uid-bea")

        val backup = ocrm(paired).backup()

        assertEquals(
            listOf("escrito sin cuenta", "lo que escribi en esa libreta"),
            backup.items.mapNotNull { it.data.string("title") }.sorted(),
        )
        assertEquals(listOf("Ada Lovelace", "Bea Solo"), backup.contacts.map { VCard.parse(it.vcard).formattedName }.sorted())
        // Once each: the pairing's list and the database's overlap, and a
        // backup with everything twice would restore everything twice.
        assertEquals(backup.items.size, backup.items.map { i -> i.localId }.distinct().size, "no duplicates")
        assertEquals(backup.contacts.size, backup.contacts.map { c -> c.href }.distinct().size, "no duplicates")
    }

    @Test
    fun `a row with nobody's name on it is kept too`() {
        // A diary entry belongs to the book rather than to a person, so there
        // is no card in that book to find it by. Reading only the cards' books
        // would lose exactly this.
        store.upsertItem(
            Item("L9", "r-9", Kind.JOURNAL_ENTRY, elsewhere, null, jsonObj("body" to "escrito en esa libreta", "book" to elsewhere), 1000L),
        )

        val backup = ocrm(paired).backup()

        assertEquals(listOf("escrito en esa libreta"), backup.items.map { it.data.string("body") })
    }

    @Test
    fun `an empty phone still backs up nothing rather than failing`() {
        val backup = ocrm(paired).backup()

        assertEquals(emptyList(), backup.items)
        assertEquals(emptyList(), backup.contacts)
    }

    @Test
    fun `a deleted card in a book that is gone is kept verbatim`() {
        // Tombstones are part of what this phone was: dropping one would make
        // the restore bring the person back. That rule has to hold for the
        // books nobody can see as well.
        store.upsertContact(
            StoredContact(
                "${paired}uid-ada.vcf", paired, "\"e1\"",
                VCard.create("uid-ada", "Ada Lovelace").write(),
                deleted = true, dirty = true,
            ),
        )

        val backup = ocrm(elsewhere).backup()

        assertEquals(1, backup.contacts.size)
        assertTrue(backup.contacts.single().deleted, "still a tombstone")
    }
}
