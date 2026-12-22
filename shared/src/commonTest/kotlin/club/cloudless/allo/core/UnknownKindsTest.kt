package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val UBOOK = "/carddav/ana/contacts/"
private const val UBASE = "/remote.php/dav/files/me/.allo/"

/**
 * A change this build cannot read, met and remembered (#144).
 *
 * Measured before the fix, module transport, one unknown kind in a page of
 * three:
 *
 * ```
 * received        = 1
 * rows            = [esta si]
 * cursor          = 3
 * asked for       = [0]
 *   -- a later sync, same server, nothing changed --
 * second run      = received 0, cursor 3
 * asked for       = [0, 3]
 * rows now        = [esta si]
 * ```
 *
 * The skip is the contract: the server declares the wire names as stable
 * strings so that an older client can do exactly this. Moving the cursor past
 * it is also right, and the server says why about its own version of the skip
 * - otherwise one unreadable entry makes every sync ask for the same page for
 * ever. What was missing is that `GET changes` answers `seq > since`, so after
 * that nothing can ask for those rows again, including the build that learns
 * the kind a week later.
 *
 * The enum cannot grow inside a test, so the build that does not know the name
 * is played by this one with `mood`, and the build that learns it is played by
 * a book whose record names `note` - which is what an older build that did not
 * know notes would have left behind.
 */
class UnknownKindsTest {
    private val store = MemoryStore()
    private var ids = 0
    private var clock = 1000L

    /** A server with one page, and a record of what it was asked for. */
    private class OnePage(val page: ChangePage) : PrmRemote {
        val asked = mutableListOf<Long>()
        /** A status that is nobody's fault, which stops the push where it is. */
        var deleteStatus: Int? = null
        override suspend fun changes(book: String, since: Long, limit: Int): ChangePage {
            asked += since
            val mine = page.changes.filter { it.seq > since }
            return ChangePage(mine, maxOf(page.next, since), false)
        }
        override suspend fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj) = input
        override suspend fun update(kind: Kind, id: String, input: JsonValue.Obj) = input
        override suspend fun delete(kind: Kind, id: String) {
            deleteStatus?.let { throw ServerException(it, "not now") }
        }
        override suspend fun dismissReminder(id: String) = JsonValue.Obj(linkedMapOf())
    }

    private fun page(vararg changes: Change) = ChangePage(changes.toList(), changes.maxOf { it.seq }, false)

    private fun upsert(seq: Long, kind: String, id: String, title: String) =
        Change(seq, kind, Op.UPSERT, id, jsonObj("title" to title, "book" to UBOOK, "contact" to "uid-1"))

    private fun syncWith(server: PrmRemote) = PrmSync(server, store, { "L${++ids}" }, { clock++ })

    @Test
    fun `a kind this build does not know is skipped, and written down`() {
        val server = OnePage(
            page(
                upsert(1, "mood", "501", "de un tipo que no conozco"),
                upsert(2, "note", "502", "esta si"),
            ),
        )

        val report = runSync { syncWith(server).sync(UBOOK) }

        assertEquals(1, report.received)
        assertEquals(listOf("esta si"), store.items(UBOOK).map { it.data.string("title") })
        assertEquals(2, store.cursor(UBOOK), "the cursor moves, or every sync asks for this page again")
        assertEquals(Unknown(1, listOf("mood")), store.unknown(UBOOK), "and where to come back to is kept")
    }

    @Test
    fun `the oldest is the one kept, and every name with it`() {
        val server = OnePage(
            page(
                upsert(4, "mood", "501", "una"),
                upsert(5, "weather", "502", "otra"),
                upsert(6, "mood", "503", "otra mas"),
            ),
        )

        runSync { syncWith(server).sync(UBOOK) }

        val unknown = store.unknown(UBOOK)
        assertNotNull(unknown)
        assertEquals(4, unknown.from, "rewinding to the oldest reads the later ones too")
        assertEquals(listOf("mood", "weather"), unknown.kinds, "once each")
    }

    @Test
    fun `a name still unknown is no reason to read anything again`() {
        // The whole point of moving the cursor: a build that will never know
        // what a mood is must not re-read that page on every sync for ever.
        val server = OnePage(page(upsert(1, "mood", "501", "sigue sin conocerse")))
        runSync { syncWith(server).sync(UBOOK) }
        server.asked.clear()

        runSync { syncWith(server).sync(UBOOK) }

        assertEquals(listOf(1L), server.asked, "asked from where it left off, not from before the skip")
        assertEquals(Unknown(1, listOf("mood")), store.unknown(UBOOK), "still waiting for a build that knows it")
    }

    @Test
    fun `a build that knows the name goes back for the rows`() {
        // The book as an older build would have left it: rows read up to 9,
        // and a note at 5 that the build of the day could not place.
        val server = OnePage(
            page(
                upsert(5, "note", "501", "la que se salto"),
                upsert(9, "note", "502", "la que si leyo"),
            ),
        )
        store.upsertItem(Item("L0", "502", Kind.NOTE, UBOOK, "uid-1", jsonObj("title" to "la que si leyo"), 1, null))
        store.setCursor(UBOOK, 9)
        store.noteUnknown(UBOOK, 5, "note")

        val report = runSync { syncWith(server).sync(UBOOK) }

        assertEquals(listOf(4L), server.asked, "one before it, because the server answers seq > since")
        assertEquals(2, report.received, "everything after it is read again too: that is what going back costs")
        assertEquals(
            listOf("la que si leyo", "la que se salto").sorted(),
            store.items(UBOOK).mapNotNull { it.data.string("title") }.sorted(),
            "the row arrives, and the one already here is not duplicated",
        )
        assertNull(store.unknown(UBOOK), "and it is not gone back for twice")
    }

    @Test
    fun `going back once is enough`() {
        val server = OnePage(page(upsert(5, "note", "501", "la que se salto")))
        store.setCursor(UBOOK, 9)
        store.noteUnknown(UBOOK, 5, "note")
        runSync { syncWith(server).sync(UBOOK) }
        server.asked.clear()

        runSync { syncWith(server).sync(UBOOK) }

        assertEquals(listOf(5L), server.asked, "from where the re-read ended, not back again")
        assertNull(store.unknown(UBOOK))
    }

    @Test
    fun `what is still unreadable on the way back up is written down again`() {
        // Cleared rather than filtered, so there is no second place keeping a
        // partial list: the re-read meets the rest and records it.
        val server = OnePage(
            page(
                upsert(5, "note", "501", "la que se salto"),
                upsert(7, "mood", "502", "esta sigue sin conocerse"),
            ),
        )
        store.setCursor(UBOOK, 9)
        store.noteUnknown(UBOOK, 5, "note")
        store.noteUnknown(UBOOK, 7, "mood")

        runSync { syncWith(server).sync(UBOOK) }

        assertEquals(Unknown(7, listOf("mood")), store.unknown(UBOOK), "the one still unreadable, and only it")
    }

    @Test
    fun `a rewind does not undo a bigger one`() {
        // `Outbox` sends a book back to the start when an edit is refused for
        // good. Going back to one change is not a reason to undo that.
        val server = OnePage(page(upsert(5, "note", "501", "la que se salto")))
        store.setCursor(UBOOK, 0)
        store.noteUnknown(UBOOK, 5, "note")

        runSync { syncWith(server).sync(UBOOK) }

        assertEquals(listOf(0L), server.asked, "from the start, which is further back than 4")
    }

    @Test
    fun `a row deleted here is not brought back by going back`() {
        // The re-read walks over upserts of rows this phone has since deleted,
        // with the delete still queued because the push has not run or did not
        // reach it. Reading the server's older version over that would undo
        // something somebody asked for.
        val server = OnePage(
            page(
                upsert(5, "note", "501", "la que se salto"),
                upsert(6, "note", "502", "la que borre aqui"),
            ),
        )
        // `Crm.delete` takes the row away and queues the delete together, so
        // this is the state it leaves. The push is stopped on that op by a
        // status that is nobody's fault, and the pull runs anyway (#142), so
        // the delete is still queued when the re-read walks over its upsert.
        store.enqueue(PendingOp.Delete(store.nextOpId(), "L9", Kind.NOTE, "502", UBOOK))
        server.deleteStatus = 403
        store.setCursor(UBOOK, 9)
        store.noteUnknown(UBOOK, 5, "note")

        runSync { syncWith(server).sync(UBOOK) }

        assertEquals(
            listOf("la que se salto"),
            store.items(UBOOK).mapNotNull { it.data.string("title") },
            "the skipped one comes back, the deleted one does not",
        )
        assertTrue(store.ops.any { it is PendingOp.Delete }, "still waiting to go up")
    }

    // --- The file transport, which has the same hole by another road --------

    /**
     * Measured before the fix, a book with `note-L1.json` and `mood-L2.json`
     * in the same folder:
     *
     * ```
     * first  = Report(sent=0, received=1, …)
     * rows   = [la que si conozco]
     * etags  = [(ada, true), (, true)]
     * second = Report(sent=0, received=0, …)
     * reads  = [propfind 0 /remote.php/dav/files/me/.allo/contacts-90667dae]
     * ```
     *
     * One PROPFIND of the book root and nothing else: the etag of the folder
     * has not changed, because a file nobody read does not change it, so the
     * sync never descends again - not then, and not after the build learns
     * what a mood is.
     */
    @Test
    fun `a file this build cannot place is written down before the etag is`() {
        val server = FakeFiles()
        val root = UBASE + FileLayout.bookDir(UBOOK) + "/"
        server.seedFile(root + "ada/note-L1.json", """{"body":"la que si conozco","kind":"note","contact":"ada"}""")
        server.seedFile(root + "ada/mood-L2.json", """{"body":"de un tipo que no conozco","kind":"mood","contact":"ada"}""")
        val sync = FileSync(server, store, UBASE) { clock }

        val report = runSync { sync.sync(UBOOK) }

        assertEquals(1, report.received)
        assertEquals(Unknown(Unknown.WHOLE_BOOK, listOf("mood")), store.unknown(UBOOK))
    }

    @Test
    fun `a build that knows the name reads the book again`() {
        val server = FakeFiles()
        val root = UBASE + FileLayout.bookDir(UBOOK) + "/"
        server.seedFile(root + "ada/note-L1.json", """{"body":"la que se salto","kind":"note","contact":"ada"}""")
        val sync = FileSync(server, store, UBASE) { clock }
        // The book as an older build left it: every etag stored, so a sync
        // stops at the root, and a name it could not place written down.
        runSync { sync.sync(UBOOK) }
        store.items.clear()
        store.noteUnknown(UBOOK, Unknown.WHOLE_BOOK, "note")
        server.calls.clear()

        val report = runSync { sync.sync(UBOOK) }

        assertEquals(1, report.received, "read again")
        assertEquals(listOf("la que se salto"), store.items(UBOOK).mapNotNull { it.data.string("body") })
        assertNull(store.unknown(UBOOK))
        assertTrue(server.calls.any { it.startsWith("get ") }, "the file itself, not just the listing")
    }

    @Test
    fun `a name still unknown does not make the book be read again and again`() {
        // The file transport's version of the same rule as the cursor's: a
        // build that will never know what a mood is must not forget its etags
        // on every sync and read the whole book back each time.
        val server = FakeFiles()
        val root = UBASE + FileLayout.bookDir(UBOOK) + "/"
        server.seedFile(root + "ada/note-L1.json", """{"body":"la que si conozco","kind":"note","contact":"ada"}""")
        server.seedFile(root + "ada/mood-L2.json", """{"body":"de un tipo que no conozco","kind":"mood","contact":"ada"}""")
        val sync = FileSync(server, store, UBASE) { clock }
        runSync { sync.sync(UBOOK) }
        server.calls.clear()

        val report = runSync { sync.sync(UBOOK) }

        assertEquals(0, report.received)
        assertEquals(1, server.calls.size, "one look at the root and nothing else: ${server.calls}")
        assertTrue(server.calls.single().startsWith("propfind 0 "), server.calls.single())
    }

    @Test
    fun `somebody else's files are not mistaken for a newer version of this app`() {
        // These share a folder with ours, and a name is all there is to go on.
        // Being written down costs nothing - nothing happens until the name
        // turns out to be a kind - but a name with no shape at all is not even
        // a candidate.
        assertNull(FileLayout.unknownKind("ajeno.txt"), "not ours at all")
        assertNull(FileLayout.unknownKind("backup.json"), "no id after a kind")
        assertNull(FileLayout.unknownKind("-L1.json"), "no kind before an id")
        assertNull(FileLayout.unknownKind("note-L1.json"), "ours, and readable")
        assertNull(FileLayout.unknownKind("life_event-L1.json"), "the long one, read whole")
        assertEquals("mood", FileLayout.unknownKind("mood-L2.json"), "shaped like ours and not one of ours")
    }
}
