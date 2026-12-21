package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val GONE_BOOK = "/carddav/ana/contacts/"

/**
 * What a 404 to a write means, which is three different things (#96).
 *
 * A card that was deleted on the server, a server refusing a write to a card it
 * still has, and the whole address book not being there. They arrive as the
 * same status and they call for opposite answers, and before this everything
 * was read as the first one:
 *
 * - A `PUT` was answered by writing the card again as new, which is right when
 *   the card is gone and is a loop when the book is. Measured before the fix:
 *   `put a.vcf` on every sync, for ever, `sent` never moving, because marking
 *   it `isNew` put it back into exactly the state that produced the 404.
 * - A `DELETE` was answered by forgetting the local tombstone, which is right
 *   when the card is gone and loses the deletion when it is not. Measured
 *   before the fix: a card deleted on the phone, a book that was briefly
 *   absent, and the contact **came back** on the next full listing - the only
 *   record that anybody had deleted it was the tombstone that got dropped.
 */
class MissingBookTest {
    private val store = MemoryContacts()
    private val dav = FakeDav()
    private val sync = ContactSync(dav, store)
    private var n = 0
    private val contacts = Contacts(store) { "new${++n}" }

    private fun card(uid: String, name: String) = VCard.create(uid, name).write()

    /** Three cards on the server and on the phone, in step. */
    private fun seeded(): ContactSync {
        dav.serverPut(GONE_BOOK + "a.vcf", card("a", "Ana"))
        dav.serverPut(GONE_BOOK + "b.vcf", card("b", "Bea"))
        dav.serverPut(GONE_BOOK + "c.vcf", card("c", "Carmen"))
        runSync { sync.sync(GONE_BOOK) }
        dav.writes.clear()
        return sync
    }

    @Test
    fun `a book that is not there is said to be missing rather than retried per card`() {
        seeded()
        for (uid in listOf("a", "b", "c")) {
            contacts.edit("$GONE_BOOK$uid.vcf") { it.set("FN", "Editada $uid") }
        }
        dav.collectionGone = true

        // One write, every time, however many cards are waiting: the first
        // 404 is asked about and the answer stops the run. Before #96 this was
        // three puts on every sync, for ever, and `sent` never moved.
        val listings = dav.listings.size
        repeat(4) {
            dav.writes.clear()
            val r = runSync { sync.sync(GONE_BOOK) }
            assertTrue(r.missingBook, "the book is missing and should be named as such")
            assertEquals(listOf("put a.vcf"), dav.writes.toList())
            assertEquals(0, r.sent)
        }
        // And nothing is listed either: there is no point asking a collection
        // that has just said it is not there what has changed in it.
        assertEquals(listings, dav.listings.size)
    }

    @Test
    fun `nothing is thrown away while the book is missing`() {
        seeded()
        contacts.edit(GONE_BOOK + "a.vcf") { it.set("FN", "Ana Editada") }
        contacts.delete(GONE_BOOK + "b.vcf")
        dav.collectionGone = true
        repeat(2) { runSync { sync.sync(GONE_BOOK) } }

        // The edit is still unsent, and the deletion is still asked for: the
        // tombstone is the only place that request exists.
        val a = store.contact(GONE_BOOK + "a.vcf")
        assertNotNull(a)
        assertTrue(a.dirty)
        assertTrue(a.vcard.contains("Ana Editada"))
        val b = store.contact(GONE_BOOK + "b.vcf")
        assertNotNull(b, "the tombstone was dropped, so nothing remembers the deletion")
        assertTrue(b.deleted)
    }

    @Test
    fun `a deletion made while the book was missing still reaches the server`() {
        seeded()
        contacts.delete(GONE_BOOK + "b.vcf")
        dav.collectionGone = true
        repeat(2) { runSync { sync.sync(GONE_BOOK) } }
        assertTrue(dav.cards.containsKey(GONE_BOOK + "b.vcf"), "the server never heard the delete")

        // The book comes back: restored, re-shared, a path put right.
        dav.collectionGone = false
        val r = runSync { sync.sync(GONE_BOOK) }
        assertFalse(r.missingBook)
        assertFalse(dav.cards.containsKey(GONE_BOOK + "b.vcf"), "the delete should land now")
        assertNull(store.contact(GONE_BOOK + "b.vcf"))

        // And it stays deleted through a listing of everything, which is where
        // the dropped tombstone used to bring the contact back from the dead.
        dav.forgetTokensBefore = 99
        runSync { sync.sync(GONE_BOOK) }
        assertNull(store.contact(GONE_BOOK + "b.vcf"), "deleted contact came back")
    }

    @Test
    fun `a card that really is gone is still forgotten`() {
        // The benign reading, which has to keep working: somebody deleted the
        // card in the web app, and the phone is asking for the same thing.
        seeded()
        contacts.delete(GONE_BOOK + "b.vcf")
        dav.serverDelete(GONE_BOOK + "b.vcf")

        val r = runSync { sync.sync(GONE_BOOK) }
        assertNull(store.contact(GONE_BOOK + "b.vcf"))
        assertEquals(1, r.sent)
        assertFalse(r.missingBook)
    }

    @Test
    fun `a delete the server refuses for a card it still has is asked again`() {
        seeded()
        contacts.delete(GONE_BOOK + "b.vcf")
        dav.denyDelete = setOf(GONE_BOOK + "b.vcf")

        val first = runSync { sync.sync(GONE_BOOK) }
        assertFalse(first.missingBook, "the book is there - only this one card was refused")
        assertEquals(0, first.sent)
        val tomb = store.contact(GONE_BOOK + "b.vcf")
        assertNotNull(tomb, "a card the server still has is not a card to forget")
        assertTrue(tomb.deleted)
        // Still on the phone as deleted, so the next sync asks again. The rest
        // of the book is not held up by it.
        assertEquals(3, dav.cards.size)

        dav.denyDelete = emptySet()
        val second = runSync { sync.sync(GONE_BOOK) }
        assertEquals(1, second.sent)
        assertNull(store.contact(GONE_BOOK + "b.vcf"))
        assertFalse(dav.cards.containsKey(GONE_BOOK + "b.vcf"))
    }

    @Test
    fun `a write the server refuses for a card it still has is asked again`() {
        // The third reading of a 404, on the writing side. Writing the card
        // again as new would be refused for existing, and that refusal is a
        // 412, which is read as "changed elsewhere" - so the edit would be
        // filed as a conflict to resolve instead of being sent at all.
        seeded()
        contacts.edit(GONE_BOOK + "a.vcf") { it.set("FN", "Ana Editada") }
        dav.denyPut = setOf(GONE_BOOK + "a.vcf")

        val first = runSync { sync.sync(GONE_BOOK) }
        assertFalse(first.missingBook, "the book is there - only this one write was refused")
        assertEquals(0, first.sent)
        assertEquals(0, first.conflicts)
        val a = store.contact(GONE_BOOK + "a.vcf")
        assertNotNull(a)
        assertTrue(a.dirty, "the edit is still waiting to be sent")
        assertFalse(a.isNew, "it is not a new card: the server has it")

        dav.denyPut = emptySet()
        val second = runSync { sync.sync(GONE_BOOK) }
        assertEquals(1, second.sent)
        assertEquals(0, second.conflicts)
        assertTrue(dav.cards.getValue(GONE_BOOK + "a.vcf").vcard.contains("Ana Editada"))
    }

    @Test
    fun `a card deleted on the server is still written again as new`() {
        // The reading the old code had, which is correct as far as it goes and
        // has to survive the fix: an edit on the phone to a card somebody
        // deleted on the server is put back, not lost.
        seeded()
        contacts.edit(GONE_BOOK + "a.vcf") { it.set("FN", "Ana Editada") }
        dav.serverDelete(GONE_BOOK + "a.vcf")

        val first = runSync { sync.sync(GONE_BOOK) }
        assertFalse(first.missingBook)
        // The 404 marked it as new rather than sending it, so it goes on the
        // next run - and the point is that it goes at all.
        val second = runSync { sync.sync(GONE_BOOK) }
        assertEquals(1, second.sent)
        assertTrue(dav.cards.getValue(GONE_BOOK + "a.vcf").vcard.contains("Ana Editada"))
        val a = store.contact(GONE_BOOK + "a.vcf")
        assertNotNull(a)
        assertFalse(a.dirty)
        assertFalse(a.isNew)
    }

    @Test
    fun `a book with nothing to send is still reported missing`() {
        // Nothing dirty, so `push` writes nothing and says nothing: the 404
        // comes from the listing instead, and it has to be read the same way.
        // This is the common case - most syncs have nothing to push.
        seeded()
        dav.collectionGone = true
        val r = runSync { sync.sync(GONE_BOOK) }
        assertTrue(r.missingBook)
        assertTrue(dav.writes.isEmpty())
        assertEquals(3, store.contacts(GONE_BOOK).size, "cards on the phone are not touched")
    }

    @Test
    fun `a server having a bad day is not a book that is gone`() {
        // Nothing asserted this before - the branch was an `if` with no test on
        // it, and reading a 502 from a proxy as "your address book is not
        // there" would be a worse lie than `server 404` ever was.
        seeded()
        dav.refuseWith = 503
        val r = runSync { sync.sync(GONE_BOOK) }
        assertTrue(r.offline, "a server that cannot answer is the same as no network")
        assertFalse(r.missingBook)
        assertEquals(3, store.contacts(GONE_BOOK).size)
    }

    @Test
    fun `a server error that is not a 404 is still an error`() {
        // The fix must not turn every refusal into "the book is gone", which
        // would be the #93 mistake wearing a different number: a book nobody
        // can read is not a book that is not there.
        seeded()
        dav.refuseWith = 403
        val e = runSync {
            try {
                sync.sync(GONE_BOOK); null
            } catch (ex: ServerException) {
                ex
            }
        }
        assertEquals(403, e?.status)
    }
}
