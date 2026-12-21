package club.cloudless.allo.data

import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.MemoryStore
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.core.FileLayout
import club.cloudless.allo.core.FileSync
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Json
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.PendingOp
import club.cloudless.allo.core.PrmSync
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The file transport against a real server, rather than against a fake of one.
 *
 * Skipped unless `ALLO_LIVE_SERVER`, `ALLO_LIVE_USER` and `ALLO_LIVE_TOKEN`
 * are set, so CI and anybody checking out the repository are unaffected. It is
 * here rather than in a scratch script because the assumptions it checks are
 * about somebody else's software, and those go stale: a server changes, and the
 * thing to do is run this again rather than remember what it said once.
 *
 *     ALLO_LIVE_SERVER=https://cloud.example \
 *     ALLO_LIVE_USER=me ALLO_LIVE_TOKEN=... \
 *     ./gradlew :shared:desktopTest --tests '*LiveFileSyncTest*'
 *
 * It writes under `.allo-live-test/` in the account's own files and deletes it
 * again, so it does not touch anything of the user's.
 */
class LiveFileSyncTest {
    private val server = System.getenv("ALLO_LIVE_SERVER")
    private val user = System.getenv("ALLO_LIVE_USER")
    private val token = System.getenv("ALLO_LIVE_TOKEN")

    private val live get() = !server.isNullOrEmpty() && !user.isNullOrEmpty() && !token.isNullOrEmpty()

    @Test
    fun `a whole cycle against a real server`() {
        if (!live) {
            println("LiveFileSyncTest: skipped, ALLO_LIVE_* not set")
            return
        }
        val connection = Connection(server!!.trimEnd('/'), user!!, token!!, listOf(BOOK))
        val http = Http(Http.client(HttpClient(CIO)), connection)
        val remote = KtorFileRemote(http)
        val base = "/remote.php/dav/files/$user/.allo-live-test/"
        val store = MemoryStore()
        var clock = 1L
        val sync = FileSync(remote, store, base) { clock }
        val root = base + FileLayout.bookDir(BOOK) + "/"

        runBlocking {
            try {
                // 1. A first sync of a book nothing has ever been written to.
                //    The folder is not there, so this is a 404 that must not
                //    be an error: sync runs when the app opens.
                assertEquals(PrmSync.Report(), sync.sync(BOOK), "first sync of an empty book")

                // 2. Two rows made on the phone, one of them under a UID that
                //    needs escaping - which is the case the server was
                //    measured to answer back *unescaped*.
                val awkward = "urn:uuid:4fbe8971-live"
                queue(store, "L1", Kind.NOTE, "ada-live", "hola")
                queue(store, "L2", Kind.GIFT, awkward, "un libro")
                val sent = sync.sync(BOOK)
                assertEquals(2, sent.sent, "both written: $sent")
                assertTrue(store.ops.isEmpty(), "and the queue is empty")

                // The server really has them, where the layout says.
                assertNotNull(remote.read(root + "ada-live/note-L1.json"))
                assertNotNull(remote.read(root + FileLayout.safe(awkward) + "/gift-L2.json"))
                // And the phone knows which version it wrote, from the PUT
                // itself - measured: this server answers a PUT with an ETag
                // that matches the one a PROPFIND then reports.
                assertNotNull(store.items["L1"]!!.etag, "etag from the PUT")

                // 3. The point of the whole design: a sync with nothing to do
                //    asks one question and stops.
                assertEquals(PrmSync.Report(), sync.sync(BOOK), "nothing moved")

                // 4. A change made by somebody else's phone.
                remote.write(
                    root + "ada-live/note-L1.json",
                    Json.write(jsonObj("body" to "editada fuera", "book" to BOOK, "contact" to "ada-live")),
                    null,
                    create = false,
                )
                clock++
                val pulled = sync.sync(BOOK)
                assertEquals(1, pulled.received, "the edit came down")
                assertEquals("editada fuera", store.items["L1"]!!.data.string("body"))
                // The row under the awkward UID is still here: this is where a
                // phone that did not recognise the folder name would have
                // deleted it.
                assertNotNull(store.items["L2"], "the escaped folder was recognised")

                // 5. A delete made elsewhere.
                remote.remove(root + "ada-live/note-L1.json", null)
                clock++
                sync.sync(BOOK)
                assertNull(store.items["L1"], "gone here too")
                assertNotNull(store.items["L2"])

                // 6. And a delete from this phone.
                val gift = store.items["L2"]!!
                store.deleteItem("L2")
                store.enqueue(PendingOp.Delete(store.nextOpId(), "L2", Kind.GIFT, gift.remoteId!!, BOOK))
                assertEquals(1, sync.sync(BOOK).sent)
                assertNull(remote.read(root + FileLayout.safe(awkward) + "/gift-L2.json"))
            } finally {
                runCatching { remote.remove(base, null) }
            }
        }
    }

    private fun queue(store: MemoryStore, id: String, kind: Kind, contact: String, body: String) {
        val field = if (kind == Kind.GIFT) "label" else "body"
        val data = jsonObj(field to body)
        store.upsertItem(Item(id, null, kind, BOOK, contact, data, 1))
        store.enqueue(PendingOp.Create(store.nextOpId(), id, kind, BOOK, contact, data))
    }

    private companion object {
        const val BOOK = "/remote.php/dav/addressbooks/users/live/contacts/"
    }
}
