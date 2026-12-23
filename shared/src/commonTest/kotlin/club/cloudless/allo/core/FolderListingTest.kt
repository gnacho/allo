package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val BASE = "/remote.php/dav/files/me/.allo/"
private const val BOOK = "/addressbooks/users/me/contacts/"

/**
 * What one person's folder listing is worth (#102, #103).
 *
 * [FileSyncTest] covers the top of `pull`, where #93 taught the sync that a
 * listing it could not believe is not grounds for deleting anybody's rows. The
 * descent into a single contact's folder had none of that, and the rows under
 * one person's folder are no less theirs than the whole book is. Measured
 * before the fix, with the files still sitting on the server:
 *
 * ```
 * one file in the folder refused (403):  rows [n1, n2, n3] -> [n1, n3]
 * the folder lists nothing at all:       rows [m1, m2, m3] -> []
 * ```
 *
 * Both runs reported themselves finished and wrote down the folder's etag, so
 * the phone would not have looked inside again.
 */
class FolderListingTest {
    private val server = FakeFiles()
    private val store = MemoryStore()
    private var clock = 1000L
    private val sync = FileSync(server, store, BASE) { clock }
    private val root = BASE + FileLayout.bookDir(BOOK) + "/"

    /** A row already synced, at a version the server agrees with. */
    private fun synced(localId: String, contact: String = "ada", body: String = "hola"): Item {
        val item = Item(localId, null, Kind.NOTE, BOOK, contact, jsonObj("body" to body), clock, null)
        val path = FileLayout.path(item)
        server.seedFile(root + path, Json.write(jsonObj("body" to body, "book" to BOOK, "contact" to contact)))
        store.upsertItem(item.copy(remoteId = path, etag = server.etag(root + path)))
        return item
    }

    private fun fileOf(localId: String, contact: String = "ada") =
        root + contact + "/" + FileLayout.name(Kind.NOTE, localId)

    private fun rows() = store.items(BOOK).map { it.localId }.sorted()

    private fun settle() {
        runSync { sync.sync(BOOK) }
        server.calls.clear()
    }

    @Test
    fun `a file the folder listing refused is not a row to delete`() {
        for (id in listOf("n1", "n2", "n3")) synced(id)
        settle()

        // A share pulled while the sync runs, or any server that answers a 207
        // of refusals: the folder lists two of its three files.
        server.refuse = { if (it.endsWith(FileLayout.name(Kind.NOTE, "n2"))) 403 else null }
        server.bump(root + "ada")
        val r = runSync { sync.sync(BOOK) }

        assertEquals(listOf("n1", "n2", "n3"), rows(), "a refused file is not a deleted file")
        // Still "the run did not finish", and still said - on its own now, not
        // by calling the phone offline, which is what `syncNow` stops the
        // whole run on: it cost every book listed after this one, in runs
        // where the server had just accepted a PUT (#268).
        assertTrue(r.unfinished, "the run did not finish: it believed none of that listing")
        assertFalse(r.offline, "the server answered, so this is not being offline")
        assertEquals(0, r.received)

        // And it has to come back to it. Writing down either etag would be a
        // note saying this version of the folder has been seen, which would
        // stop the cheap Depth 0 check at the root and shut the book.
        server.refuse = null
        server.calls.clear()
        runSync { sync.sync(BOOK) }
        assertTrue(server.calls.any { it == "propfind 1 ${(root + "ada").trimEnd('/')}" }, "${server.calls}")
        assertEquals(listOf("n1", "n2", "n3"), rows())
    }

    @Test
    fun `a folder that will not say what is in it keeps every row`() {
        for (id in listOf("m1", "m2", "m3")) synced(id)
        settle()

        server.hideChildrenOf = { it.endsWith("/ada") }
        server.bump(root + "ada")
        val r = runSync { sync.sync(BOOK) }

        assertEquals(listOf("m1", "m2", "m3"), rows(), "nothing was deleted up there")
        assertTrue(r.unfinished)
        assertEquals(0, r.received)
        // The files never moved, which is the whole point: the phone was about
        // to delete the only local copy of rows that are still on the server.
        assertEquals(3, server.fileNames().count { it.endsWith(".json") })
    }

    @Test
    fun `a folder emptied for real is emptied here too`() {
        // The cost side of asking, and the reason the root's heuristic would
        // not do here: clearing one person's history is an everyday thing, and
        // a rule that kept rows whenever a folder came back empty would keep
        // them for ever.
        for (id in listOf("m1", "m2", "m3")) synced(id)
        settle()

        for (id in listOf("m1", "m2", "m3")) server.remove(fileOf(id))
        val r = runSync { sync.sync(BOOK) }

        assertEquals(emptyList(), rows())
        assertFalse(r.unfinished, "the run finished: the server answered for every one of them")
        assertEquals(3, r.received)

        // Settled, so the next sync is the cheap one again.
        server.calls.clear()
        runSync { sync.sync(BOOK) }
        assertEquals(1, server.calls.size, "${server.calls}")
    }

    @Test
    fun `the server is only asked about files that are about to go`() {
        for (id in listOf("n1", "n2", "n3")) synced(id)
        settle()

        // An ordinary change: one row edited elsewhere, nothing missing.
        server.touch(fileOf("n2"), Json.write(jsonObj("body" to "nuevo", "book" to BOOK, "contact" to "ada")))
        val r = runSync { sync.sync(BOOK) }

        assertEquals(1, r.received)
        assertEquals(
            listOf(
                "propfind 0 ${root.trimEnd('/')}",
                "propfind 1 ${root.trimEnd('/')}",
                "propfind 1 ${(root + "ada").trimEnd('/')}",
                "get ${fileOf("n2")}",
            ),
            server.calls.toList(),
        )
    }

    @Test
    fun `a refusal over somebody else's file still reopens the folder`() {
        // Nothing of ours is missing, so nothing is asked about and nothing is
        // deleted - but a listing that would not name one of its files may be
        // hiding a row written on another phone, and an etag written down here
        // is what stops the next sync looking.
        synced("n1")
        settle()

        server.seedFile(root + "ada/note-elsewhere.json", Json.write(jsonObj("body" to "otro", "book" to BOOK, "contact" to "ada")))
        server.refuse = { if (it.endsWith("note-elsewhere.json")) 403 else null }
        val first = runSync { sync.sync(BOOK) }
        assertTrue(first.unfinished)
        assertEquals(listOf("n1"), rows())

        server.refuse = null
        val second = runSync { sync.sync(BOOK) }
        assertEquals(listOf("elsewhere", "n1"), rows(), "the row it would not name arrives once it does")
        assertEquals(1, second.received)
    }

    @Test
    fun `a folder cleared while the sync runs does not stop the rest of the book`() {
        synced("p1", contact = "ada")
        synced("q1", contact = "byron")
        settle()

        server.touch(fileOf("p1"), Json.write(jsonObj("body" to "nuevo", "book" to BOOK, "contact" to "ada")))
        server.touch(fileOf("q1", "byron"), Json.write(jsonObj("body" to "nuevo", "book" to BOOK, "contact" to "byron")))
        // Somebody clears ada's history between the root listing and the
        // descent into her folder.
        var cleared = false
        server.onList = { h ->
            if (!cleared && h.endsWith("/ada")) {
                cleared = true
                server.remove(root + "ada")
            }
        }

        val first = runSync { sync.sync(BOOK) }
        assertTrue(first.unfinished, "unfinished, which is what it is")
        // byron is in the same book and had nothing to do with it. Before this
        // the 404 left `sync` as `server 404` and he was never looked at.
        assertEquals("nuevo", store.items(BOOK).first { it.localId == "q1" }.data.string("body"))

        server.onList = null
        val second = runSync { sync.sync(BOOK) }
        assertEquals(listOf("q1"), rows(), "ada's rows go with her folder, on the next pass")
        assertFalse(second.unfinished)
    }

    @Test
    fun `a token that expires halfway through a descent still asks for a sign-in`() {
        // Reading every refusal from a folder as "it went away" would be
        // comfortable and wrong: the run would look merely unfinished, for
        // ever, and nothing would ever say what to do about it. Only a 404
        // names the folder as absent (#96's reading of a status addressed to
        // one thing); the rest belong to whoever is watching the screen.
        synced("n1")
        settle()
        server.touch(fileOf("n1"), Json.write(jsonObj("body" to "nuevo", "book" to BOOK, "contact" to "ada")))
        server.refuseListing = { if (it.endsWith("/ada")) 401 else null }

        val e = runSync {
            try {
                sync.sync(BOOK); null
            } catch (ex: ServerException) {
                ex
            }
        }
        assertEquals(401, e?.status)
    }

    @Test
    fun `a folder the server refuses is not a folder that went away`() {
        synced("n1")
        settle()
        server.refuse = { if (it.endsWith("/ada")) 403 else null }
        server.bump(root + "ada")
        val r = runSync { sync.sync(BOOK) }
        // A 403 on the folder itself is #93's case and is already handled at
        // the root: the folder is not listed, so nothing of ada's is touched.
        assertEquals(listOf("n1"), rows())
        assertTrue(r.unfinished)
    }
}
