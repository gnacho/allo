package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A book the pairing stops naming, and the readable file (#166).
 *
 * Measured before the fix, real SQLite: one contact and one note filed under
 * `/carddav/u/family/`, then a code pasted naming only `/carddav/u/work/` -
 *
 *     books after   = [local:default/, /carddav/u/work/]
 *     table cards   = [/carddav/u/family/uid-ada.vcf]
 *     backup after  = (1 contact, 1 item)
 *     export after  = ([], [])
 *
 * The person was on the phone, was in a JSON backup, and was in no readable
 * file. #140 had already fixed the same loss one file over; this is the other
 * one, and since #164 it is the one that claims to be the archive.
 */
class ExportAfterBookDroppedTest {
    private val work = "/carddav/u/work/"
    private val family = "/carddav/u/family/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(work, family), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String) =
        store.upsertContact(StoredContact("$book$uid.vcf", book, null, VCard.create(uid, name).write()))

    /** A code naming fewer books than the one before: a share pulled, a book
     *  removed on the server, a new code typed in by hand. */
    private fun repairWithOnly(vararg books: String) = runBlocking {
        assertEquals(
            Ocrm.ConnectResult.Ok,
            o.connect(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", books.toList(), null))),
        )
    }

    @Test
    fun `somebody in a book the pairing no longer names is still in the file`() {
        card(family, "uid-ada", "Ada Lovelace")
        o.selectBook(family)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota en el libro de la familia", "body" to ""))

        repairWithOnly(work)

        val (people, items) = o.everything()

        assertEquals(listOf("Ada Lovelace"), people.map { it.name })
        assertEquals(1, items.size, "la nota tambien tiene que salir: $items")
    }

    @Test
    fun `a row whose book and whose person are both gone is still in the file`() {
        // The worst of the two: nothing names the book and nothing names the
        // person, so there is no screen anywhere that could ever show it. The
        // file is the only place left.
        o.selectBook(family)
        o.add(Kind.NOTE, "uid-nobody", jsonObj("title" to "una nota huerfana", "body" to ""))

        repairWithOnly(work)

        assertEquals(1, o.everything().second.size)
    }

    @Test
    fun `a book still named is not written out twice`() {
        // The union of books could have answered a book once per source. It
        // answers it once.
        card(work, "uid-bea", "Bea Solo")
        o.selectBook(work)
        o.add(Kind.NOTE, "uid-bea", jsonObj("title" to "una nota", "body" to ""))

        val (people, items) = o.everything()

        assertEquals(listOf("Bea Solo"), people.map { it.name })
        assertEquals(1, items.size)
    }

    @Test
    fun `a card deleted in a dropped book stays out of the document`() {
        // A tombstone belongs in a backup - it is what stops a restore bringing
        // somebody back - and nowhere near a document somebody reads.
        store.upsertContact(
            StoredContact(
                "${family}uid-cris.vcf", family, null,
                VCard.create("uid-cris", "Cris Diaz").write(),
                deleted = true,
            ),
        )

        repairWithOnly(work)

        assertEquals(emptyList(), o.everything().first.map { it.name })
    }

    @Test
    fun `the backup and the file agree about who is held`() {
        // The measurement that opened #166 was the disagreement between these
        // two, so it is the thing worth asserting rather than either alone.
        card(family, "uid-ada", "Ada Lovelace")
        card(work, "uid-bea", "Bea Solo")

        repairWithOnly(work)

        val inBackup = o.backup().contacts.map { it.href }.toSet()
        val inFile = o.everything().first.map { it.uid }.toSet()

        assertEquals(setOf("uid-ada", "uid-bea"), inFile)
        assertTrue(inBackup.any { it.startsWith(family) }, "la copia deberia seguir llevandola: $inBackup")
    }
}
