package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.PendingOp
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The book that belongs to the phone.
 *
 * These run against real SQLite rather than the in-memory fakes the core tests
 * use, because what is asserted lives in the queries: the `LIKE 'local:%'` of
 * the wipe and the re-keying of the move. A fake store would pass whatever
 * Kotlin said and prove nothing about either.
 */
class LocalBookTest {
    private val account = "/carddav/u/contacts/"

    private fun store(): SqlStore {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        return SqlStore(OcrmDatabase(driver))
    }

    private fun SqlStore.putContact(book: String, uid: String, name: String) =
        upsertContact(StoredContact(book + uid + ".vcf", book, "etag-of-$uid", VCard.create(uid, name).write()))

    /**
     * A row with a remote id is a row the server has: that is what makes it the
     * account's copy, and what decides whether disconnecting keeps it (#168).
     */
    private fun SqlStore.putNote(book: String, localId: String, title: String, remoteId: String? = "r-$localId") =
        upsertItem(Item(localId, remoteId, Kind.NOTE, book, null, jsonObj("title" to title), 0))

    private fun SqlStore.queueCreate(opId: Long, localId: String, book: String) =
        enqueue(PendingOp.Create(opId, localId, Kind.NOTE, book, null, jsonObj("title" to localId)))

    private fun nameOf(c: StoredContact?) = VCard.parse(assertNotNull(c).vcard).formattedName

    // ---------------------------------------------------------------- wipe --

    @Test
    fun `disconnecting keeps what was written on the phone`() {
        val store = store()
        store.putContact(LocalBook.ID, "ada", "Ada")
        store.putContact(account, "zoe", "Zoe")
        store.putNote(LocalBook.ID, "n-local", "mine")
        store.putNote(account, "n-account", "theirs")

        store.wipe()

        // The account's copy goes: it can be downloaded again, and the token it
        // was read with has just been forgotten.
        assertNull(store.contact(account + "zoe.vcf"))
        assertNull(store.item("n-account"))
        // The phone's own rows stay: they were never the account's to lose.
        assertNotNull(store.contact(LocalBook.ID + "ada.vcf"))
        assertNotNull(store.item("n-local"))
    }

    @Test
    fun `disconnecting keeps what the account never accepted`() {
        // The other side of the line, and the one that used to be wrong (#168):
        // a row with no remote id was never taken by the server, so deleting it
        // deletes the only copy there is. The scene above says `account` and
        // means "downloaded from the account", which is why its rows have ids.
        val store = store()
        store.putNote(account, "n-refused", "theirs to refuse", remoteId = null)

        store.wipe()

        val kept = assertNotNull(store.item("n-refused"))
        assertEquals(LocalBook.ID, kept.book, "se queda, y se queda en el libro del telefono")
    }

    @Test
    fun `disconnecting drops the account's queued work and keeps the phone's`() {
        val store = store()
        store.queueCreate(1, "n-local", LocalBook.ID)
        store.queueCreate(2, "n-account", account)

        store.wipe()

        // Sending the account's pending work would need the credential that was
        // just forgotten. The phone's own work has nowhere to be sent yet, and
        // is exactly what gets sent if an account is ever connected.
        assertEquals(listOf("n-local"), store.pendingOps().map { it.localId })
    }

    // ---------------------------------------------------------------- move --

    @Test
    fun `moving the local book into an account re-keys its contacts as new`() {
        val store = store()
        store.putContact(LocalBook.ID, "ada", "Ada")
        store.putNote(LocalBook.ID, "n-1", "first")
        store.putNote(LocalBook.ID, "n-2", "second")
        store.queueCreate(1, "n-1", LocalBook.ID)

        val moved = store.adoptLocalInto(LocalBook.ID, account)

        assertEquals(1L, moved.contacts)
        assertEquals(2L, moved.items)
        assertEquals(0L, moved.skipped)

        // Re-keyed to the destination and left in the state the sync drains: no
        // etag, new, dirty. Anything less and the next PUT would carry an
        // `If-Match` for a version of a resource that is not there.
        assertNull(store.contact(LocalBook.ID + "ada.vcf"))
        val now = assertNotNull(store.contact(account + "ada.vcf"))
        assertEquals(account, now.book)
        assertNull(now.etag)
        assertTrue(now.isNew)
        assertTrue(now.dirty)
        // Moving a book is not an edit: the vCard is untouched.
        assertEquals("Ada", nameOf(now))

        assertEquals(account, assertNotNull(store.item("n-1")).book)
        assertEquals(account, assertNotNull(store.item("n-2")).book)
        // The queued create now points at the real book, which is the whole
        // mechanism: nothing is uploaded here, the ordinary sync sends it.
        assertEquals(account, (store.pendingOps().single() as PendingOp.Create).book)
    }

    @Test
    fun `a uid the account already has is left where it is rather than overwriting`() {
        val store = store()
        // The same person: typed on the phone before connecting, and already on
        // the server under the same uid.
        store.putContact(LocalBook.ID, "ada", "Ada typed here")
        store.putContact(account, "ada", "Ada from the server")

        val moved = store.adoptLocalInto(LocalBook.ID, account)

        assertEquals(0L, moved.contacts)
        assertEquals(1L, moved.skipped)
        // The server's version is intact...
        assertEquals("Ada from the server", nameOf(store.contact(account + "ada.vcf")))
        // ...and the local one is still there, as a duplicate its owner can see
        // and merge, which beats a silent overwrite of the account's copy.
        assertEquals("Ada typed here", nameOf(store.contact(LocalBook.ID + "ada.vcf")))
    }

    @Test
    fun `a uid the account already has under another file name keeps her here too`() {
        val store = store()
        store.putContact(LocalBook.ID, "ada", "Ada typed here")
        store.upsertItem(Item("n-ada", null, Kind.NOTE, LocalBook.ID, "ada", jsonObj("title" to "what she said"), 0))
        // The same person, already on the server - stored at the name the
        // server chose, which is the server's to choose. Measured on a device:
        // `/carddav/u/work/ada.vcf` holding `uid-ada`, and the move wrote
        // `/carddav/u/work/uid-ada.vcf` beside it, so the account's book held
        // the same uid twice (#254).
        store.upsertContact(
            StoredContact(account + "whatever-the-server-called-it.vcf", account, "etag-of-ada", VCard.create("ada", "Ada from the server").write()),
        )

        val moved = store.adoptLocalInto(LocalBook.ID, account)

        assertEquals(0L, moved.contacts)
        assertEquals(0L, moved.items)
        assertEquals(1L, moved.skipped)
        // One card per uid up there, which is all a CardDAV collection can hold.
        assertEquals(1, store.contacts(account).count { VCard.parse(it.vcard).uid == "ada" })
        assertNull(store.contact(account + "ada.vcf"))
        assertEquals("Ada typed here", nameOf(store.contact(LocalBook.ID + "ada.vcf")))
        // And what was written about her stayed with her: a card that stays and
        // is emptied of its rows is a sheet that lies by omission (#132).
        assertEquals(LocalBook.ID, assertNotNull(store.item("n-ada")).book)
    }

    @Test
    fun `a card the account deleted does not keep anybody here`() {
        val store = store()
        store.putContact(LocalBook.ID, "ada", "Ada typed here")
        // Deleted up there and not yet drained: a tombstone is not somebody the
        // account has, so it is not a reason to leave her on the phone.
        store.upsertContact(
            StoredContact(account + "old-ada.vcf", account, "etag-of-ada", VCard.create("ada", "Ada").write(), deleted = true),
        )

        val moved = store.adoptLocalInto(LocalBook.ID, account)

        assertEquals(1L, moved.contacts)
        assertEquals(0L, moved.skipped)
        assertEquals("Ada typed here", nameOf(store.contact(account + "ada.vcf")))
        assertNull(store.contact(LocalBook.ID + "ada.vcf"))
    }

    @Test
    fun `the phone remembers it was used without an account`() {
        val store = store()
        // Nothing has happened yet, so the app has no reason to skip pairing.
        assertFalse(store.hasBook(LocalBook.ID))

        store.openBook(LocalBook.ID)
        assertTrue(store.hasBook(LocalBook.ID))

        // And it still knows after an account is connected and then dropped,
        // which is the case that matters: being sent back to a QR scanner to
        // reach a notebook that is sitting right there would be absurd.
        store.openBook(account)
        store.wipe()
        assertTrue(store.hasBook(LocalBook.ID))
        assertFalse(store.hasBook(account))
    }

    @Test
    fun `counts say what is waiting in the phone's book`() {
        val store = store()
        store.putContact(LocalBook.ID, "ada", "Ada")
        store.putContact(LocalBook.ID, "zoe", "Zoe")
        store.putNote(LocalBook.ID, "n-1", "first")

        assertEquals(2L to 1L, store.localCounts(LocalBook.ID))
    }
}
