package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An edit written with no network, on a row deleted elsewhere (#142).
 *
 * Measured before the fix, module transport:
 *
 * ```
 * written offline     = lo que escribi sin red / media hora de notas
 * queue               = [Update]
 *   -- deleted in the web app, then one sync --
 * report.lost         = 0
 * the row afterwards  = []
 * queue afterwards    = 0
 * anything at all     = 0 items, 0 ops
 * ```
 *
 * `report.lost` is `lostToServerDelete`, the field written for telling
 * somebody: zero, because the push answers the 404 before the pull that
 * counted, and read by nothing anywhere in the app regardless.
 *
 * Both halves of a sync can meet the row, so both are here.
 */
class UnsentEditSurvivesTest {
    private val book = "/carddav/ana/contacts/"
    private val store = MemoryStore()
    private val server = FakePrm()
    private var ids = 0
    private var clock = 1000L
    private val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
    private val sync = PrmSync(server, store, { "L${++ids}" }, { clock++ })

    /** A row on both sides, then edited here with no network. */
    private fun editedOffline(title: String = "lo que escribi sin red"): Pair<Long, Item> {
        val id = server.serverWrite(Kind.NOTE, book, "uid-1", jsonObj("title" to "lo que habia", "body" to ""))
        runSync { sync.sync(book) }
        val row = store.items(book).single()
        server.offline = true
        crm.update(row.localId, jsonObj("title" to title, "body" to "media hora de notas"))
        server.offline = false
        return id to store.items(book).single()
    }

    @Test
    fun `the push meets the delete and keeps what was written`() {
        val (id, edited) = editedOffline()
        server.serverDelete(id)

        runSync { sync.sync(book) }

        val row = store.item(edited.localId)
        assertNotNull(row, "half an hour of writing is not a thing to throw away")
        assertEquals("lo que escribi sin red", row.data.string("title"))
        assertEquals("media hora de notas", row.data.string("body"))
        assertEquals(null, row.remoteId, "what it named is not there any more")
        assertEquals(listOf<String>("Create"), store.ops.map { it::class.simpleName })
    }

    @Test
    fun `the pull meets the delete and keeps what was written`() {
        // The push stops at the first status that is nobody's fault - a 403,
        // say, on an earlier op - and the pull runs anyway. It used to delete
        // the row and count it as lost; now it is the same answer as the push.
        val (id, edited) = editedOffline()
        server.serverDelete(id)
        server.reject = { _, _ -> 403 }

        runSync { sync.sync(book) }

        val row = store.item(edited.localId)
        assertNotNull(row)
        assertEquals("lo que escribi sin red", row.data.string("title"))
        assertEquals(null, row.remoteId)
        assertEquals(listOf<String>("Create"), store.ops.map { it::class.simpleName })
    }

    @Test
    fun `the row offered again is the one the server ends up with`() {
        val (id, edited) = editedOffline()
        server.serverDelete(id)

        runSync { sync.sync(book) }
        runSync { sync.sync(book) }

        val row = store.item(edited.localId)
        assertNotNull(row)
        assertNotNull(row.remoteId, "on the server again")
        assertTrue(store.ops.isEmpty())
        assertEquals(
            listOf("lo que escribi sin red"),
            server.rows.values.map { it.data.string("title") },
            "once, and it is the edit",
        )
    }

    @Test
    fun `the create it sends does not carry the dead row's id`() {
        // The module names rows with numbers it hands out. A create carrying
        // the id of a row that has been deleted is asking the server to do
        // something with a name that is not this row's to give.
        val (id, edited) = editedOffline()
        server.serverDelete(id)

        runSync { sync.sync(book) }

        val queued = store.ops.single() as PendingOp.Create
        assertEquals(edited.localId, queued.localId)
        assertNull(queued.input["id"], "no dead id in the input")
        assertEquals(book, queued.book)
        assertEquals("uid-1", queued.contact, "still the same person's row")
    }

    @Test
    fun `a row with nothing queued against it is still deleted`() {
        // The delete only loses to an edit nobody has seen. Without one it
        // wins, which is most of the time and has to keep working.
        val id = server.serverWrite(Kind.NOTE, book, "uid-1", jsonObj("title" to "escrita en la web", "body" to ""))
        runSync { sync.sync(book) }
        val row = store.items(book).single()

        server.serverDelete(id)
        runSync { sync.sync(book) }

        assertNull(store.item(row.localId))
        assertTrue(store.ops.isEmpty())
    }

    @Test
    fun `a reminder dismissed offline survives the same way`() {
        // A dismiss is an edit like any other - it moves `next_at` - and it
        // goes through the same 404. The row it advanced is still worth
        // keeping.
        val id = server.serverWrite(
            Kind.REMINDER, book, "uid-1",
            jsonObj("title" to "llamar a Ada", "frequency" to "yearly", "recur_every" to 1, "month" to 12, "day" to 19, "year" to null),
        )
        runSync { sync.sync(book) }
        val row = store.items(book).single()
        crm.dismissReminder(row.localId, CivilDate(2026, 12, 22))
        server.serverDelete(id)

        runSync { sync.sync(book) }

        val after = store.item(row.localId)
        assertNotNull(after, "the reminder is not deleted by having been done")
        assertEquals("llamar a Ada", after.data.string("title"))
        assertEquals(listOf<String>("Create"), store.ops.map { it::class.simpleName })
    }

    @Test
    fun `a delete never offers the row again, even with the row still here`() {
        // Built by hand, because `Crm.delete` removes the row and queues the
        // delete together, so the two do not normally coexist - which is also
        // why dropping the guard in the push changed nothing any test could
        // see. The rule is worth stating on its own: bringing back a row
        // somebody asked to delete would be a worse bug than the one this
        // fixed, and it is one line away.
        val id = server.serverWrite(Kind.NOTE, book, "uid-1", jsonObj("title" to "fuera", "body" to ""))
        runSync { sync.sync(book) }
        val row = store.items(book).single()
        server.serverDelete(id)
        store.enqueue(PendingOp.Delete(store.nextOpId(), row.localId, Kind.NOTE, "$id", book))

        runSync { sync.sync(book) }

        assertTrue(store.ops.none { it is PendingOp.Create }, "nothing is offered again")
        assertNull(store.item(row.localId), "and it stays deleted")
    }

    @Test
    fun `a delete queued here against a row already deleted there is just done`() {
        val id = server.serverWrite(Kind.NOTE, book, "uid-1", jsonObj("title" to "fuera", "body" to ""))
        runSync { sync.sync(book) }
        val row = store.items(book).single()

        server.offline = true
        crm.delete(row.localId)
        server.offline = false
        server.serverDelete(id)

        runSync { sync.sync(book) }

        assertNull(store.item(row.localId), "deleting it twice is still deleting it")
        assertTrue(store.ops.isEmpty(), "and nothing is queued to bring it back")
    }
}
