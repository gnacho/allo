package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BOOK = "/carddav/ana/contacts/"

/**
 * What is left of a row the server refused (#138).
 *
 * Dropping the op is right: a refusal of the content - 400, 409, 422 - would be
 * refused again for ever, and a queue that never empties is its own bug. What
 * went with it was the row, which is what somebody typed and which the phone
 * was the only copy of. Measured before the fix, one note written offline
 * against a server answering 400:
 *
 * ```
 * written                      = "lo unico que escribi"
 * report.rejected              = 1 [(400, rejected)]
 * the row afterwards           = null
 * queue afterwards             = 0
 * second sync -> rejected      = 0
 * anything left to find it by  = 0 items, 0 ops
 * ```
 *
 * The only trace was `sync.rejected`: in memory, recomputed per run, and a
 * count with no way to see what it counted. A sync running in the background
 * could therefore throw away a note and leave nothing behind.
 *
 * So these tests are mostly about what is still there, and about the way back:
 * editing a refused row offers it again.
 */
class RejectedRowsStayTest {
    private val store = MemoryStore()
    private val server = FakePrm()
    private var ids = 0
    private var clock = 1000L
    private val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
    private val sync = PrmSync(server, store, { "L${++ids}" }, { clock++ })

    private fun note(body: String) = crm.create(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to body))

    @Test
    fun `a refused create keeps the row somebody wrote`() {
        val row = note("lo unico que escribi")

        server.reject = { _, _ -> 400 }
        val report = runSync { sync.sync(BOOK) }

        assertEquals(1, report.rejected.size, "the server did refuse it")
        val after = assertNotNull(store.item(row.localId), "the row somebody wrote")
        assertEquals("lo unico que escribi", after.data.string("body"), "word for word")
        // The op is gone, which is the half that was already right.
        assertEquals(0, store.ops.size, "nothing queued to be refused again")
    }

    @Test
    fun `the row says the server refused it, and what it said`() {
        val row = note("refused")

        server.reject = { _, _ -> 422 }
        runSync { sync.sync(BOOK) }

        val after = assertNotNull(store.item(row.localId))
        assertTrue(after.rejected, "marked")
        assertEquals(422, after.rejectedStatus, "the status, for a screen that has to say something true")
        assertEquals("rejected", after.rejectedReason, "and the server's own words")
        assertNotNull(after.rejectedAt, "stamped")
    }

    @Test
    fun `a refused row is not waiting to send`() {
        val row = note("refused")

        server.reject = { _, _ -> 400 }
        runSync { sync.sync(BOOK) }

        // "not synced" reads as "give it a minute". Nothing is going to carry
        // this anywhere until somebody changes it.
        assertFalse(assertNotNull(store.item(row.localId)).waitingToSend, "not pending, refused")
    }

    @Test
    fun `the next sync does not clear the only trace of it`() {
        val row = note("refused")
        server.reject = { _, _ -> 400 }
        runSync { sync.sync(BOOK) }

        // The server is fine again, and nothing is queued: the old counter
        // went back to zero here and the row had already been deleted.
        server.reject = null
        val second = runSync { sync.sync(BOOK) }

        assertEquals(0, second.rejected.size, "nothing was refused in this run, which is true")
        val after = assertNotNull(store.item(row.localId), "and the row is still here")
        assertTrue(after.rejected, "still marked, because nobody has dealt with it")
        assertEquals(listOf(row.localId), store.rejectedItems().map { it.localId }, "and findable")
    }

    @Test
    fun `editing a refused row offers it again`() {
        val row = note("what the server would not take")
        server.reject = { _, _ -> 400 }
        runSync { sync.sync(BOOK) }

        crm.update(row.localId, jsonObj("body" to "something it will"))

        val after = assertNotNull(store.item(row.localId))
        assertFalse(after.rejected, "the refusal was about what it said, and it no longer says it")
        assertNull(after.rejectedStatus)
        assertNull(after.rejectedReason)
        // A create, not an update: nothing of this row ever reached the
        // server, so there is nothing there to update.
        val op = assertNotNull(store.ops.singleOrNull(), "one op")
        assertTrue(op is PendingOp.Create, "queued as a create, got ${op::class.simpleName}")
    }

    @Test
    fun `and then it goes, like anything else that was waiting`() {
        val row = note("first try")
        server.reject = { _, _ -> 400 }
        runSync { sync.sync(BOOK) }

        server.reject = null
        crm.update(row.localId, jsonObj("body" to "second try"))
        runSync { sync.sync(BOOK) }

        val after = assertNotNull(store.item(row.localId))
        assertNotNull(after.remoteId, "on the server now")
        assertFalse(after.rejected, "and not marked")
        assertEquals(0, store.ops.size, "queue empty")
        assertEquals(emptyList(), store.rejectedItems(), "nothing left to deal with")
    }

    @Test
    fun `deleting a refused row is the other way out`() {
        val row = note("not worth keeping")
        server.reject = { _, _ -> 400 }
        runSync { sync.sync(BOOK) }

        crm.delete(row.localId)

        assertNull(store.item(row.localId), "gone, because somebody said so")
        // Nothing to tell the server about: it never had it.
        assertEquals(0, store.ops.size, "and no delete queued for a row the server never took")
    }

    @Test
    fun `a refusal in one book does not mark another book's rows`() {
        val other = "/carddav/ana/work/"
        val mine = note("refused")
        val theirs = crm.create(Kind.NOTE, other, "uid-2", jsonObj("body" to "fine"))

        server.reject = { _, input -> if (input.string("body") == "refused") 400 else null }
        runSync { sync.sync(BOOK) }
        runSync { sync.sync(other) }

        assertTrue(assertNotNull(store.item(mine.localId)).rejected)
        assertFalse(assertNotNull(store.item(theirs.localId)).rejected, "the other book's row is fine")
        assertEquals(listOf(mine.localId), store.rejectedItems().map { it.localId })
    }

    @Test
    fun `a refused edit rereads the book and is marked all the same`() {
        // This read "rather than marking the row" when #138 wrote it, on the
        // grounds that there was nothing of somebody's to keep because the
        // server has the row. #234 settled that there is: the words they typed
        // and the server would not take, which live nowhere else.
        //
        // It stayed green across that change because the bug kept it green -
        // the push marked the row and the pull in the same run built it again
        // out of the server's answer, which carries no refusal (#270). So the
        // one test positioned to catch it was asserting it instead, while
        // `RefusedEditKeepsWhatWasWrittenTest` asserted the opposite one layer
        // down, where the pull never runs.
        //
        // The server's version winning in `data` has not changed and is still
        // asserted below. What is kept is the mark and the wording.
        val row = note("sent fine")
        runSync { sync.sync(BOOK) }
        assertNotNull(assertNotNull(store.item(row.localId)).remoteId, "on the server")

        server.reject = { _, _ -> 400 }
        crm.update(row.localId, jsonObj("body" to "refused edit"))
        runSync { sync.sync(BOOK) }

        val after = assertNotNull(store.item(row.localId))
        assertTrue(after.rejected, "marked, and the re-read does not undo that")
        assertEquals("refused edit", after.rejectedInput?.string("body"), "the only copy of what was typed")
        assertEquals(listOf(row.localId), store.rejectedItems().map { it.localId }, "and somebody can find it")
        // Read again from the start, so the refused edit is off the screen and
        // what the server holds is what is shown.
        assertEquals("sent fine", after.data.string("body"), "the server's version is back")
    }
}
