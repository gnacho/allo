package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val BOOK = "/carddav/ana/contacts/"

/**
 * What the outbox does with a server that says no, which is a different
 * question from what it does with a server that says no *to this row*.
 *
 * Two bugs lived here. #88's: a 404 read as "the row is gone" when it meant "a
 * directory is missing", which deleted two rows against a real server. And
 * #91/#92, found by auditing for more of the same: a 404 read as "the row is
 * gone" when it meant "the module is gone", and every other 4xx read as "this
 * will never be accepted" when it meant "not now".
 *
 * Both survived because the suite asserted on what came back - `report.sent`,
 * `report.rejected.size` - and never on what was still there afterwards. So
 * these tests mostly assert that things did *not* happen.
 */
class OutboxErrorsTest {
    private val store = MemoryStore()
    private val server = FakePrm()
    private var ids = 0
    private var clock = 1000L
    private val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
    private val sync = PrmSync(server, store, { "L${++ids}" }, { clock++ })

    private fun note(body: String) = crm.create(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to body))

    // --- #91: a 404 that is not about a row ---------------------------------

    @Test
    fun aCreateRefusedWith404KeepsItsRow() {
        val row = note("the module answered 404")

        server.reject = { _, _ -> 404 }
        val report = runSync { sync.sync(BOOK) }

        // A create POSTs to a collection. Nothing in that request names this
        // row, so a 404 cannot be about it - and it certainly is not grounds
        // for deleting the only copy of what somebody typed.
        assertNotNull(store.item(row.localId), "the row somebody wrote")
        assertEquals(1, store.ops.size, "still queued, to be sent when the module is back")
        assertTrue(report.offline, "and the run did not count as finished")
    }

    @Test
    fun aModuleThatWentAwayDeletesNothing() {
        // Three rows the phone has never managed to send, and a server whose
        // `prm` app has been disabled: every path answers 404.
        val rows = listOf(note("one"), note("two"), note("three"))
        server.moduleGone = true

        // The push leaves everything queued, and then the pull's own 404
        // comes out to be reported: a module that is not there is a server to
        // fix, and the screen says "server 404". What it is not is a reason to
        // delete anything.
        assertFailsWith<ServerException> { runSync { sync.sync(BOOK) } }

        for (r in rows) assertNotNull(store.item(r.localId), "row ${r.localId}")
        assertEquals(3, store.ops.size, "nothing dropped")
        // And the cursor is where it was: a module that is not answering has
        // not told the phone about any change.
        assertEquals(0, store.cursor(BOOK))
    }

    @Test
    fun anEditRefusedWith404OffersTheRowAgain() {
        // The other half of #91, which must keep working: an update *does* put
        // the row's id in the path, so a 404 there is the row having been
        // deleted on the server. What used to happen then was that the local
        // row went with it, edit and all - measured as `0 items, 0 ops` with
        // half an hour of writing in them (#142).
        val id = server.serverWrite(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to "written in the web app"))
        runSync { sync.sync(BOOK) }
        val mine = store.items(BOOK).single { it.remoteId == "$id" }

        server.serverDelete(id)
        crm.update(mine.localId, jsonObj("body" to "edited on the phone"))
        store.setCursor(BOOK, 0)   // as if the delete had not been read yet
        runSync { sync.sync(BOOK) }

        // The edit is still here, under no remote id, queued as a create - and
        // the pull that read the delete in the same run did not take it back,
        // because there is nothing left matching the id it named.
        val row = store.item(mine.localId)
        assertNotNull(row, "the edit is not thrown away")
        assertEquals("edited on the phone", row.data.string("body"))
        assertEquals(null, row.remoteId)
        assertEquals(listOf<String>("Create"), store.ops.map { it::class.simpleName })
    }

    @Test
    fun theRowItOffersAgainIsTheOneTheServerTakes() {
        // And the create that follows lands, so somebody who looks a minute
        // later sees a row that is on the server again rather than one stuck
        // saying it is waiting.
        val id = server.serverWrite(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to "written in the web app"))
        runSync { sync.sync(BOOK) }
        val mine = store.items(BOOK).single { it.remoteId == "$id" }

        server.serverDelete(id)
        crm.update(mine.localId, jsonObj("body" to "edited on the phone"))
        runSync { sync.sync(BOOK) }
        runSync { sync.sync(BOOK) }

        val row = store.item(mine.localId)
        assertNotNull(row)
        assertNotNull(row.remoteId, "on the server again")
        assertEquals("edited on the phone", row.data.string("body"))
        assertTrue(store.ops.isEmpty(), "nothing left queued")
        assertEquals(
            listOf("edited on the phone"),
            server.rows.values.map { it.data.string("body") },
            "and it is the edit that is up there, once",
        )
    }

    // --- #92: a 4xx that is not about the content ---------------------------

    @Test
    fun aRevokedTokenKeepsTheQueueAndReachesTheScreen() {
        val row = note("written just before the token was revoked")
        server.reject = { _, _ -> 401 }

        // It propagates rather than being folded into the report: 401 is the
        // one status with a screen of its own, and `Ocrm.syncNow` turns it into
        // `error = "unauthorized"`. Swallowed, the phone reported a sync that
        // had gone fine and had thrown away what it was carrying.
        val e = assertFailsWith<ServerException> { runSync { sync.sync(BOOK) } }
        assertEquals(401, e.status)

        assertNotNull(store.item(row.localId))
        assertEquals(1, store.ops.size)
    }

    @Test
    fun theStatusesThatMeanNotNowLeaveTheQueueAlone() {
        // None of these is the server refusing what the op carried, so none of
        // them is grounds for dropping it.
        for (status in listOf(403, 423, 429, 507)) {
            val fresh = MemoryStore()
            val freshServer = FakePrm()
            val freshCrm = Crm(fresh, { "L${++ids}" }, { clock++ }, Zone.UTC)
            val freshSync = PrmSync(freshServer, fresh, { "L${++ids}" }, { clock++ })
            val row = freshCrm.create(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to "x"))

            freshServer.reject = { _, _ -> status }
            val report = runSync { freshSync.sync(BOOK) }

            assertNotNull(fresh.item(row.localId), "row survives $status")
            assertEquals(1, fresh.ops.size, "op survives $status")
            assertTrue(report.offline, "run incomplete on $status")
            assertEquals(0, report.rejected.size, "$status is not a rejection")
        }
    }

    @Test
    fun aRefusalOfTheContentItselfIsStillDropped() {
        // The behaviour that must not regress while fixing the rest: a 400 is
        // the server saying this row is not acceptable, and it will say so
        // every time. Keeping it queued would be a sync that never finishes.
        //
        // The op goes; the row does not, since #138. It used to go too, which
        // meant a background sync could throw away what somebody had typed and
        // leave a counter behind - see RejectedRowsStayTest.
        val row = note("something the server will not take")
        server.reject = { _, _ -> 400 }

        val report = runSync { sync.sync(BOOK) }

        assertEquals(0, store.ops.size, "not queued to be refused again")
        assertNotNull(store.item(row.localId), "but the row somebody wrote is still here")
        assertEquals(1, report.rejected.size, "and it is reported, not silent")
        assertEquals(400, report.rejected.single().status)
    }

    @Test
    fun oneBadStatusDoesNotTakeTheRestOfTheQueueWithIt() {
        // A queue of three against a locked server. Before, each one was
        // dropped in turn, so one 423 cost everything waiting behind it.
        val rows = listOf(note("one"), note("two"), note("three"))
        // Counted in `reject` itself: the fake records a call only once it has
        // decided to answer, so a refused create never reaches `calls`.
        var asked = 0
        server.reject = { _, _ -> asked++; 423 }

        runSync { sync.sync(BOOK) }

        assertEquals(3, store.ops.size)
        for (r in rows) assertNotNull(store.item(r.localId))
        // It stops at the first one rather than asking twice more: the server
        // is in a state the next op cannot improve.
        assertEquals(1, asked)
    }
}
