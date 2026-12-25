package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Cadence
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Duplicates
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LifeEvents
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Participants
import club.cloudless.allo.core.PendingOp
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.core.with
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Merging two cards for one person, against real SQLite (#338).
 *
 * The hard part the issue names is that the merged card and every row
 * pointing at the loser have to move in one step that syncs cleanly. So these
 * read what is left in the tables afterwards - the cards, the rows and the
 * outbox - because that is what the next sync will act on, and a merge that
 * looks right on screen and queues the wrong thing is how a row comes back
 * under somebody who no longer exists.
 */
class MergeDuplicatesTest {
    private val account = "/carddav/u/work/"
    private val other = "/carddav/u/family/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account, other), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private val keep = "${account}uid-keep.vcf"
    private val lose = "${account}uid-lose.vcf"

    /** A card as a sync leaves it: on the server, nothing waiting. */
    private fun card(book: String, uid: String, name: String, build: VCard.() -> Unit = {}): String {
        val c = VCard.create(uid, name).also(build)
        val local = LocalBook.isLocal(book)
        val href = "$book$uid.vcf"
        store.upsertContact(StoredContact(href, book, if (local) null else "\"e1\"", c.write(), dirty = local, isNew = local))
        return href
    }

    private var n = 0

    /** A row as a sync leaves it: with its name on the server and no op. */
    private fun synced(kind: Kind, book: String, contact: String?, vararg f: Pair<String, Any?>): Item {
        n++
        val data = jsonObj(*f).let { if (contact != null) it.with("contact", contact) else it }
        val item = Item("row-$n", "$n", kind, book, contact, data.with("id", n), 0)
        store.upsertItem(item)
        return item
    }

    /** A row written on the phone and not sent: no remote id, a create queued. */
    private fun unsent(kind: Kind, book: String, contact: String?, vararg f: Pair<String, Any?>): Item {
        n++
        val data = jsonObj(*f).let { if (contact != null) it.with("contact", contact) else it }
        val item = Item("row-$n", null, kind, book, contact, data, 0)
        store.upsertItem(item)
        store.enqueue(PendingOp.Create(store.nextOpId(), item.localId, kind, book, contact, jsonObj(*f)))
        return item
    }

    private fun twoAdas() {
        o.selectBook(account)
        card(account, "uid-keep", "Ada Lovelace") { add("TEL", "+34 600 111 222"); add("EMAIL", "ada@example.org") }
        card(account, "uid-lose", "Ada L.") {
            add("TEL", "600111222")
            add("TEL", "+34 976 000 000", listOf("TYPE" to "WORK"))
            add("EMAIL", "ada@work.example")
            set("BDAY", "18151210")
            add("X-UNKNOWN", "theirs")
            Cadence.put(this, Cadence.MONTHLY)
        }
    }

    private fun stored(href: String) = assertNotNull(store.contact(href))
    private fun rowsOf(uid: String) = store.items(account).filter { it.contact == uid }

    // --- Finding -------------------------------------------------------------

    @Test
    fun `two cards sharing a number in the open book are offered`() {
        twoAdas()
        val pair = o.duplicates().single()
        assertEquals(setOf(keep, lose), setOf(pair.a.href, pair.b.href))
    }

    @Test
    fun `a card in another book is not offered, because merging across books is a move`() {
        o.selectBook(account)
        card(account, "uid-keep", "Ada") { add("EMAIL", "ada@example.org") }
        card(other, "uid-lose", "Ada") { add("EMAIL", "ADA@example.org") }
        assertTrue(o.duplicates().isEmpty())
        assertEquals(
            Duplicates.Result.Refused(Duplicates.Refusal.OTHER_BOOK),
            o.mergeDuplicates(keep, "${other}uid-lose.vcf"),
        )
        assertFalse(stored("${other}uid-lose.vcf").deleted)
    }

    @Test
    fun `a deleted card is not offered`() {
        twoAdas()
        o.deleteContact(lose)
        assertTrue(o.duplicates().isEmpty())
    }

    // --- The card ------------------------------------------------------------

    @Test
    fun `the survivor holds both cards and is queued to be sent, the loser is queued for deletion`() {
        twoAdas()
        val r = o.mergeDuplicates(keep, lose)
        assertIs<Duplicates.Result.Merged>(r)

        val kept = stored(keep)
        val card = VCard.parse(kept.vcard)
        assertEquals(listOf("+34 600 111 222", "+34 976 000 000"), card.phones)
        assertEquals(listOf("ada@example.org", "ada@work.example"), card.emails)
        assertEquals(Triple(1815, 12, 10), card.birthday)
        assertEquals(Cadence.MONTHLY, Cadence.of(card), "the rhythm only the loser had")
        assertEquals("theirs", card.first("X-UNKNOWN")?.value, "a field this app has no screen for survives")
        assertEquals("uid-keep", card.uid)
        assertTrue(kept.dirty, "the next sync PUTs the merged card")
        assertFalse(kept.isNew, "it is an edit of the card on the server, not a new one")

        val gone = stored(lose)
        assertTrue(gone.deleted, "a tombstone, which the next sync sends as a DELETE")
        assertTrue(o.contactList().none { it.href == lose })
        assertEquals(2L, db.ocrmQueries.unsentContactCount().executeAsOne(), "one edit and one deletion waiting")
    }

    @Test
    fun `a star on either card is kept`() {
        twoAdas()
        o.setFavorite(lose, true)
        o.mergeDuplicates(keep, lose)
        assertTrue(stored(keep).favorite)
    }

    // --- The rows ------------------------------------------------------------

    @Test
    fun `every kind of row filed under the loser moves, as a delete and a create`() {
        twoAdas()
        val kinds = listOf(Kind.NOTE, Kind.DATE, Kind.REMINDER, Kind.ACTIVITY, Kind.TASK, Kind.GIFT, Kind.DEBT, Kind.PET)
        val old = kinds.map { synced(it, account, "uid-lose", "body" to it.wire) }
        val mine = synced(Kind.NOTE, account, "uid-keep", "body" to "already hers")

        val r = assertIs<Duplicates.Result.Merged>(o.mergeDuplicates(keep, lose))
        assertEquals(kinds.size, r.moved)

        assertTrue(rowsOf("uid-lose").isEmpty(), "nothing is left under the loser")
        val now = rowsOf("uid-keep")
        assertEquals((kinds + Kind.NOTE).sortedBy { it.name }, now.map { it.kind }.sortedBy { it.name })
        assertTrue(old.none { o -> now.any { it.localId == o.localId } }, "moved rows are new rows")
        assertEquals(mine, store.item(mine.localId), "her own rows are not touched")

        val ops = store.pendingOps()
        val deletes = ops.filterIsInstance<PendingOp.Delete>()
        val creates = ops.filterIsInstance<PendingOp.Create>()
        assertEquals(old.map { it.remoteId }.toSet(), deletes.map { it.remoteId }.toSet(), "each old row is deleted on the server")
        assertTrue(deletes.all { it.book == account })
        assertEquals(kinds.size, creates.size)
        assertTrue(creates.all { it.contact == "uid-keep" && it.book == account })
        assertTrue(creates.all { it.input["id"] == null }, "a create never carries the old row's server id")
        for (row in now.filter { it.localId != mine.localId }) {
            assertNull(row.remoteId)
            assertEquals("uid-keep", row.data.string("contact"))
            assertEquals(row.kind.wire, row.data.string("body"), "what was written travels with it")
        }
    }

    @Test
    fun `deleting a moved row afterwards still deletes the old one on the server`() {
        twoAdas()
        synced(Kind.NOTE, account, "uid-lose", "body" to "x")
        o.mergeDuplicates(keep, lose)
        val moved = rowsOf("uid-keep").single()

        o.remove(moved.localId)

        val ops = store.pendingOps()
        assertEquals(listOf("1"), ops.filterIsInstance<PendingOp.Delete>().map { it.remoteId }, "the old row's delete is still queued")
        assertTrue(ops.filterIsInstance<PendingOp.Create>().isEmpty(), "and the new row's create went with it")
    }

    @Test
    fun `a relationship pointing at the loser points at the survivor`() {
        twoAdas()
        card(account, "uid-bea", "Bea")
        val rel = synced(Kind.RELATIONSHIP, account, "uid-bea", "other" to "uid-lose", "type" to "friend")

        o.mergeDuplicates(keep, lose)

        val now = store.items(account).single { it.kind == Kind.RELATIONSHIP }
        assertEquals("uid-bea", now.contact)
        assertEquals("uid-keep", now.data.string("other"))
        // The server's PUT of a relationship writes the type and the note and
        // nothing else, so the far end cannot be changed by an edit.
        assertTrue(store.pendingOps().any { it is PendingOp.Delete && it.remoteId == rel.remoteId })
        assertTrue(store.pendingOps().none { it is PendingOp.Update })
        assertEquals(1, o.relationshipsAbout("uid-keep").size)
    }

    @Test
    fun `a relationship between the two is deleted rather than left as somebody's with themselves`() {
        twoAdas()
        val rel = synced(Kind.RELATIONSHIP, account, "uid-keep", "other" to "uid-lose", "type" to "sibling")

        val r = assertIs<Duplicates.Result.Merged>(o.mergeDuplicates(keep, lose))

        assertEquals(1, r.dropped)
        assertNull(store.item(rel.localId))
        assertTrue(store.items(account).none { it.kind == Kind.RELATIONSHIP })
        assertEquals(listOf(rel.remoteId), store.pendingOps().filterIsInstance<PendingOp.Delete>().map { it.remoteId })
        assertTrue(store.pendingOps().none { it is PendingOp.Create })
    }

    @Test
    fun `names inside rows are edited in place`() {
        twoAdas()
        card(account, "uid-bea", "Bea")
        val act = synced(Kind.ACTIVITY, account, "uid-bea", "participants" to listOf("uid-bea", "uid-lose"))
        val event = synced(Kind.LIFE_EVENT, account, null, "participants" to listOf(jsonObj("contact" to "uid-lose", "role" to "bride")))
        val entry = synced(Kind.JOURNAL_ENTRY, account, null, "mentions" to listOf("uid-lose", "uid-bea"))

        val r = assertIs<Duplicates.Result.Merged>(o.mergeDuplicates(keep, lose))
        assertEquals(3, r.rewritten)

        assertEquals(listOf("uid-bea", "uid-keep"), Participants.of(store.item(act.localId)!!.data, "uid-bea").toList())
        assertEquals(listOf("uid-keep"), LifeEvents.participantsOf(store.item(event.localId)!!.data).map { it.contact })
        assertEquals("bride", LifeEvents.participantsOf(store.item(event.localId)!!.data).single().role)
        assertEquals(listOf("uid-keep", "uid-bea"), Journal.mentionsOf(store.item(entry.localId)!!.data))
        val updates = store.pendingOps().filterIsInstance<PendingOp.Update>()
        assertEquals(setOf(act.localId, event.localId, entry.localId), updates.map { it.localId }.toSet())
        assertTrue(store.pendingOps().none { it is PendingOp.Delete }, "the same rows, so nothing is deleted")
    }

    @Test
    fun `nothing is left for the orphan review`() {
        twoAdas()
        card(account, "uid-bea", "Bea")
        synced(Kind.NOTE, account, "uid-lose", "body" to "x")
        synced(Kind.RELATIONSHIP, account, "uid-bea", "other" to "uid-lose", "type" to "friend")
        synced(Kind.LIFE_EVENT, account, null, "participants" to listOf(jsonObj("contact" to "uid-lose")))
        o.mergeDuplicates(keep, lose)
        assertTrue(o.orphansEverywhere().isEmpty())
        assertEquals(0, o.mendRefs(), "and no reference left for the mend to take out")
    }

    @Test
    fun `rows in another book about the loser follow when this was their only card`() {
        twoAdas()
        val far = synced(Kind.NOTE, other, "uid-lose", "body" to "filed elsewhere")
        o.mergeDuplicates(keep, lose)
        val now = store.items(other).single()
        assertEquals("uid-keep", now.contact)
        assertTrue(store.pendingOps().any { it is PendingOp.Delete && it.remoteId == far.remoteId && it.book == other })
    }

    @Test
    fun `rows in another book stay with the loser's card that is still there`() {
        twoAdas()
        card(other, "uid-lose", "Ada L.")
        val far = synced(Kind.NOTE, other, "uid-lose", "body" to "hers in the other book")
        o.mergeDuplicates(keep, lose)
        assertEquals(far, store.item(far.localId))
    }

    // --- The phone's own book ------------------------------------------------

    @Test
    fun `in the phone's own book rows move in place and keep a single create`() {
        o.selectBook(LocalBook.ID)
        val k = card(LocalBook.ID, "uid-keep", "Ada") { add("EMAIL", "ada@example.org") }
        val l = card(LocalBook.ID, "uid-lose", "Ada L.") { add("EMAIL", "ada@example.org") }
        val note = unsent(Kind.NOTE, LocalBook.ID, "uid-lose", "body" to "offline")
        val entry = unsent(Kind.JOURNAL_ENTRY, LocalBook.ID, null, "mentions" to listOf("uid-lose"))

        assertEquals(1, o.duplicates().size)
        assertIs<Duplicates.Result.Merged>(o.mergeDuplicates(k, l), "a queued create here is not a change in flight")

        val moved = assertNotNull(store.item(note.localId))
        assertEquals("uid-keep", moved.contact)
        val ops = store.pendingOps()
        assertEquals(2, ops.size, "one create per row, nothing else")
        val create = ops.filterIsInstance<PendingOp.Create>().single { it.localId == note.localId }
        assertEquals("uid-keep", create.contact)
        assertEquals("offline", create.input.string("body"))
        val entryCreate = ops.filterIsInstance<PendingOp.Create>().single { it.localId == entry.localId }
        assertEquals(listOf("uid-keep"), Journal.mentionsOf(entryCreate.input), "the edit folded into the queued create")
        assertTrue(ops.none { it is PendingOp.Delete })
    }

    // --- Refusals ------------------------------------------------------------

    @Test
    fun `a loser with an edit waiting is refused and nothing changes`() {
        twoAdas()
        val note = synced(Kind.NOTE, account, "uid-lose", "body" to "x")
        o.edit(note.localId, jsonObj("body" to "typed offline"))
        val before = snapshot()

        assertEquals(Duplicates.Result.Refused(Duplicates.Refusal.PENDING), o.mergeDuplicates(keep, lose))
        assertEquals(before, snapshot())
        assertEquals(Duplicates.Refusal.PENDING, o.mergePreview(keep, lose)?.refusal, "said before the button is pressed")
    }

    @Test
    fun `a loser card with an unsent edit is refused`() {
        twoAdas()
        o.editContact(lose) { it.add("TEL", "+34 699 000 000") }
        val before = snapshot()
        assertEquals(Duplicates.Result.Refused(Duplicates.Refusal.PENDING), o.mergeDuplicates(keep, lose))
        assertEquals(before, snapshot())
    }

    @Test
    fun `a row the server refused is refused too`() {
        twoAdas()
        val note = synced(Kind.NOTE, account, "uid-lose", "body" to "x")
        store.markItemRejected(note.localId, 1, 422, "no", null)
        assertEquals(Duplicates.Result.Refused(Duplicates.Refusal.PENDING), o.mergeDuplicates(keep, lose))
    }

    @Test
    fun `a relationship about the loser with an edit waiting is refused`() {
        twoAdas()
        card(account, "uid-bea", "Bea")
        val rel = synced(Kind.RELATIONSHIP, account, "uid-bea", "other" to "uid-lose", "type" to "friend")
        o.edit(rel.localId, jsonObj("note" to "typed offline"))
        assertEquals(Duplicates.Result.Refused(Duplicates.Refusal.PENDING), o.mergeDuplicates(keep, lose))
    }

    @Test
    fun `a change waiting in another book does not hold the merge back`() {
        twoAdas()
        card(other, "uid-bea", "Bea")
        o.edit(synced(Kind.NOTE, other, "uid-bea", "body" to "x").localId, jsonObj("body" to "y"))
        assertIs<Duplicates.Result.Merged>(o.mergeDuplicates(keep, lose))
    }

    @Test
    fun `an open conflict on either card is refused`() {
        twoAdas()
        store.upsertContact(stored(lose).copy(conflict = VCard.create("uid-lose", "Mine").write()))
        assertEquals(Duplicates.Result.Refused(Duplicates.Refusal.CONFLICT), o.mergeDuplicates(keep, lose))
        store.upsertContact(stored(lose).copy(conflict = null))
        store.upsertContact(stored(keep).copy(conflict = VCard.create("uid-keep", "Mine").write()))
        assertEquals(Duplicates.Result.Refused(Duplicates.Refusal.CONFLICT), o.mergeDuplicates(keep, lose))
    }

    @Test
    fun `merging the same pair twice does it once`() {
        twoAdas()
        synced(Kind.NOTE, account, "uid-lose", "body" to "x")
        assertIs<Duplicates.Result.Merged>(o.mergeDuplicates(keep, lose))
        val after = snapshot()

        assertEquals(Duplicates.Result.Refused(Duplicates.Refusal.GONE), o.mergeDuplicates(keep, lose))
        assertEquals(after, snapshot())
        assertNull(o.mergePreview(keep, lose))
        assertTrue(o.duplicates().isEmpty())
    }

    @Test
    fun `the preview says what is gained and what moves`() {
        twoAdas()
        card(account, "uid-bea", "Bea")
        synced(Kind.NOTE, account, "uid-lose", "body" to "x")
        synced(Kind.RELATIONSHIP, account, "uid-keep", "other" to "uid-lose", "type" to "sibling")
        val p = assertNotNull(o.mergePreview(keep, lose))
        assertEquals("Ada Lovelace", p.keep.name)
        assertEquals("Ada L.", p.lose.name)
        assertEquals(listOf("+34 976 000 000", "ada@work.example"), p.added)
        assertEquals(1, p.moving)
        assertEquals(1, p.dropped)
        assertNull(p.refusal)
    }

    /** Everything a merge could touch, to say that a refusal touched none of it. */
    private fun snapshot() = Triple(
        db.ocrmQueries.allContacts().executeAsList().map { listOf(it.href, it.vcard, it.dirty, it.deleted, it.conflict) },
        (store.items(account) + store.items(other)).sortedBy { it.localId },
        store.pendingOps(),
    )
}
