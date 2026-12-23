package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The file transport, end to end against [FakeFiles].
 *
 * These are the tests that decide whether somebody's relationship history
 * survives a sync, so most of them are about losing things rather than about
 * moving them.
 */
class FileSyncTest {
    private val server = FakeFiles()
    private val store = MemoryStore()
    private var clock = 1000L
    private val sync = FileSync(server, store, BASE) { clock }

    /** Where this book's rows end up, as the app works it out. */
    private val root = BASE + FileLayout.bookDir(BOOK) + "/"

    private fun row(
        localId: String,
        kind: Kind = Kind.NOTE,
        contact: String? = "ada",
        body: String = "hola",
        remoteId: String? = null,
        etag: String? = null,
    ) = Item(localId, remoteId, kind, BOOK, contact, jsonObj("body" to body), clock, etag)

    /** A row made on the phone and queued, as `Crm` would leave it. */
    private fun created(localId: String, contact: String? = "ada", body: String = "hola", kind: Kind = Kind.NOTE): Item {
        val item = row(localId, kind, contact, body)
        store.upsertItem(item)
        store.enqueue(PendingOp.Create(store.nextOpId(), localId, kind, BOOK, contact, item.data))
        return item
    }

    /** A row already synced, at a version the server agrees with. */
    private fun synced(localId: String, contact: String? = "ada", body: String = "hola", kind: Kind = Kind.NOTE): Item {
        val item = row(localId, kind, contact, body)
        val path = FileLayout.path(item)
        server.seedFile(root + path, Json.write(jsonObj("body" to body, "book" to BOOK, "contact" to (contact ?: ""))))
        val stored = item.copy(remoteId = path, etag = server.etag(root + path))
        store.upsertItem(stored)
        return stored
    }

    /** Pretend the phone is up to date with every directory it can see. */
    private fun settle() {
        runSync { sync.sync(BOOK) }
        server.calls.clear()
    }

    // --- The empty case ------------------------------------------------------

    @Test
    fun `a book nobody has written to is not an error`() {
        // The folder does not exist, so the root PROPFIND is a 404. That is
        // what a first sync looks like, not a failure - and it used to be the
        // kind of thing that threw on launch, because sync runs when the app
        // opens.
        val report = runSync { sync.sync(BOOK) }
        assertEquals(PrmSync.Report(), report)
        assertTrue(store.items.isEmpty())
    }

    // --- Sending -------------------------------------------------------------

    @Test
    fun `a row made on the phone becomes a file in its contact's folder`() {
        created("L1", body = "una nota")
        val report = runSync { sync.sync(BOOK) }

        assertEquals(1, report.sent)
        val href = root + "ada/note-L1.json"
        assertNotNull(server.body(href), "the file is where the layout says: ${server.fileNames()}")
        // The row knows its name on the server and the version it wrote, so
        // the next sync does not read its own write back.
        val stored = store.items["L1"]!!
        assertEquals("ada/note-L1.json", stored.remoteId)
        assertEquals(server.etag(href), stored.etag)
        assertTrue(store.ops.isEmpty(), "the queue is empty once it is sent")
    }

    @Test
    fun `the file says which contact it belongs to, so the folder is only a hint`() {
        // Which person a row belongs to is read out of the row, never out of
        // the path. That is what makes an awkward UID cost tidiness and
        // nothing else.
        created("L1", contact = "urn:uuid:ada")
        runSync { sync.sync(BOOK) }

        val href = root + "urn%3Auuid%3Aada/note-L1.json"
        val written = Json.parseObject(server.body(href)!!)
        assertEquals("urn:uuid:ada", written.string("contact"))
        assertEquals(BOOK, written.string("book"))
        // And no `id`: on this server the file is the id, and a number from
        // the other transport would mean nothing here.
        assertNull(written.fields["id"])
    }

    @Test
    fun `a row that belongs to the book carries no contact`() {
        created("L1", contact = null, kind = Kind.LIFE_EVENT)
        runSync { sync.sync(BOOK) }
        val written = Json.parseObject(server.body(root + "_book/life_event-L1.json")!!)
        assertNull(written.fields["contact"], "an empty contact would read back as a person called nothing")
    }

    @Test
    fun `a delete queued on the phone removes the file`() {
        val item = synced("L1")
        settle()
        store.deleteItem("L1")
        store.enqueue(PendingOp.Delete(store.nextOpId(), "L1", Kind.NOTE, item.remoteId!!, BOOK))

        val report = runSync { sync.sync(BOOK) }
        assertEquals(1, report.sent)
        assertNull(server.body(root + "ada/note-L1.json"))
        assertTrue(store.ops.isEmpty())
    }

    @Test
    fun `a delete of something already gone is done, not an error`() {
        settle()
        store.enqueue(PendingOp.Delete(store.nextOpId(), "L9", Kind.NOTE, "ada/note-L9.json", BOOK))
        runSync { sync.sync(BOOK) }
        assertTrue(store.ops.isEmpty(), "a 404 on a delete is the outcome asked for")
    }

    @Test
    fun `a dismissed reminder is sent as the row the phone already worked out`() {
        // The module has its own verb for this because the server advances the
        // reminder. Here the phone has already done it - against rules pinned
        // to the server's by generated cases - so there is nothing left but to
        // write the row as it now stands.
        val item = synced("L1", kind = Kind.REMINDER)
        settle()
        store.upsertItem(item.copy(data = jsonObj("body" to "hola", "next_at" to 999L)))
        store.enqueue(PendingOp.Dismiss(store.nextOpId(), "L1", Kind.REMINDER))

        val report = runSync { sync.sync(BOOK) }
        assertEquals(1, report.sent)
        assertEquals(999L, Json.parseObject(server.body(root + "ada/reminder-L1.json")!!).long("next_at"))
        assertTrue(store.ops.isEmpty())
    }

    // --- The descent ---------------------------------------------------------

    @Test
    fun `a sync with nothing to do asks one question`() {
        // The whole argument for this design. Every sync of every ordinary day
        // is this one: the root's etag has not moved, so nothing below it has,
        // and the sync stops there.
        synced("L1")
        synced("L2", contact = "bruno")
        settle()

        val report = runSync { sync.sync(BOOK) }
        assertEquals(PrmSync.Report(), report)
        assertEquals(listOf("propfind 0 ${root.trimEnd('/')}"), server.calls)
    }

    @Test
    fun `only the contact who changed is looked at`() {
        synced("L1")
        synced("L2", contact = "bruno")
        settle()

        // Somebody's other phone edits one of Ada's notes.
        server.touch(root + "ada/note-L1.json", Json.write(jsonObj("body" to "editada", "book" to BOOK, "contact" to "ada")))

        val report = runSync { sync.sync(BOOK) }
        assertEquals(1, report.received)
        assertEquals("editada", store.items["L1"]!!.data.string("body"))
        // Bruno's folder was never opened, which is the point of a directory
        // per contact rather than one per kind.
        assertTrue(server.calls.none { it.contains("bruno") }, "${server.calls}")
    }

    @Test
    fun `a row added on another phone arrives`() {
        synced("L1")
        settle()
        server.seedFile(
            root + "ada/gift-L7.json",
            Json.write(jsonObj("label" to "un libro", "book" to BOOK, "contact" to "ada")),
        )

        val report = runSync { sync.sync(BOOK) }
        assertEquals(1, report.received)
        val got = store.items["L7"]!!
        assertEquals(Kind.GIFT, got.kind)
        assertEquals("ada", got.contact)
        assertEquals("un libro", got.data.string("label"))
        assertEquals("ada/gift-L7.json", got.remoteId)
        assertEquals(server.etag(root + "ada/gift-L7.json"), got.etag, "so the next sync leaves it alone")
    }

    @Test
    fun `a row deleted on another phone goes`() {
        synced("L1")
        synced("L2", body = "la otra")
        settle()
        server.remove(root + "ada/note-L1.json")

        val report = runSync { sync.sync(BOOK) }
        assertEquals(1, report.received)
        assertNull(store.items["L1"])
        assertNotNull(store.items["L2"], "the one still there stays")
    }

    @Test
    fun `clearing somebody's whole folder clears their history`() {
        synced("L1")
        synced("L2", body = "otra")
        synced("L3", contact = "bruno")
        settle()
        server.remove(root + "ada")

        runSync { sync.sync(BOOK) }
        assertNull(store.items["L1"])
        assertNull(store.items["L2"])
        assertNotNull(store.items["L3"])
        assertNull(store.dirs[BOOK to "ada"], "and the phone stops remembering a folder that is gone")
    }

    @Test
    fun `a sync that dies halfway has not read what it did not read`() {
        // The bookkeeping the whole descent rests on, and the order of two
        // writes is all there is to it: the root's etag goes in last, after
        // everything below it, so that a run which stops in the middle leaves
        // the root still looking changed and the next one comes back.
        //
        // Storing it first costs the change for good - the phone would believe
        // it had read a version of the book it never saw.
        //
        // It has to die *after* reading the root, which is what this test used
        // to get wrong: it took the server away before the first request, so
        // there was no root etag to store either way and the two orders were
        // indistinguishable. It passed against both.
        synced("L1")
        settle()
        server.touch(root + "ada/note-L1.json", Json.write(jsonObj("body" to "nueva", "book" to BOOK, "contact" to "ada")))
        // The root is read, says "something below me moved", and then the
        // connection goes while reading the folder that moved.
        server.offlineOn = { it.startsWith("propfind 1 " + root.trimEnd('/') + "/ada") }

        val report = runSync { sync.sync(BOOK) }
        assertTrue(report.offline)
        assertEquals("hola", store.items["L1"]!!.data.string("body"), "nothing came down")

        server.offlineOn = null
        assertEquals(1, runSync { sync.sync(BOOK) }.received, "the next sync still finds it")
        assertEquals("nueva", store.items["L1"]!!.data.string("body"))
    }

    @Test
    fun `something typed while the sync was running is not undone by it`() {
        // A sync is not instant and the phone is not frozen while it runs. The
        // user types, the row is queued, and this run has already taken its
        // snapshot of the queue - so it sends the older text, and then comes to
        // the pull holding a file whose contents are not what is on screen.
        //
        // Reading it in would undo what somebody just wrote, and they would
        // have no reason to suspect it: they typed it, it was there, and a
        // background sync took it away.
        val item = synced("L1")
        settle()
        store.upsertItem(item.copy(data = jsonObj("body" to "version 2")))
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "version 2")))
        // Typed again, mid-request, after this run's snapshot was taken.
        server.onWrite = {
            server.onWrite = null
            store.upsertItem(store.items["L1"]!!.copy(data = jsonObj("body" to "version 3")))
            store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "version 3")))
        }

        runSync { sync.sync(BOOK) }
        assertEquals("version 3", store.items["L1"]!!.data.string("body"), "what the user can see")

        // And the next run sends it, so the two ends agree in the end.
        server.onWrite = null
        assertEquals(1, runSync { sync.sync(BOOK) }.sent)
        assertEquals("version 3", Json.parseObject(server.body(root + "ada/note-L1.json")!!).string("body"))
        assertEquals("version 3", store.items["L1"]!!.data.string("body"))
    }

    @Test
    fun `a folder the server spells differently is still the same folder`() {
        // The failure this guards against is not cosmetic. If the phone did
        // not recognise the directory its rows live in, it would see them as
        // absent from a listing it had read in full - and delete every one of
        // them, on every phone, for good.
        val uid = "urn:uuid:ada"
        synced("L1", contact = uid)
        settle()
        // The same server, answering with the escapes in lower case and the
        // colons not escaped at all. Both are legal.
        server.spell = { it.replace("%3A", "%3a") }

        assertEquals(PrmSync.Report(), runSync { sync.sync(BOOK) }, "nothing moved")
        server.spell = { it.replace("%3A", ":") }
        server.touch(
            root + FileLayout.safe(uid) + "/note-L1.json",
            Json.write(jsonObj("body" to "otra", "book" to BOOK, "contact" to uid)),
        )
        assertEquals(1, runSync { sync.sync(BOOK) }.received)
        assertNotNull(store.items["L1"], "and above all, still here")
        assertEquals("otra", store.items["L1"]!!.data.string("body"))
    }

    // --- Who wins ------------------------------------------------------------

    @Test
    fun `an edit waiting to be sent is not overwritten by the older version up there`() {
        val item = synced("L1")
        settle()
        // Typed on this phone, not yet sent, while the server still holds the
        // previous text. Reading the server's copy over it would undo it.
        store.upsertItem(item.copy(data = jsonObj("body" to "lo que escribi")))
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "lo que escribi")))
        server.touch(root + "ada/note-L1.json", Json.write(jsonObj("body" to "lo de antes", "book" to BOOK, "contact" to "ada")))

        runSync { sync.sync(BOOK) }
        assertEquals("lo que escribi", store.items["L1"]!!.data.string("body"))
        assertEquals("lo que escribi", Json.parseObject(server.body(root + "ada/note-L1.json")!!).string("body"))
    }

    @Test
    fun `an unsent edit is kept when the listing is what finds the file gone`() {
        // The other way this row is met: the push stopped at an earlier op with
        // a status that is nobody's fault, so the edit was never sent, and the
        // listing is what notices the file is not there. That path used to
        // delete the row and count it as lost, with nothing reading the count
        // (#142).
        val item = synced("L1")
        settle()
        // An op ahead of it in the queue that the server will not take now and
        // that says nothing about the content: the run stops there, so the
        // edit below is never sent and never recreates its file.
        store.upsertItem(row("L2", body = "otra"))
        store.enqueue(PendingOp.Create(store.nextOpId(), "L2", Kind.NOTE, BOOK, "ada", jsonObj("body" to "otra")))
        store.upsertItem(item.copy(data = jsonObj("body" to "editada aqui")))
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "editada aqui")))
        server.remove(root + "ada/note-L1.json")
        server.onWrite = { throw ServerException(403, "not now") }

        runSync { sync.sync(BOOK) }

        val kept = store.items["L1"]
        assertNotNull(kept, "the edit nobody has seen is not the thing to throw away")
        assertEquals("editada aqui", kept.data.string("body"))
        assertNull(kept.remoteId, "the path it named is not there any more")
        assertTrue(store.ops.any { it is PendingOp.Create && it.localId == "L1" }, "offered again")
    }

    @Test
    fun `an edit beats a delete made elsewhere, as it does on the module now`() {
        // This used to be the one place the two transports differed, and it was
        // the transport's doing rather than a choice: a PUT to a path nobody is
        // using writes the file, where the module answered 404 and the edit was
        // dropped - silently, as it turned out, since nothing read the count
        // that called it lost (#142).
        //
        // So the edit brings the row back. That is the safe side of the
        // difference - a row that came back can be deleted again, and an edit
        // that was thrown away is gone - and it is what both transports do now.
        // The alternative is `If-Match`, which would turn every ordinary race
        // between two phones into a refusal.
        val item = synced("L1")
        settle()
        store.upsertItem(item.copy(data = jsonObj("body" to "editada aqui")))
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "editada aqui")))
        server.remove(root + "ada/note-L1.json")

        val report = runSync { sync.sync(BOOK) }
        assertEquals(1, report.sent)
        assertEquals("editada aqui", store.items["L1"]!!.data.string("body"))
        assertEquals("editada aqui", Json.parseObject(server.body(root + "ada/note-L1.json")!!).string("body"))
        assertTrue(store.ops.isEmpty())
        // And left in a state the next sync agrees with, rather than one that
        // reads the row back on every sync for ever.
        assertEquals(server.etag(root + "ada/note-L1.json"), store.items["L1"]!!.etag)
        server.calls.clear()
        assertEquals(PrmSync.Report(), runSync { sync.sync(BOOK) })
    }

    @Test
    fun `a row never sent is not deleted for being absent`() {
        // Written with no signal, so there is nothing of it up there to be
        // missing. A pull that read its absence as a deletion would eat it.
        synced("L1")
        settle()
        created("L2", body = "escrita sin cobertura")
        // Make the root move so the sync really does descend and look.
        server.touch(root + "ada/note-L1.json", Json.write(jsonObj("body" to "otra", "book" to BOOK, "contact" to "ada")))

        runSync { sync.sync(BOOK) }
        assertNotNull(store.items["L2"], "still here")
        assertEquals("escrita sin cobertura", Json.parseObject(server.body(root + "ada/note-L2.json")!!).string("body"))
    }

    // --- Rubbish on the server ------------------------------------------------

    @Test
    fun `a file that is not readable JSON does not stop the sync`() {
        // A half-written file, or something a sync client put there. One bad
        // file must not stand between somebody and the rest of their history.
        synced("L1")
        settle()
        server.seedFile(root + "ada/note-L8.json", "{ esto no es JSON")
        server.seedFile(root + "ada/gift-L9.json", Json.write(jsonObj("label" to "bien", "book" to BOOK, "contact" to "ada")))

        val report = runSync { sync.sync(BOOK) }
        assertNull(store.items["L8"])
        assertNotNull(store.items["L9"], "the good one still arrived")
        assertEquals(1, report.received)
    }

    @Test
    fun `somebody else's files in the folder are left alone`() {
        synced("L1")
        settle()
        server.seedFile(root + "ada/notes.txt", "mis cosas")
        server.seedFile(root + "ada/.DS_Store", "x")

        runSync { sync.sync(BOOK) }
        assertEquals(1, store.items.size)
        assertNotNull(server.body(root + "ada/notes.txt"), "and still there afterwards")
        assertTrue(server.calls.none { it.startsWith("get") && it.endsWith(".txt") }, "${server.calls}")
    }

    // --- Failures -------------------------------------------------------------

    @Test
    fun `no network means nothing is lost`() {
        created("L1")
        server.offline = true

        val report = runSync { sync.sync(BOOK) }
        assertTrue(report.offline)
        assertEquals(0, report.sent)
        assertEquals(1, store.ops.size, "still queued")

        server.offline = false
        assertEquals(1, runSync { sync.sync(BOOK) }.sent)
        assertNotNull(server.body(root + "ada/note-L1.json"))
    }

    @Test
    fun `a write that cannot find its path does not delete anybody's row`() {
        // The bug a live run against a real server found on its first attempt,
        // and the worst one in this whole change.
        //
        // The shared outbox read a 404 as "this row is gone on the server" and
        // deleted the local row to match. On the module that is the only thing
        // a 404 can mean, because every request there names a row. On files it
        // means a directory above the file is missing - and the answer to that
        // is to make it, not to throw away what somebody wrote. Two rows went
        // that way before a line of this was reviewed.
        //
        // So the transport says when a row is gone, and this transport never
        // says it about a write.
        created("L1", body = "no quiero perder esto")
        server.noPathYet = true

        val report = runSync { sync.sync(BOOK) }
        assertEquals(0, report.sent)
        assertNotNull(store.items["L1"], "the row is still here")
        assertEquals("no quiero perder esto", store.items["L1"]!!.data.string("body"))
        // Still queued, and the run reported as unfinished. Not reported as a
        // refusal either: nobody has read the row, so there is nothing to tell
        // the user about what they wrote.
        assertEquals(1, store.ops.size, "still waiting to go up")
        assertEquals(emptyList(), report.rejected)
        assertTrue(report.unfinished, "the screens must know something is still pending")
        assertFalse(report.offline, "a 409 is an answer: there is a network and a server on it (#268)")

        // And once the server is itself again, the row goes up untouched.
        server.noPathYet = false
        assertEquals(1, runSync { sync.sync(BOOK) }.sent)
        assertEquals(
            "no quiero perder esto",
            Json.parseObject(server.body(root + "ada/note-L1.json")!!).string("body"),
        )
    }

    @Test
    fun `a refused edit makes the phone read the book again`() {
        // A 4xx that is not a 404 means the server will never accept this op.
        // The phone is now showing something that will never be true, so the
        // remembered etags go and the next sync reads everything back.
        val item = synced("L1")
        settle()
        store.upsertItem(item.copy(data = jsonObj("body" to "no va a entrar")))
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "no va a entrar")))
        server.conflictOn = "/" + (root + "ada/note-L1.json").trim('/')

        val report = runSync { sync.sync(BOOK) }
        assertEquals(1, report.rejected.size)
        assertEquals(412, report.rejected.single().status)
        assertTrue(store.ops.isEmpty(), "an op that will never be accepted is not kept for ever")
        // Read again from the start, which for files means the directory etags
        // are forgotten rather than a cursor rewound.
        assertEquals("hola", store.items["L1"]!!.data.string("body"), "the server's version is what is shown")
    }

    @Test
    fun `a server that sends no etag back is still correct`() {
        // Some do not answer a PUT with one. Then the phone does not know what
        // version it just wrote, so it reads the file back - in the same sync,
        // as it happens, because the pull that follows the push sees a row
        // with no version and no evidence that it is current.
        //
        // One extra GET, and then it settles. The alternative is assuming the
        // write landed unchanged, which is an assumption about somebody else's
        // server, and the thing being assumed away is somebody's data.
        server.quietPut = true
        created("L1")

        val first = runSync { sync.sync(BOOK) }
        assertEquals(1, first.sent)
        assertEquals(1, first.received, "read back rather than assumed")
        assertEquals(server.etag(root + "ada/note-L1.json"), store.items["L1"]!!.etag)
        assertEquals("hola", store.items["L1"]!!.data.string("body"))

        // And from here it is an ordinary row: one question and no answer.
        server.calls.clear()
        assertEquals(PrmSync.Report(), runSync { sync.sync(BOOK) })
        assertEquals(1, server.calls.size, "${server.calls}")
    }

    private companion object {
        const val BASE = "/remote.php/dav/files/me/.allo/"
        const val BOOK = "/addressbooks/users/me/contacts/"
    }
}
