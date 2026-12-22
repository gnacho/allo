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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * That a refusal outlives the process, and that the screen listing them can see
 * every one (#138).
 *
 * The bug was a count held in a `StateFlow` and recomputed on each run: the app
 * closing, or simply the next sync, took away the only sign that anything had
 * been refused - about rows which had by then been deleted. So the mark goes in
 * the database, and this is the test that it is really there: written through
 * `SqlStore`, read back through a second one over the same database, the way
 * the next launch reads it.
 */
class RejectedRowsPersistTest {
    private val account = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) }
    private val db = OcrmDatabase(driver)
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(account), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String) {
        store.upsertContact(
            StoredContact(
                "$book$uid.vcf",
                book,
                if (LocalBook.isLocal(book)) null else "\"e1\"",
                VCard.create(uid, name).write(),
                dirty = LocalBook.isLocal(book),
                isNew = LocalBook.isLocal(book),
            ),
        )
    }

    @Test
    fun `the mark survives being read back from the database`() {
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        val row = o.add(Kind.NOTE, "uid-ada", jsonObj("body" to "lo unico que escribi"))

        store.markItemRejected(row.localId, 1_700_000_000L, 422, "body: this field is required")

        // A second store over the same database, which is what the next launch
        // of the app amounts to.
        val reopened = SqlStore(db)
        val after = assertNotNull(reopened.item(row.localId), "the row")
        assertTrue(after.rejected)
        assertEquals(1_700_000_000L, after.rejectedAt)
        assertEquals(422, after.rejectedStatus)
        assertEquals("body: this field is required", after.rejectedReason, "the server's own words")
        assertEquals("lo unico que escribi", after.data.string("body"), "and what somebody wrote")
    }

    @Test
    fun `writing the row back for another reason keeps the mark`() {
        // The real path: the file transport's "read this book again" clears
        // every row's etag by writing the rows back - `store.upsertItem(
        // row.copy(etag = null))`. A refused row in that book goes through it,
        // and must come out still refused. The mark travels with the row, so
        // clearing it is something a caller has to ask for.
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        val row = o.add(Kind.NOTE, "uid-ada", jsonObj("body" to "refused"))
        store.markItemRejected(row.localId, 1_000L, 409, "already there")

        val read = assertNotNull(store.item(row.localId))
        store.upsertItem(read.copy(etag = null))

        val after = assertNotNull(SqlStore(db).item(row.localId))
        assertTrue(after.rejected, "still refused")
        assertEquals(409, after.rejectedStatus)
        assertEquals("already there", after.rejectedReason)
    }

    @Test
    fun `the screen lists refused rows from every book, newest first`() {
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        o.selectBook(account)
        val theirs = o.add(Kind.NOTE, "uid-ada", jsonObj("body" to "in the account"))
        o.selectBook(LocalBook.ID)
        val mine = o.add(Kind.NOTE, "uid-bea", jsonObj("body" to "on the phone"))
        val fine = o.add(Kind.NOTE, "uid-bea", jsonObj("body" to "never refused"))

        store.markItemRejected(theirs.localId, 1_000L, 400, "no")
        store.markItemRejected(mine.localId, 2_000L, 409, "already there")

        // Whichever book is open: this is about the phone, which is the lesson
        // of #116 through #136.
        assertEquals(
            listOf("on the phone", "in the account"),
            o.rejectedRows().map { it.data.string("body") },
            "newest first, both books",
        )
        o.selectBook(account)
        assertEquals(2, o.rejectedRows().size, "same list, other book open")
        assertTrue(o.rejectedRows().none { it.localId == fine.localId }, "and only the refused ones")
    }

    @Test
    fun `a refused row whose person has gone is still listed`() {
        // No orphan filter, deliberately: this list is about rows that need
        // somebody to decide something, and one whose person has since been
        // deleted needs it just as much. Hiding it would be deleting it
        // slowly, which is the bug this comes from.
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        // Somebody else, who stays. Without them the phone would have no
        // contacts at all, and the orphan rule deliberately shows everything
        // in that case - so the test would pass whether rows were being
        // hidden or not.
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(LocalBook.ID)
        val row = o.add(Kind.NOTE, "uid-bea", jsonObj("body" to "written about somebody since gone"))
        store.markItemRejected(row.localId, 1_000L, 400, "no")

        store.removeContact("${LocalBook.ID}uid-bea.vcf")

        assertEquals(
            listOf("written about somebody since gone"),
            o.rejectedRows().map { it.data.string("body") },
        )
    }

    @Test
    fun `the card reads the mark, not just the sync screen`() {
        // What the fix was missing, measured on a device: the row marked 400
        // in SQLite and the card showing `Note · not synced`, because `Ocrm`
        // had a second copy of "how a stored row becomes an Item" which left
        // the refusal columns out. Every screen reads rows through that path,
        // so this is the one that matters most.
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        val row = o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "refused"))
        store.markItemRejected(row.localId, 1_000L, 400, "body: the server will not take this")

        val onCard = assertNotNull(o.itemsOf("uid-ada").firstOrNull { it.localId == row.localId }, "on the card")
        assertTrue(onCard.rejected, "the card knows it was refused")
        assertEquals(400, onCard.rejectedStatus)
        assertFalse(onCard.waitingToSend, "so it does not claim to be waiting")

        // And the same through the other reads the screens use.
        assertTrue(o.itemsOfKindEverywhere(Kind.NOTE).single { it.localId == row.localId }.rejected)
    }

    @Test
    fun `editing one clears the mark in the database too`() {
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        o.selectBook(LocalBook.ID)
        val row = o.add(Kind.NOTE, "uid-bea", jsonObj("body" to "first try"))
        store.markItemRejected(row.localId, 1_000L, 400, "no")

        o.edit(row.localId, jsonObj("body" to "second try"))

        assertFalse(assertNotNull(SqlStore(db).item(row.localId)).rejected, "cleared on disk, not just in memory")
        assertEquals(emptyList(), o.rejectedRows(), "so the screen's way in goes away")
    }
}
