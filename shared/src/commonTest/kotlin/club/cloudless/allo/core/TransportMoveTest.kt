package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BOOK = "/carddav/marta/contacts/"
private const val BASE = "/remote.php/dav/files/me/.allo/"

/**
 * Moving a book from one transport to the other (#89): the refusals, the two
 * successful directions, and the two ways a failure halfway can end.
 */
class TransportMoveTest {

    private fun row(localId: String, kind: Kind, contact: String?, remoteId: String?, data: JsonValue.Obj) =
        Item(localId, remoteId, kind, BOOK, contact, data, 0L)

    // --- Refusals ------------------------------------------------------------

    @Test
    fun moveToTheModuleRefusesWhenItAlreadyHoldsRows() {
        val store = MemoryStore()
        val prm = FakePrm()
        prm.serverWrite(Kind.NOTE, BOOK, "ada", jsonObj("body" to "already there"))
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "mine")))

        val r = runSync { TransportMove.move(store, prm, FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.DESTINATION_NOT_EMPTY), r)
        assertEquals(1, prm.rows.size, "nothing was written on top of the history already there")
        assertNull(store.transports[BOOK], "the book stayed where it was")
    }

    @Test
    fun moveToFilesRefusesWhenTheFolderAlreadyHoldsRows() {
        val store = MemoryStore()
        val prm = FakePrm()
        val files = FakeFiles()
        files.seedFile(BASE + FileLayout.bookDir(BOOK) + "/ada/note-L1.json", """{"book":"$BOOK","body":"already there"}""")
        store.upsertItem(row("L1", Kind.NOTE, "ada", "101", jsonObj("id" to 101, "body" to "mine")))

        val r = runSync { TransportMove.move(store, prm, files, BASE, BOOK, Transport.FILES, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.DESTINATION_NOT_EMPTY), r)
        assertNull(store.transports[BOOK])
    }

    @Test
    fun moveRefusesWhileThereArePendingChanges() {
        val store = MemoryStore()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "mine")))
        store.enqueue(PendingOp.Create(1, "L1", Kind.NOTE, BOOK, "ada", jsonObj("body" to "mine")))

        val r = runSync { TransportMove.move(store, FakePrm(), FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.PENDING), r)
    }

    // Only this book's ops can make its local rows differ from its source
    // (#328). A row waiting in the phone's own book is waiting to be moved into
    // an account, not to be sent - the Sync screen says "0 changes pending" - so
    // refusing for it asked for a sync that could never clear it.
    @Test
    fun anOpForAnotherBookDoesNotHoldTheMoveBack() {
        val store = MemoryStore()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "mine")))
        store.upsertItem(Item("P1", null, Kind.ACTIVITY, "local:default/", "marta", jsonObj("summary" to "lunch"), 0L))
        store.enqueue(PendingOp.Create(1, "P1", Kind.ACTIVITY, "local:default/", "marta", jsonObj("summary" to "lunch")))
        store.upsertItem(Item("O1", "7", Kind.NOTE, "/carddav/marta/other/", "bob", jsonObj("body" to "x"), 0L))
        store.enqueue(PendingOp.Update(2, "O1", Kind.NOTE, jsonObj("body" to "y")))

        val r = runSync { TransportMove.move(store, FakePrm(), FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Moved(1), r)
    }

    @Test
    fun anUpdateToARowOfThisBookStillHoldsTheMoveBack() {
        val store = MemoryStore()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "mine")))
        // An update carries no book of its own: the row's book decides.
        store.enqueue(PendingOp.Update(1, "L1", Kind.NOTE, jsonObj("body" to "edited")))

        val r = runSync { TransportMove.move(store, FakePrm(), FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.PENDING), r)
    }

    @Test
    fun moveRefusesWhileACardHasAnUnsettledEdit() {
        val store = MemoryStore()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "mine")))

        val r = runSync { TransportMove.move(store, FakePrm(), FakeFiles(), null, BOOK, Transport.MODULE, conflicts = true) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.CONFLICTS), r)
    }

    @Test
    fun moveRefusesWhenTheBookHoldsRowsOfAnUnknownKind() {
        val store = MemoryStore()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "mine")))
        store.noteUnknown(BOOK, 5, "mystery_kind")

        val r = runSync { TransportMove.move(store, FakePrm(), FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.UNKNOWN_ROWS), r)
    }

    @Test
    fun moveRefusesWhenTheModuleIsNotThere() {
        val store = MemoryStore()
        val prm = FakePrm()
        prm.moduleGone = true
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "mine")))

        val r = runSync { TransportMove.move(store, prm, FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.DESTINATION_UNAVAILABLE), r)
    }

    // --- The two successful directions ---------------------------------------

    @Test
    fun movingToTheModuleWritesEveryRowAndSwitchesWithoutTouchingTheSource() {
        val store = MemoryStore()
        val prm = FakePrm()
        val files = FakeFiles()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("book" to BOOK, "contact" to "ada", "body" to "first")))
        store.upsertItem(row("L2", Kind.TASK, "ada", "ada/task-L2.json", jsonObj("book" to BOOK, "contact" to "ada", "title" to "buy", "completed" to true)))
        files.seedFile(BASE + FileLayout.bookDir(BOOK) + "/ada/note-L1.json", """{"book":"$BOOK","body":"first"}""")
        files.seedFile(BASE + FileLayout.bookDir(BOOK) + "/ada/task-L2.json", """{"book":"$BOOK","title":"buy"}""")

        val r = runSync { TransportMove.move(store, prm, files, null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Moved(2), r)
        assertEquals("module", store.transports[BOOK])
        val items = store.items(BOOK)
        assertEquals(2, items.size)
        assertTrue(items.all { it.remoteId?.toLongOrNull() != null }, "each row now has the module's numeric id: ${items.map { it.remoteId }}")
        assertEquals(2, prm.rows.size)
        assertTrue(files.fileNames().any { it.endsWith("note-L1.json") }, "the old files were left alone")
        assertTrue(files.fileNames().any { it.endsWith("task-L2.json") }, "the old files were left alone")

        // A following sync reads the module and deletes nothing.
        var n = 100
        runSync { PrmSync(prm, store, { "L${++n}" }, { 1L }).sync(BOOK) }
        assertEquals(2, store.items(BOOK).size, "the sync read the destination without reading a deletion")
    }

    @Test
    fun movingToFilesWritesEveryRowAndSwitchesWithoutTouchingTheSource() {
        val store = MemoryStore()
        val prm = FakePrm()
        val files = FakeFiles()
        val noteId = prm.serverWrite(Kind.NOTE, BOOK, "ada", jsonObj("body" to "first"))
        val taskId = prm.serverWrite(Kind.TASK, BOOK, "ada", jsonObj("title" to "buy", "completed" to true))
        store.upsertItem(row("L1", Kind.NOTE, "ada", "$noteId", jsonObj("id" to noteId, "book" to BOOK, "contact" to "ada", "body" to "first")))
        store.upsertItem(row("L2", Kind.TASK, "ada", "$taskId", jsonObj("id" to taskId, "book" to BOOK, "contact" to "ada", "title" to "buy", "completed" to true)))

        val r = runSync { TransportMove.move(store, prm, files, BASE, BOOK, Transport.FILES, conflicts = false) }

        assertEquals(TransportMove.Result.Moved(2), r)
        assertEquals("files", store.transports[BOOK])
        assertEquals(BASE, store.fileBases[BOOK])
        val items = store.items(BOOK)
        assertEquals(2, items.size)
        assertTrue(items.all { it.remoteId?.endsWith(".json") == true }, "each row now has a file path: ${items.map { it.remoteId }}")
        assertEquals(2, prm.rows.size, "the module's copy was left alone")

        // A following sync lists the files, matches them by local id, and deletes nothing.
        runSync { FileSync(files, store, BASE, { 1L }).sync(BOOK) }
        assertEquals(2, store.items(BOOK).size, "the sync read the destination without reading a deletion")
    }

    // --- Failure halfway -----------------------------------------------------

    @Test
    fun aFailureHalfwayRemovesOnlyWhatItWroteAndSwitchesNothing() {
        val store = MemoryStore()
        val prm = FakePrm()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "a")))
        store.upsertItem(row("L2", Kind.NOTE, "ada", "ada/note-L2.json", jsonObj("body" to "b")))
        store.upsertItem(row("L3", Kind.NOTE, "ada", "ada/note-L3.json", jsonObj("body" to "c")))
        prm.reject = { _, input -> if (input.string("body") == "c") 422 else null }

        val r = runSync { TransportMove.move(store, prm, FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.WRITE_FAILED), r)
        assertNull(store.transports[BOOK], "nothing switched")
        assertEquals(0, prm.rows.size, "the rows this attempt wrote were removed again")
        assertEquals(3, store.items(BOOK).size)
        assertTrue(store.items(BOOK).all { it.remoteId?.startsWith("ada/") == true }, "the local rows kept their old names")
    }

    @Test
    fun aFailureHalfwayWhoseCleanupAlsoFailsLeavesAPartialCopyAndRefuses() {
        val store = MemoryStore()
        val prm = FakePrm()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "ada/note-L1.json", jsonObj("body" to "a")))
        store.upsertItem(row("L2", Kind.NOTE, "ada", "ada/note-L2.json", jsonObj("body" to "b")))
        prm.reject = { _, input -> if (input.string("body") == "b") 422 else null }
        prm.failDelete = true

        val r = runSync { TransportMove.move(store, prm, FakeFiles(), null, BOOK, Transport.MODULE, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.CLEANUP_FAILED), r)
        assertNull(store.transports[BOOK], "nothing switched")
        assertEquals(1, prm.rows.size, "the first row's write could not be undone and is still there")
    }

    @Test
    fun aFailureHalfwayMovingToFilesRemovesOnlyWhatItWrote() {
        val store = MemoryStore()
        val prm = FakePrm()
        val files = FakeFiles()
        store.upsertItem(row("L1", Kind.NOTE, "ada", "101", jsonObj("id" to 101, "body" to "a")))
        store.upsertItem(row("L2", Kind.NOTE, "ada", "102", jsonObj("id" to 102, "body" to "b")))
        // The second write fails; the cleanup then fails too on the delete.
        files.offlineOn = { call -> call.startsWith("put ") && call.endsWith("note-L2.json") }

        val r = runSync { TransportMove.move(store, prm, files, BASE, BOOK, Transport.FILES, conflicts = false) }

        assertEquals(TransportMove.Result.Refused(TransportMove.Reason.WRITE_FAILED), r)
        assertNull(store.transports[BOOK])
        assertTrue(files.fileNames().none { it.endsWith("note-L1.json") }, "the first file was removed again")
        assertEquals(2, store.items(BOOK).size)
    }
}
