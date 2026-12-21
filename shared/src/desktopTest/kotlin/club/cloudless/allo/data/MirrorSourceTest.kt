package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Mirror
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where the address-book mirror gets its list of people from (#108).
 *
 * Against real SQLite, like [LocalBookTest] and for the same reason: what is
 * asserted is which rows come back, and a fake store would answer whatever the
 * test told it to.
 *
 * The mirror deletes by absence - somebody who is not in the list is taken out
 * of the phone's address book - so the list has to be a list of who the app
 * holds, not of who it can currently reach. Measured before the fix, same
 * database both times, nothing wiped in between:
 *
 * ```
 * paired:    allVCards() = [zoe, ada, bea, cyd]
 * key lost:  allVCards() = [zoe]        -> Mirror.plan removed ada, bea, cyd
 * ```
 */
class MirrorSourceTest {
    private val book = "/carddav/u/contacts/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(book), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)

    private fun ocrm(secret: String?) = Ocrm(
        db,
        Secret(secret),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    /** A phone that has been paired and has synced: four people, one of them its own. */
    private fun seed() {
        store.openBook(book)
        store.openBook(LocalBook.ID)
        for ((uid, name) in listOf("ada" to "Ada Lovelace", "bea" to "Bea Ruiz", "cyd" to "Cyd Soler")) {
            store.upsertContact(StoredContact(book + uid + ".vcf", book, "\"e-$uid\"", VCard.create(uid, name).write()))
        }
        store.upsertContact(StoredContact(LocalBook.ID + "zoe.vcf", LocalBook.ID, null, VCard.create("zoe", "Zoe Mia").write()))
    }

    private fun cards(o: Ocrm) = o.allVCards().mapNotNull(Mirror::card)

    private fun uids(o: Ocrm) = cards(o).map { it.uid }.sorted()

    /** The phone's address book after a mirror pass by a paired phone. */
    private fun addressBook(o: Ocrm) = cards(o).associate { it.uid to it.fingerprint }

    @Test
    fun `a phone that has lost its key still holds everybody it ever held`() {
        seed()
        val paired = ocrm(ConnectionCode.encode(connection))
        val mirrored = addressBook(paired)
        assertEquals(listOf("ada", "bea", "cyd", "zoe"), uids(paired))

        // The keystore key is gone: a restored backup or a device reset, which
        // is the case `KeystoreSecretStore.load` answers null for. Nothing was
        // wiped - the rows are all still in the database.
        val lost = ocrm(null)
        assertNull(lost.connection.value)
        assertEquals(listOf(LocalBook.ID), lost.books(), "no account, so no account books")
        assertEquals(3, store.contacts(book).size, "and yet every one of them is still here")

        assertEquals(listOf("ada", "bea", "cyd", "zoe"), uids(lost))
        val plan = Mirror.plan(cards(lost), mirrored)
        assertTrue(plan.isEmpty, "nothing to add, nothing to rewrite, and above all nobody to remove")
    }

    @Test
    fun `disconnecting does take the account's people out of the address book`() {
        // The other direction, and the reason this is not just "never delete":
        // a disconnect wipes the account's cards for real, so they are not the
        // app's people any more and leaving them in the dialer would be the
        // mirror lying in the other direction.
        seed()
        val o = ocrm(ConnectionCode.encode(connection))
        val mirrored = addressBook(o)

        o.disconnect()

        assertEquals(listOf("zoe"), uids(o), "the phone's own book is not the account's and stays")
        assertEquals(listOf("ada", "bea", "cyd"), Mirror.plan(cards(o), mirrored).remove)
    }

    @Test
    fun `somebody deleted in the app is not mirrored`() {
        seed()
        val o = ocrm(ConnectionCode.encode(connection))
        val mirrored = addressBook(o)

        // A tombstone: deleted here, the server not told yet. It is still a row
        // in the table, which is exactly why the query has to say so.
        val bea = store.contacts(book).single { it.href.endsWith("bea.vcf") }
        store.upsertContact(bea.copy(deleted = true, dirty = true))

        assertEquals(listOf("ada", "cyd", "zoe"), uids(o))
        assertEquals(listOf("bea"), Mirror.plan(cards(o), mirrored).remove)
    }

    @Test
    fun `a phone that was never paired mirrors its own book`() {
        store.openBook(LocalBook.ID)
        store.upsertContact(StoredContact(LocalBook.ID + "zoe.vcf", LocalBook.ID, null, VCard.create("zoe", "Zoe Mia").write()))
        val o = ocrm(null)
        assertEquals(listOf("zoe"), uids(o))
        assertEquals(listOf("zoe"), Mirror.plan(cards(o), emptyMap()).add.map { it.uid })
    }
}
