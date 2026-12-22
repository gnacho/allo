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

/**
 * Deleting somebody takes their rows out of every book (#148).
 *
 * A row is filed under a book and a UID, and the two come apart: a card that
 * stayed in the phone's own book while its rows left for the account, or the
 * reverse. Measured before the fix, real SQLite, her card in the account and
 * one note written while the phone was on its own book:
 *
 * ```
 * rows left = [(local:default/, en el libro del movil)]
 * orphans   = [(local:default/, en el libro del movil)]
 * ```
 *
 * Milder than #146 because the review did see those and offered them, so
 * nothing was kept for ever. Wrong all the same: the confirmation had just
 * said *everything stored against them goes too*, and then the phone asked
 * about the leftovers as though another client had caused them.
 */
class DeleteEveryBookTest {
    private val account = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(account), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String) =
        store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", VCard.create(uid, name).write()))

    private fun note(book: String, uid: String, text: String) {
        o.selectBook(book)
        o.add(Kind.NOTE, uid, jsonObj("title" to text, "body" to ""))
    }

    /** Everything on the server already, so what is queued next is only what
     *  the deletion did. */
    private fun settle() {
        store.pendingOps().forEach { store.removeOp(it.opId) }
        o.books().forEach { b -> store.items(b).forEach { store.upsertItem(it.copy(remoteId = "r-${it.localId}", etag = "\"e\"")) } }
    }

    private fun rows() = o.books().flatMap { b -> store.items(b) }.map { it.book to it.data.string("title") }

    @Test
    fun `their rows go from every book, not only the one their card was in`() {
        card(account, "uid-ada", "Ada Lovelace")
        note(account, "uid-ada", "en la cuenta")
        note(LocalBook.ID, "uid-ada", "en el libro del movil")
        // Somebody else here, or an address book with nobody in it is refused
        // outright and the orphan half of this proves nothing.
        card(account, "uid-byron", "Lord Byron")
        settle()

        o.deleteContact("${account}uid-ada.vcf")

        assertEquals(emptyList(), rows(), "everything stored against her, as the confirmation says")
        assertEquals(emptyList(), o.orphansEverywhere(), "and nothing to ask about afterwards")
        assertEquals(
            listOf(account, LocalBook.ID),
            store.pendingOps().filterIsInstance<PendingOp.Delete>().map { it.book }.sorted(),
            "each one queued for the book it lived in, or the next pull brings it back",
        )
    }

    @Test
    fun `somebody with a card in two books is not gone when one of them goes`() {
        // The hazard this fix has to miss: her rows in the other book still
        // have their person, and the app will go on showing her.
        card(account, "uid-grace", "Grace Hopper")
        card(LocalBook.ID, "uid-grace", "Grace Hopper")
        note(account, "uid-grace", "en la cuenta")
        note(LocalBook.ID, "uid-grace", "en el libro del movil")
        settle()
        // Deleted from her sheet in the account, which is the book somebody
        // doing this is looking at - and the book her surviving card is not
        // in. Asked there, she reads as gone and her other rows would go with
        // her.
        o.selectBook(account)

        o.deleteContact("${account}uid-grace.vcf")

        assertEquals(listOf(LocalBook.ID to "en el libro del movil"), rows())
        assertEquals(listOf("${LocalBook.ID}uid-grace.vcf"), o.contactListEverywhere().map { it.href })
        assertEquals(emptyList(), o.orphansEverywhere(), "she is here, so nothing of hers is left over")
    }

    @Test
    fun `and when the second card goes too, the rest follows`() {
        card(account, "uid-grace", "Grace Hopper")
        card(LocalBook.ID, "uid-grace", "Grace Hopper")
        card(account, "uid-byron", "Lord Byron")
        note(LocalBook.ID, "uid-grace", "en el libro del movil")
        settle()

        o.deleteContact("${account}uid-grace.vcf")
        assertEquals(listOf(LocalBook.ID to "en el libro del movil"), rows(), "still hers")

        o.deleteContact("${LocalBook.ID}uid-grace.vcf")

        assertEquals(emptyList(), rows())
        assertEquals(emptyList(), o.orphansEverywhere())
    }

    @Test
    fun `deleting several at once reaches every book as well`() {
        card(account, "uid-ada", "Ada Lovelace")
        card(account, "uid-byron", "Lord Byron")
        card(account, "uid-cole", "Cole Lovelace")
        note(LocalBook.ID, "uid-ada", "de ella, en el movil")
        note(LocalBook.ID, "uid-byron", "de el, en el movil")
        settle()

        assertEquals(2, o.deleteContacts(listOf("${account}uid-ada.vcf", "${account}uid-byron.vcf")))

        assertEquals(emptyList(), rows())
        assertEquals(emptyList(), o.orphansEverywhere())
    }
}
