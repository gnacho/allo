package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What happens when the server's answer to "what have you got" cannot be
 * believed.
 *
 * Both pulls work out what was deleted by subtracting what the server listed
 * from what the phone holds. That is correct arithmetic over an input nobody
 * checked: a listing that was partly refused, or one that came back empty
 * because something in the way felt like it, subtracts to "all of it was
 * deleted".
 *
 * The honest cost of the rules below is that a book really emptied on the
 * server stays on the phone until something lists it successfully. That trade
 * is taken on purpose - rows shown after their time are a nuisance, rows
 * deleted that nobody deleted are gone. Issue #93.
 */
class EmptyListingTest {
    private val base = "/remote.php/dav/files/me/.allo/"
    private val book = "/carddav/ana/contacts/"
    private val server = FakeFiles()
    private val store = MemoryStore()
    private var clock = 1000L
    private val sync = FileSync(server, store, base) { clock }
    private val root = base + FileLayout.bookDir(book) + "/"

    /** A row the server already has, so the phone has something to lose. */
    private fun synced(localId: String, contact: String): Item {
        val item = Item(localId, null, Kind.NOTE, book, contact, jsonObj("body" to "hola"), clock, null)
        val path = FileLayout.path(item)
        server.seedFile(root + path, Json.write(jsonObj("body" to "hola", "book" to book, "contact" to contact)))
        val stored = item.copy(remoteId = path, etag = server.etag(root + path))
        store.upsertItem(stored)
        return stored
    }

    /** Up to date with every directory, so the next sync is about the change. */
    private fun settle() {
        runSync { sync.sync(book) }
        server.calls.clear()
    }

    @Test
    fun `a book that lists nothing does not take the rows with it`() {
        val ada = synced("L1", "ada")
        val byron = synced("L2", "byron")
        settle()

        // The folders stop being listed without anything having been deleted:
        // a 207 carrying the collection itself and nothing under it.
        server.hideChildren = true
        server.bump(root)

        val report = runSync { sync.sync(book) }

        assertNotNull(store.item(ada.localId), "Ada's note")
        assertNotNull(store.item(byron.localId), "Byron's note")
        assertTrue(report.unfinished, "and the run does not count as finished")
        assertFalse(report.offline, "the server answered, so this is not being offline (#268)")
        // Nor is the root's new etag remembered. Remembering it would mean the
        // next sync asks Depth 0, sees the version it already knows, and
        // returns - so the book would never be looked inside again, and the
        // rows kept here would be kept for ever, out of step and unnoticed.
        assertNotEquals(
            server.etag(root),
            store.dirEtag(book, ""),
            "nothing learned from an answer that was not believed",
        )
    }

    @Test
    fun `a listing that refused part of itself is not subtracted from`() {
        val ada = synced("L1", "ada")
        val byron = synced("L2", "byron")
        settle()

        // Byron's folder answers 403 - a share pulled, an ACL changed - and
        // Ada's lists normally. Before, Byron's rows were "not listed,
        // therefore deleted", and the refusal was filtered out of the answer
        // before anything could notice it.
        server.refuse = { path -> if ("byron" in path) 403 else null }
        server.bump(root)

        runSync { sync.sync(book) }

        assertNotNull(store.item(byron.localId), "the rows behind the refusal")
        assertNotNull(store.item(ada.localId), "and the ones that listed fine")
    }

    @Test
    fun `a folder really deleted still takes its rows`() {
        // The behaviour all of this has to leave alone: clearing somebody's
        // history by deleting their folder is a thing a person does, and the
        // phone follows. The listing is believable - another folder is in it -
        // so the absence means what it says.
        val ada = synced("L1", "ada")
        val byron = synced("L2", "byron")
        settle()

        server.remove(root + FileLayout.dir(Kind.NOTE, "byron"))
        server.bump(root)

        runSync { sync.sync(book) }

        assertNotNull(store.item(ada.localId), "untouched")
        assertEquals(null, store.item(byron.localId), "gone with their folder")
    }

    @Test
    fun `an empty book on an empty phone is not suspicious`() {
        // Nothing to lose and nothing listed: the ordinary state of a book
        // nobody has written in yet. The guard must not turn that into a run
        // that never finishes, or a new account would never settle.
        server.seedDir(root)

        val report = runSync { sync.sync(book) }

        assertEquals(false, report.offline)
        assertTrue(store.items(book).isEmpty())
        assertNotNull(store.dirEtag(book, ""), "an empty book is a fact worth remembering")
    }
}

/**
 * The same question for the address book, where the stake is the whole
 * contact list rather than one person's history.
 *
 * `pull` asks for everything whenever it has no token or the server refused the
 * one it had, and that mode deletes every card the answer does not mention. So
 * the two ways in are: an answer that cannot be believed, and a 403 read as
 * "your token is stale" when it meant "you cannot read this any more".
 */
class EmptyContactListingTest {
    private val book = "/carddav/ana/contacts/"
    private val store = MemoryContacts()
    private val dav = FakeDav()
    private val sync = ContactSync(dav, store)

    private fun card(uid: String, name: String) = VCard.create(uid, name).write()

    private fun twoContacts() {
        dav.serverPut(book + "a.vcf", card("a", "Ana"))
        dav.serverPut(book + "b.vcf", card("b", "Bea"))
        runSync { sync.sync(book) }
        check(store.contacts(book).size == 2)
    }

    @Test
    fun `a full listing that comes back empty does not empty the address book`() {
        twoContacts()
        // Asking for everything again - a token the server will not take - and
        // getting back a 207 with nothing in it, while both cards are still
        // there. Subtracting that from what the phone holds says "both were
        // deleted", and before this it said it to the contacts provider.
        dav.forgetTokensBefore = 99
        dav.listNothing = true

        val report = runSync { sync.sync(book) }

        assertEquals(2, store.contacts(book).size, "both cards")
        assertEquals(0, report.removed)
        // Still "the run did not count as finished", and still said - but not
        // by calling the phone offline, which is what `syncNow` stops the whole
        // run on. It cost this book's notes and tasks and every book after it,
        // in runs where the server had just accepted a card (#266).
        assertTrue(report.doubted, "and the run does not count as finished")
        assertFalse(report.offline, "the server answered, so this is not being offline")
    }

    @Test
    fun `a listing missing part of itself does not delete the rest`() {
        twoContacts()
        dav.forgetTokensBefore = 99
        // Ana's card is listed. Bea's is not - it came back as a status of its
        // own instead of a card, which is one folder's worth of a share being
        // pulled mid-sync. What is missing from an answer with a hole in it is
        // not evidence that it was deleted.
        dav.hiddenFromListing = setOf(book + "b.vcf")
        dav.refusedResponses = 1

        val report = runSync { sync.sync(book) }

        assertEquals(2, store.contacts(book).size, "including the one behind the refusal")
        assertEquals(0, report.removed)
        assertTrue(report.doubted)
        assertFalse(report.offline, "a refusal is an answer")
    }

    @Test
    fun `a token that was not accepted is not kept`() {
        twoContacts()
        dav.forgetTokensBefore = 99
        dav.listNothing = true
        runSync { sync.sync(book) }

        // The sync token from an answer that was ignored must not be stored:
        // storing it would make the next sync incremental from a point the
        // phone never actually reached, so the cards kept above would stay out
        // of step for ever. With it unstored, the next sync asks for
        // everything again - and this time the server answers properly.
        dav.listNothing = false
        val report = runSync { sync.sync(book) }

        assertEquals(2, store.contacts(book).size)
        assertEquals(false, report.offline)
    }

    @Test
    fun `a 403 about permission is not a stale token`() {
        twoContacts()
        // No `valid-sync-token` in the body: this is the share being pulled,
        // not the token expiring. It comes out as an error to show, and the
        // cards stay. Read as a stale token it became a full listing, and the
        // full listing was the 403 again or nothing at all.
        dav.refuseWith = 403
        dav.listings.clear()

        val e = assertFailsWith<ServerException> { runSync { sync.sync(book) } }
        assertEquals(403, e.status)
        assertEquals(2, store.contacts(book).size, "an address book you cannot read is not an empty one")
        // It did not ask again for everything. That retry is the whole danger:
        // read as a stale token, a permanent 403 becomes a full listing on
        // every sync, and the one time that listing arrives half-empty - a
        // partial share, a gateway between retries - the book goes with it.
        assertEquals(1, dav.listings.size, "asked once")
        assertNotNull(dav.listings.single(), "with the token it had, not with none")
    }

    @Test
    fun `a stale token still falls back to a full listing`() {
        // The behaviour this must not break, with the body that says so.
        twoContacts()
        dav.serverDelete(book + "b.vcf")
        dav.forgetTokensBefore = 99

        val report = runSync { sync.sync(book) }

        assertEquals(setOf(book + "a.vcf"), store.contacts(book).map { it.href }.toSet())
        assertEquals(1, report.removed)
    }

    @Test
    fun `an empty address book on a new account is not suspicious`() {
        val report = runSync { sync.sync(book) }
        assertEquals(false, report.offline)
        assertTrue(store.contacts(book).isEmpty())
    }
}
