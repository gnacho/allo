package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A card the server lists and then does not hand over (#114).
 *
 * A multiget answers per href, so part of it can be missing while the request
 * as a whole succeeded: a 403 or 404 for one response, a card the server
 * cannot read, a proxy cutting a large multistatus short. The cards that did
 * arrive were stored and the sync-token was stored with them - and what had
 * been checked before storing it was the listing, not whether the cards behind
 * it came.
 *
 * Measured before the fix, a server listing two cards and handing over one:
 *
 * ```
 * sync 1:  received=1, cards on the phone [ana.vcf], token t2 stored
 * sync 2:  received=0, listings [null, t2], multigets 1
 *          bea.vcf is never asked for again
 * ```
 *
 * The rule it breaks is the one already written for the listing a level up,
 * and again for folders in #102: a token is only earned by an answer that was
 * finished with.
 */
class ShortMultigetTest {
    private val book = "/carddav/ana/contacts/"
    private val ana = book + "ana.vcf"
    private val bea = book + "bea.vcf"
    private val store = MemoryContacts()
    private val dav = FakeDav()
    private val sync = ContactSync(dav, store)

    private fun seed() {
        dav.serverPut(ana, VCard.create("uid-ana", "Ana").write())
        dav.serverPut(bea, VCard.create("uid-bea", "Bea").write())
    }

    private fun hrefs() = store.contacts(book).map { it.href }.sorted()

    @Test
    fun `a withheld card is asked for again on the next sync`() {
        seed()
        dav.withholdFromMultiget = setOf(bea)

        val first = runSync { sync.sync(book) }
        assertEquals(1, first.received, "one of the two arrived")
        assertEquals(listOf(ana), hrefs())
        assertNull(store.syncToken(book), "the listing was not finished with, so its token is not earned")

        dav.withholdFromMultiget = emptySet()
        val second = runSync { sync.sync(book) }

        assertEquals(1, second.received)
        assertEquals(listOf(ana, bea), hrefs(), "Bea arrives on the run after the server will part with her")
        assertEquals(listOf<String?>(null, null), dav.listings, "both runs list the whole book, because neither had a token")
        assertTrue(dav.multigets.any { bea in it } && dav.multigets.count { bea in it } == 2)
    }

    @Test
    fun `a sync that hands over everything still stores its token`() {
        seed()

        val r = runSync { sync.sync(book) }

        assertEquals(2, r.received)
        assertEquals(listOf(ana, bea), hrefs())
        assertEquals("t2", store.syncToken(book), "nothing was left behind, so the next run can be incremental")
    }

    @Test
    fun `a withheld card does not keep the run from finishing`() {
        // Not reported as offline on purpose. `syncNow` breaks out of the book
        // on an offline contact sync, before the notes and tasks are synced at
        // all, so calling this offline would trade one card for every row -
        // which is the trade #103 was about.
        seed()
        dav.withholdFromMultiget = setOf(bea)

        val r = runSync { sync.sync(book) }

        assertFalse(r.offline, "the server answered; part of the answer was missing")
        assertFalse(r.missingBook)
        assertEquals(0, r.removed, "and nothing was deleted for being absent")
    }

    @Test
    fun `an incremental sync keeps the token it had, not the one it did not earn`() {
        seed()
        runSync { sync.sync(book) }
        assertEquals("t2", store.syncToken(book))

        dav.serverPut(bea, VCard.create("uid-bea", "Bea Ruiz").write())
        dav.withholdFromMultiget = setOf(bea)
        val r = runSync { sync.sync(book) }

        assertEquals(0, r.received)
        assertEquals("t2", store.syncToken(book), "still the token of the last run that was finished with")
        assertEquals("Bea", VCard.parse(store.contacts(book).single { it.href == bea }.vcard).formattedName)

        dav.withholdFromMultiget = emptySet()
        runSync { sync.sync(book) }

        assertEquals("Bea Ruiz", VCard.parse(store.contacts(book).single { it.href == bea }.vcard).formattedName, "the edit is not lost, only late")
        assertEquals("t3", store.syncToken(book))
    }

    @Test
    fun `a card deleted between the listing and the multiget settles instead of looping`() {
        // The one case that looks the same from here: the server listed it and
        // then genuinely lost it. It stops being listed, so the next run has
        // nothing to ask about and the token is earned again.
        seed()
        dav.withholdFromMultiget = setOf(bea)
        runSync { sync.sync(book) }
        assertNull(store.syncToken(book))

        dav.serverDelete(bea)
        val r = runSync { sync.sync(book) }

        assertEquals(listOf(ana), hrefs())
        assertEquals(0, r.received)
        assertEquals("t3", store.syncToken(book), "nothing outstanding any more")
    }

    @Test
    fun `a card already held and unchanged is not asked for, so it cannot be short`() {
        seed()
        runSync { sync.sync(book) }
        dav.multigets.clear()

        // Nothing changed: `wanted` is empty, the multiget is skipped entirely,
        // and an empty request is not a short answer.
        dav.withholdFromMultiget = setOf(ana, bea)
        val r = runSync { sync.sync(book) }

        assertEquals(0, r.received)
        assertEquals(emptyList<List<String>>(), dav.multigets, "there was nothing to ask for")
        assertEquals("t2", store.syncToken(book))
    }
}
