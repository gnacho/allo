package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Backup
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
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A book the pairing stopped naming, on the way back in (#172).
 *
 * #140 fixed it missing from the JSON backup and #166 from the readable file.
 * This is the restore. Measured before the fix, real SQLite: a contact and a
 * note under `/carddav/u/family/`, a code pasted naming only
 * `/carddav/u/work/`, then that backup restored onto the same phone -
 *
 *     backup       = [/carddav/u/family/uid-ada.vcf] / 1 row
 *     cards after  = [/carddav/u/family/ Ada, local:default/ Ada]
 *     sheet family = []                      <- the card that syncs, empty
 *     sheet phone  = [the note]              <- under the second copy
 *     backup 2     = [both cards]
 *
 * `restore` asked the pairing who was already here, so the only Ada it could
 * see was the one that was not there. The screens collapse people by uid,
 * which is why two cards go unnoticed until one of them is opened.
 */
class RestoreAfterBookDroppedTest {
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
        store.upsertContact(StoredContact("$book$uid.vcf", book, "etag-of-$uid", VCard.create(uid, name).write()))

    /** A code naming fewer books than the one before. */
    private fun repairWithOnly(vararg books: String) = runBlocking {
        assertEquals(
            Ocrm.ConnectResult.Ok,
            o.connect(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", books.toList(), null))),
        )
    }

    /** The scene: somebody in a dropped book, with something written about her. */
    private fun adaInADroppedBook(): Backup.Content {
        card(family, "uid-ada", "Ada Lovelace")
        o.selectBook(family)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota de la familia", "body" to ""))
        repairWithOnly(work)
        return o.backup()
    }

    private fun cardsNow() = db.ocrmQueries.allContacts().executeAsList().map { it.book + " " + it.name }

    @Test
    fun `restoring her does not make a second copy of her`() {
        val content = adaInADroppedBook()
        assertEquals(listOf("${family}uid-ada.vcf"), content.contacts.map { it.href }, "la escena exige que la copia la lleve")

        o.restore(content)

        assertEquals(listOf("$family Ada Lovelace"), cardsNow())
    }

    @Test
    fun `her note goes back under the card that syncs`() {
        // The damage somebody would actually meet: restore a backup to get a
        // note back, pair the book again, open her, and find nothing.
        val content = adaInADroppedBook()

        o.restore(content)

        repairWithOnly(work, family)
        o.selectBook(family)
        assertEquals(1, o.itemsOf("uid-ada").size)
        assertEquals(family, o.itemsOf("uid-ada").single().book)
    }

    @Test
    fun `the next backup carries her once`() {
        val content = adaInADroppedBook()

        o.restore(content)

        assertEquals(listOf("${family}uid-ada.vcf"), o.backup().contacts.map { it.href })
    }

    @Test
    fun `the live card is not overwritten by the older one in the file`() {
        // What asking the pairing costs even when nothing is duplicated: a card
        // it cannot see is a card the plan calls new, and writing it puts the
        // backup's idea of somebody back over the live one. The address book is
        // the live copy and syncs on its own, which is why `plan` leaves a card
        // already here alone.
        val content = adaInADroppedBook()
        card(family, "uid-ada", "Ada Lovelace, al dia")

        o.restore(content)

        assertEquals(listOf("$family Ada Lovelace, al dia"), cardsNow())
    }

    @Test
    fun `a newer version of her note arrives in her own book`() {
        // Two phones: the other one edited the note after this backup was taken,
        // so the file is the newer version and does get written. It has to be
        // written where she is - re-homing it into the phone's own book would
        // put her note under a book her card is not in, which is the empty sheet
        // again by another route.
        val content = adaInADroppedBook()
        val row = content.items.single()
        val newer = content.copy(
            items = listOf(row.copy(data = jsonObj("title" to "editada en el otro movil", "body" to ""), updatedAt = row.updatedAt + 60)),
        )

        o.restore(newer)

        val back = assertNotNull(store.item(row.localId))
        assertEquals(family, back.book)
        assertEquals("editada en el otro movil", back.data.string("title"))
    }

    @Test
    fun `a queued create is not restored for a row the server already has`() {
        // The file was written while the row was still queued; by now it has
        // been sent. Restoring the queue would have the server carry the create
        // out a second time, which `plan` prevents by reading what is already
        // here - and a row in a dropped book was not being read.
        card(family, "uid-ada", "Ada Lovelace")
        o.selectBook(family)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota de la familia", "body" to ""))
        val queued = store.items(family).single()
        store.upsertItem(queued.copy(remoteId = "42", etag = "etag-1"))
        store.pendingOps().forEach { store.removeOp(it.opId) }
        repairWithOnly(work)
        val content = Backup.Content(
            exportedAt = 0,
            contacts = emptyList(),
            items = listOf(queued),
            pending = listOf(PendingOp.Create(0, queued.localId, Kind.NOTE, family, "uid-ada", jsonObj("title" to "una nota de la familia", "body" to ""))),
        )

        o.restore(content)

        assertEquals(emptyList(), store.pendingOps().map { it.localId }, "el servidor ya la tiene")
        assertEquals("42", assertNotNull(store.item(queued.localId)).remoteId, "y sigue sabiendo que la tiene")
    }

    @Test
    fun `somebody from an account this phone never had still comes to the phone's own book`() {
        // The other half, which #130 decided and this must not undo: a book
        // nothing on this phone is filed under is a book this phone does not
        // have, and a card from it would be unreachable where the file puts it.
        card(work, "uid-zoe", "Zoe Here")
        val fromElsewhere = Backup.Content(
            exportedAt = 0,
            contacts = listOf(StoredContact("/carddav/u/other/uid-nina.vcf", "/carddav/u/other/", "etag-1", VCard.create("uid-nina", "Nina Elsewhere").write())),
            items = emptyList(),
            pending = emptyList(),
        )

        val plan = o.restore(fromElsewhere)

        assertEquals(1, plan.movedHere)
        assertEquals(
            listOf("$work Zoe Here", "${LocalBook.ID} Nina Elsewhere"),
            cardsNow().sortedBy { it.contains("Nina") },
        )
    }

    @Test
    fun `a paired book with nothing in it is still somewhere people can be restored to`() {
        // `books()` stays in the union for this: the book is in every picker,
        // and sending her to the phone's own book instead would be filing her
        // where nobody put her.
        val content = Backup.Content(
            exportedAt = 0,
            contacts = listOf(StoredContact("${work}uid-ada.vcf", work, "etag-1", VCard.create("uid-ada", "Ada Lovelace").write())),
            items = emptyList(),
            pending = emptyList(),
        )

        val plan = o.restore(content)

        assertEquals(0, plan.movedHere)
        assertEquals(listOf("$work Ada Lovelace"), cardsNow())
    }
}
