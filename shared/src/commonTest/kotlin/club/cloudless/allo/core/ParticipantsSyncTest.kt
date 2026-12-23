package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BOOK = "/carddav/ana/contacts/"
private const val BASE = "/remote.php/dav/files/me/.allo/"

/**
 * The guest list across both transports (#59): the module stores what it was
 * given, an older server's silence is believed rather than fought, and the
 * file transport carries the field for free.
 */
class ParticipantsSyncTest {
    private fun lunch(crm: Crm) = crm.create(
        Kind.ACTIVITY, BOOK, "uid-ada",
        jsonObj("summary" to "lunch", "happened_at" to 1000L, "participants" to listOf("uid-ada", "uid-bob", "uid-carol")),
    )

    @Test
    fun `the module stores the guests it was given`() {
        val store = MemoryStore()
        val server = FakePrm()
        var ids = 0
        var clock = 1000L
        val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
        val sync = PrmSync(server, store, { "L${++ids}" }, { clock++ })
        val made = lunch(crm)

        runSync { sync.sync(BOOK) }

        val stored = store.item(made.localId)!!
        assertEquals(setOf("uid-ada", "uid-bob", "uid-carol"), Participants.of(stored.data, "uid-ada"))
        assertTrue(store.ops.isEmpty())
    }

    @Test
    fun `an older server dropping the guests is believed and not re-sent`() {
        val store = MemoryStore()
        val server = FakePrm()
        server.dropParticipants = true
        var ids = 0
        var clock = 1000L
        val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
        val sync = PrmSync(server, store, { "L${++ids}" }, { clock++ })
        val made = lunch(crm)

        runSync { sync.sync(BOOK) }

        val stored = store.item(made.localId)!!
        assertNull(stored.data.array("participants"), "the phone keeps what the server said")
        assertEquals(setOf("uid-ada"), Participants.of(stored.data, "uid-ada"), "and reads it back as owner-only")
        assertTrue(store.ops.isEmpty(), "the op is gone, so nothing loops re-sending")
        assertEquals(1, server.calls.count { it == "create activity" }, "exactly one create")
    }

    @Test
    fun `the file transport carries the guests`() {
        val store = MemoryStore()
        val server = FakeFiles()
        var ids = 0
        var clock = 1000L
        val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
        val sync = FileSync(server, store, BASE) { clock++ }
        lunch(crm)

        runSync { sync.sync(BOOK) }

        val file = server.fileNames().single()
        val parsed = Json.parseObject(server.body(file)!!)
        assertEquals(
            listOf("uid-ada", "uid-bob", "uid-carol"),
            parsed.array("participants")!!.map { (it as JsonValue.Str).value },
        )
    }
}
