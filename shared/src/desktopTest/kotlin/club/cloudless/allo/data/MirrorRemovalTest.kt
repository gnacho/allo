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
import kotlin.test.assertTrue

/**
 * What the mirror would take **out** of the phone's address book.
 *
 * [MirrorSourceTest] fixes where the cards come from, which is what #108 was
 * about. This is the far end of the same wire: the plan that reaches
 * `ContactsMirror.apply`, where a removal is a row deleted from the address
 * book under this app's account - tombstones with it, so what was hung off the
 * aggregated contact (a star, a photo, a ringtone, a link to another account's
 * copy) does not come back when the phone is paired again.
 *
 * Worth asserting separately because `allVCards()` being right is not the same
 * claim as nobody being deleted: the fault in #108 turned both the broken case
 * and the one real deletion into the same answer, and only the plan shows that.
 *
 * Real SQLite, and the same database read twice with the keystore differing,
 * because the claim is about the gap between what the database holds and what
 * the mirror is handed.
 */
class MirrorRemovalTest {
    private val account = "/carddav/u/contacts/"

    private val connection = Connection(
        server = "http://server.test",
        user = "ada",
        token = "t0ken",
        books = listOf(account),
        expires = null,
    )

    /** A keystore that either remembers the connection or has lost the key. */
    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private fun database(): OcrmDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        return OcrmDatabase(driver)
    }

    private fun ocrm(db: OcrmDatabase, paired: Boolean) = Ocrm(
        db,
        Secret(if (paired) ConnectionCode.encode(connection) else null),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun SqlStore.put(book: String, uid: String, name: String, deleted: Boolean = false) =
        upsertContact(
            StoredContact(
                href = book + uid + ".vcf",
                book = book,
                etag = "etag-of-$uid",
                vcard = VCard.create(uid, name).write(),
                deleted = deleted,
            ),
        )

    /** The rows the address book already shows, as the mirror records them. */
    private fun mirrored(db: OcrmDatabase): Map<String, String> =
        ocrm(db, paired = true).allVCards().mapNotNull(Mirror::card).associate { it.uid to it.fingerprint }

    private fun planWithoutKey(db: OcrmDatabase, mirrored: Map<String, String>) =
        Mirror.plan(ocrm(db, paired = false).allVCards().mapNotNull(Mirror::card), mirrored)

    @Test
    fun `nobody is taken out of the address book because the keystore key was lost`() {
        val db = database()
        val store = SqlStore(db)
        store.put(LocalBook.ID, "zoe", "Zoe")
        store.put(account, "ada", "Ada")
        store.put(account, "bea", "Bea")

        val before = mirrored(db)
        assertEquals(3, before.size)

        val plan = planWithoutKey(db, before)

        // Measured against the fault: remove was [ada, bea] here, on a phone
        // whose database still had both of them and that nobody had opened.
        assertEquals(emptyList(), plan.remove)
        assertTrue(plan.isEmpty, "a lost key is not a change to mirror: $plan")
    }

    @Test
    fun `the one real deletion still gets through on a phone with no key`() {
        val db = database()
        val store = SqlStore(db)
        store.put(account, "ada", "Ada")
        store.put(account, "bea", "Bea")
        val before = mirrored(db)

        // A tombstone is the app being told this person is gone, which is the
        // one absence that is evidence. The fix must not turn the mirror into
        // something that never removes anybody - that would be the same bug
        // pointing the other way, and it would not show up in allVCards().
        store.put(account, "bea", "Bea", deleted = true)

        assertEquals(listOf("bea"), planWithoutKey(db, before).remove)
    }

    @Test
    fun `people in a book the connection no longer lists stay in the address book`() {
        val db = database()
        val store = SqlStore(db)
        val droppedBook = "/carddav/u/work/"
        store.put(account, "ada", "Ada")
        store.put(droppedBook, "bea", "Bea")

        // Paired, but the connection lists one of the two books the database
        // has rows for: a book removed on the server, or a listing that came
        // back short. Nothing cleans those rows up - `wipe()` is all or
        // nothing and runs on disconnect - so they are still the app's people.
        val plan = Mirror.plan(
            ocrm(db, paired = true).allVCards().mapNotNull(Mirror::card),
            mirrored(db),
        )

        // Keeping them is the same answer as #102: a book missing from a
        // listing is not evidence that anybody was deleted, and acting on it
        // deletes rows every app on the phone can see.
        assertEquals(emptyList(), plan.remove)
    }
}
