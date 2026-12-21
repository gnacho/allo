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
import kotlin.test.assertTrue

/**
 * Deleting several people at once (#118).
 *
 * The point of the bulk path is that it is not a second path: the tombstones
 * and the pending operations have to be the ones the sync already knows how to
 * send, and the mirror in the phone's address book reads [Ocrm.allVCards] and
 * so has to see them gone without being told.
 */
class DeleteManyTest {
    private val account = "/carddav/u/work/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(db, Secret(ConnectionCode.encode(connection)), HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), allowHttp = true)

    private fun card(uid: String, name: String) =
        store.upsertContact(StoredContact("$account$uid.vcf", account, "\"e1\"", VCard.create(uid, name).write()))

    /** Four people in the account, one of them with a note and a task. */
    private fun fourInTheAccount() {
        o.useWithoutAccount()
        for ((uid, name) in listOf("uid-ada" to "Ada Lovelace", "uid-byron" to "Lord Byron", "uid-hedy" to "Hedy Lamarr", "uid-zoe" to "Zoe Keeper")) {
            card(uid, name)
        }
        o.selectBook(account)
        o.add(Kind.NOTE, "uid-byron", jsonObj("title" to "Una nota suya"))
        o.add(Kind.TASK, "uid-byron", jsonObj("title" to "Algo pendiente"))
        // As if a sync had already written them: a row the server has never
        // heard of leaves without anything being queued, and the queue is what
        // this is about.
        o.itemsOf("uid-byron").forEach { store.upsertItem(it.copy(remoteId = "byron/${it.localId}.json")) }
        store.pendingOps().forEach { store.removeOp(it.opId) }
    }

    @Test
    fun `three go and the fourth stays`() {
        fourInTheAccount()
        val going = o.contactList().filter { it.name != "Zoe Keeper" }.map { it.href }

        assertEquals(3, o.deleteContacts(going))

        assertEquals(listOf("Zoe Keeper"), o.contactList().map { it.name })
    }

    @Test
    fun `what was written about them goes too`() {
        fourInTheAccount()
        val byron = o.contactList().single { it.name == "Lord Byron" }
        assertEquals(2, o.itemsOf("uid-byron").size, "set up wrong: he has nothing to lose")

        o.deleteContacts(listOf(byron.href))

        assertEquals(emptyList(), o.itemsOf("uid-byron"))
        assertEquals(emptyList(), o.orphans(), "and not left behind as somebody else's problem")
    }

    @Test
    fun `the server is told the way a single delete tells it`() {
        // Not a shortcut: a card leaves as a tombstone - `deleted = true`,
        // still in the table until the sync has written it - and its rows leave
        // as the ordinary queued deletes. Both are what the sync knows.
        fourInTheAccount()
        val going = o.contactList().filter { it.name != "Zoe Keeper" }.map { it.href }

        o.deleteContacts(going)

        assertEquals(going.size, going.count { store.contact(it)?.deleted == true }, "a tombstone each")
        assertEquals(
            2,
            store.pendingOps().count { it is club.cloudless.allo.core.PendingOp.Delete },
            "and his note and his task queued: ${store.pendingOps()}",
        )
    }

    @Test
    fun `the mirror sees them gone without being told`() {
        fourInTheAccount()
        val going = o.contactList().filter { it.name != "Zoe Keeper" }.map { it.href }

        o.deleteContacts(going)

        assertEquals(listOf("Zoe Keeper"), o.allVCards().map { VCard.parse(it).formattedName })
    }

    @Test
    fun `deleting twenty people redraws once`() {
        // A list that redraws between each deletion is a list whose rows move
        // under the finger still on it.
        o.useWithoutAccount()
        repeat(20) { card("uid-$it", "Person $it") }
        o.selectBook(account)
        val before = o.version.value

        o.deleteContacts(o.contactList().map { it.href })

        assertEquals(before + 1, o.version.value)
        assertEquals(emptyList(), o.contactList())
    }

    @Test
    fun `a card that has gone meanwhile is not an error`() {
        // Between picking somebody and confirming, a sync can take them away.
        fourInTheAccount()
        val going = o.contactList().map { it.href }
        o.deleteContact(going.first())

        assertEquals(going.size - 1, o.deleteContacts(going))
    }

    @Test
    fun `an empty selection does nothing at all`() {
        fourInTheAccount()
        val before = o.version.value

        assertEquals(0, o.deleteContacts(emptyList()))

        assertEquals(before, o.version.value, "not even a redraw")
        assertEquals(4, o.contactList().size)
    }

    @Test
    fun `deleting from the phone's own book queues nothing to send`() {
        // The phone's own book is not anybody's server, and the confirmation
        // says so; this is the half of that claim the app controls.
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        o.newContact("Otra Persona")

        o.add(Kind.NOTE, o.contactList().first().uid, jsonObj("title" to "Nada que enviar"))
        store.pendingOps().forEach { store.removeOp(it.opId) }

        assertEquals(2, o.deleteContacts(o.contactList().map { it.href }))

        assertEquals(emptyList(), store.pendingOps(), "nothing local is ever sent")
        assertEquals(emptyList(), o.contactList())
        assertEquals(emptyList(), o.allVCards(), "and the mirror has nobody left to show")
    }
}
