package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LifeEvents
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a deleted person leaves inside the two kinds that name people instead
 * of belonging to them (#147).
 *
 * Measured before the fix, real SQLite, a wedding with Ada and Byron at it, an
 * event only Ada was at, and an entry naming them both - with Ada deleted here
 * and Byron's card deleted in another client:
 *
 * ```
 * events   = [[uid-ada, uid-byron], [uid-ada]]
 * entries  = [[uid-ada, uid-byron]]
 * orphans  = []
 * onScreen = [(LIFE_EVENT, [uid-ada, uid-byron]), (LIFE_EVENT, [uid-ada]), (JOURNAL_ENTRY, [uid-ada, uid-byron])]
 * ```
 *
 * Nothing on the phone could see any of it - both screens drop a UID that
 * resolves to nobody - and nothing on the phone could tidy it either, while
 * `orphans/scan` counts a participant and a mention as state held for a
 * contact and reports the book as dirty for ever.
 */
class MendRefsTest {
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

    private fun card(uid: String, name: String, book: String = account) =
        store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", VCard.create(uid, name).write()))

    private fun wedding(vararg who: LifeEvents.Participant) = o.add(
        Kind.LIFE_EVENT, null,
        LifeEvents.input("married", 1835, 7, 8, "La boda", "", "", who.toList()),
    )

    private fun guest(uid: String) = LifeEvents.Participant(uid, null, null)

    private fun entry(vararg mentions: String) =
        o.add(Kind.JOURNAL_ENTRY, null, Journal.input(2026, 12, 22, "Un dia", "Lo que pasó", "good", mentions.toList()))

    private fun guests() = o.itemsOfKind(Kind.LIFE_EVENT).map { e -> LifeEvents.participantsOf(e.data).map { it.contact } }

    private fun mentions() = o.itemsOfKind(Kind.JOURNAL_ENTRY).map { Journal.mentionsOf(it.data) }

    @Test
    fun `deleting somebody takes their name out of the rows that hold it`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-byron", "Lord Byron")
        o.selectBook(account)
        wedding(guest("uid-ada"), guest("uid-byron"))
        entry("uid-ada", "uid-byron")

        o.deleteContact("${account}uid-ada.vcf")

        assertEquals(listOf(listOf("uid-byron")), guests(), "the wedding happened, with one fewer name")
        assertEquals(listOf(listOf("uid-byron")), mentions(), "and the diary keeps its day")
        assertTrue(
            o.allItemsEverywhere().none { i -> "uid-ada" in Feed.peopleIn(i) },
            "nothing anywhere still names her",
        )
    }

    @Test
    fun `the mend is queued for the server, or the next pull brings the name back`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-byron", "Lord Byron")
        o.selectBook(account)
        val party = wedding(guest("uid-ada"), guest("uid-byron"))
        val day = entry("uid-ada")
        // Both already accepted once, so the mend is an update rather than a
        // change to a create that has not left yet.
        for (id in listOf(party.localId, day.localId)) {
            store.upsertItem(store.item(id)!!.copy(remoteId = "r-$id"))
            store.pendingOps().filter { it.localId == id }.forEach { store.removeOp(it.opId) }
        }

        o.deleteContact("${account}uid-ada.vcf")

        assertEquals(
            listOf("update" to Kind.LIFE_EVENT, "update" to Kind.JOURNAL_ENTRY),
            db.ocrmQueries.pendingOps().executeAsList().map { it.type to Kind.fromWire(it.kind) },
        )
        val sent = store.pendingOps().filterIsInstance<club.cloudless.allo.core.PendingOp.Update>()
        assertEquals(
            listOf(listOf("uid-byron"), emptyList()),
            sent.map { op ->
                LifeEvents.participantsOf(op.input).mapNotNull { it.contact }.ifEmpty { Journal.mentionsOf(op.input) }
            },
            "what the server is told, not just what the phone shows",
        )
    }

    @Test
    fun `an event with nobody left at it is offered rather than swept`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-byron", "Lord Byron")
        o.selectBook(account)
        wedding(guest("uid-ada"))

        o.deleteContact("${account}uid-ada.vcf")

        // Not mended into an empty guest list, which the module refuses, and
        // not deleted behind somebody's back either: an event is something
        // that was written, and the review exists to say what is about to go.
        assertEquals(listOf(Kind.LIFE_EVENT), o.orphansEverywhere().map { it.kind })
        assertEquals(emptyList(), guests(), "hidden from the screens meanwhile")
        assertEquals(1, db.ocrmQueries.itemsOfKind(account, Kind.LIFE_EVENT.wire).executeAsList().size)

        o.removeOrphans()

        assertEquals(emptyList(), db.ocrmQueries.itemsOfKind(account, Kind.LIFE_EVENT.wire).executeAsList())
    }

    @Test
    fun `a name written in rather than picked is left alone`() {
        card("uid-byron", "Lord Byron")
        o.selectBook(account)
        wedding(LifeEvents.Participant(null, "Alex", "witness"), guest("uid-byron"))

        assertEquals(0, o.mendRefs(), "a written name is not a reference and cannot go stale")
        assertEquals(listOf(listOf(null, "uid-byron")), guests())
    }

    @Test
    fun `somebody in another book is not somebody who is gone`() {
        // #133's shape for a guest list: her card in the phone's own book, the
        // event in the account. Judged against one book she is not in it, and
        // the mend would have taken a living guest off the list.
        o.useWithoutAccount()
        val bea = o.newContact("Bea Solo")
        val beaUid = VCard.parse(bea.vcard).uid!!
        card("uid-byron", "Lord Byron")
        o.selectBook(account)
        wedding(guest(beaUid), guest("uid-byron"))

        assertEquals(0, o.mendRefs())
        assertEquals(listOf(listOf(beaUid, "uid-byron")), guests())
        assertEquals(emptyList(), o.orphansEverywhere())
    }

    @Test
    fun `an address book that came back empty mends nothing`() {
        // The one input that must never be read as "everybody is gone", for
        // the reason the orphan review refuses it too: this writes.
        o.selectBook(account)
        wedding(guest("uid-ada"), guest("uid-byron"))
        entry("uid-ada")

        assertEquals(0, o.mendRefs())
        assertEquals(listOf(listOf("uid-ada", "uid-byron")), guests())
        assertEquals(listOf(listOf("uid-ada")), mentions())
    }

    @Test
    fun `the mend reaches every book, not the open one`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-byron", "Lord Byron")
        card("uid-bea", "Bea Solo", book = LocalBook.ID)
        o.selectBook(LocalBook.ID)
        entry("uid-ada", "uid-bea")
        o.selectBook(account)
        wedding(guest("uid-ada"), guest("uid-byron"))

        o.deleteContact("${account}uid-ada.vcf")

        assertEquals(listOf(listOf("uid-byron")), guests())
        o.selectBook(LocalBook.ID)
        assertEquals(listOf(listOf("uid-bea")), mentions(), "the book that was not on screen")
    }

    /**
     * A second phone, with a server that answers like one, for the two tests
     * about when the mend runs rather than what it does. Its own because the
     * one above never goes near the network.
     *
     * The rows go in the phone's own book, which is not synced at all: what is
     * being measured is the moment, and a book the sync rewrites would measure
     * ContactSync instead.
     */
    private fun syncing(serverWorks: Boolean): Pair<Ocrm, SqlStore> {
        val engine = MockEngine {
            if (!serverWorks) respond("no", HttpStatusCode.InternalServerError)
            else respond(
                """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"></d:multistatus>""",
                HttpStatusCode.MultiStatus,
                headersOf("Content-Type", "application/xml"),
            )
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) }
        val fresh = OcrmDatabase(driver)
        val secret = Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(account), null)))
        return Ocrm(fresh, secret, HttpClient(engine), allowHttp = true) to SqlStore(fresh)
    }

    /** Ada and Byron married, in the phone's own book, with her card then gone. */
    private fun scene(o: Ocrm, store: SqlStore) {
        for ((uid, name) in listOf("uid-ada" to "Ada Lovelace", "uid-byron" to "Lord Byron")) {
            store.upsertContact(
                StoredContact(LocalBook.ID + uid + ".vcf", LocalBook.ID, "\"e\"", VCard.create(uid, name).write()),
            )
        }
        o.selectBook(LocalBook.ID)
        o.add(
            Kind.LIFE_EVENT, null,
            LifeEvents.input("married", 1835, 7, 8, "La boda", "", "", listOf(guest("uid-ada"), guest("uid-byron"))),
        )
        store.removeContact(LocalBook.ID + "uid-ada.vcf")
    }

    private fun Ocrm.weddingGuests() =
        itemsOfKind(Kind.LIFE_EVENT).map { e -> LifeEvents.participantsOf(e.data).map { it.contact } }

    @Test
    fun `a sync that finished mends what it found`() = runTest {
        // Which is how a phone that has been through a version without this
        // finds its own references: not only when a card has just gone.
        val (o, store) = syncing(serverWorks = true)
        scene(o, store)

        o.syncNow()

        assertEquals(listOf(listOf("uid-byron")), o.weddingGuests())
    }

    @Test
    fun `a sync that did not finish mends nothing`() = runTest {
        // The mend is judged across books, so it needs every book's cards to
        // have been read. A run that stopped half way has not read them, and
        // rewriting on what it did read would take living guests off a list.
        val (o, store) = syncing(serverWorks = false)
        scene(o, store)

        // A server answering 500 is read as being out of reach, which is
        // what a sync that stopped half way looks like from here.
        assertTrue(o.syncNow().offline)

        assertEquals(listOf(listOf("uid-ada", "uid-byron")), o.weddingGuests())
    }

    @Test
    fun `a card deleted in another client is mended by the next sync`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-byron", "Lord Byron")
        o.selectBook(account)
        wedding(guest("uid-ada"), guest("uid-byron"))
        entry("uid-ada", "uid-byron")

        // The deletion arriving by sync, which is how a phone that has been
        // through a version without this finds its references too.
        db.ocrmQueries.removeContact("${account}uid-ada.vcf")
        assertEquals(listOf(listOf("uid-ada", "uid-byron")), guests(), "nothing has looked yet")

        assertEquals(2, o.mendRefs())

        assertEquals(listOf(listOf("uid-byron")), guests())
        assertEquals(listOf(listOf("uid-byron")), mentions())
    }
}
