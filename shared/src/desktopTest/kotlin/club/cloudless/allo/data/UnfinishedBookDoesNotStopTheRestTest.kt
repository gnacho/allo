package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.FileLayout
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A book whose notes and tasks did not all get through, and the books after it.
 *
 * Issue #268, and the same mistake as #262 and #266 one transport over. The
 * file transport reported *this run did not finish* as the phone being offline,
 * and `syncNow` leaves the loop over the books on offline, so a folder listing
 * that came back with nothing in it - a 207 of refusals, a proxy in a bad mood -
 * cost every book listed after it, run after run, while the server was
 * answering 201 to the PUT in that same run.
 *
 * Measured against the real `syncNow` and a real database, rather than against
 * `FileSync` on its own: what was wrong was not what `FileSync` decided, which
 * is #93 and is right, but which field it said it in and what the loop above it
 * did about that.
 */
class UnfinishedBookDoesNotStopTheRestTest {
    private val blind = "/carddav/u/work/"
    private val other = "/carddav/u/home/"
    private val base = "/remote.php/dav/files/ada/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private lateinit var db: OcrmDatabase
    private lateinit var store: SqlStore
    private lateinit var o: Ocrm

    private val seen = mutableListOf<String>()
    private val onServer = mutableListOf<String>()
    private val cards = mutableListOf<String>()

    /** The first book's folder listing comes back with no folders in it. */
    private var blindFiles = false

    /** The first book's folders cannot be made: a 409 to MKCOL. */
    private var noFolders = false

    /** Nothing answers at all, which is what being offline really is. */
    private var unreachable = false

    /**
     * A folder inside the first book refuses one of its own files.
     *
     * The root listing is perfectly believable here - the folders are all
     * there - so this is the other half of the same channel: what is missing
     * from a listing that refused part of itself is not evidence of anything,
     * and the folder's etag must not be written down as seen.
     */
    private var refuseFile = false

    private fun rootOf(book: String) = base + ".allo/" + FileLayout.bookDir(book) + "/"

    private fun ocrm() {
        db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        store = SqlStore(db)
        o = Ocrm(
            db,
            Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(blind, other), null))),
            HttpClient(
                MockEngine { request ->
                    val path = request.url.encodedPath
                    val m = request.method.value
                    seen += "$m $path"
                    val xml = headersOf("Content-Type", "application/xml")
                    when {
                        unreachable && path.startsWith(base) -> throw java.io.IOException("no route")
                        // No module on this server, which is what picks files.
                        "prm/api" in path ->
                            respond("""{"message":"Not Found"}""", HttpStatusCode.NotFound, headersOf("Content-Type", "application/json"))
                        m == "MKCOL" && noFolders && path.startsWith(rootOf(blind)) ->
                            respond("", HttpStatusCode.Conflict)
                        m == "MKCOL" -> respond("", HttpStatusCode.Created)
                        m == "PUT" && path.startsWith(base) -> {
                            onServer += path
                            respond("", HttpStatusCode.Created, headersOf("ETag", "\"e9\""))
                        }
                        m == "PUT" -> {
                            cards += path
                            respond("", HttpStatusCode.Created, headersOf("ETag", "\"e9\""))
                        }
                        m == "PROPFIND" ->
                            respond(files(path, request.headers["Depth"] == "1"), HttpStatusCode.MultiStatus, xml)
                        m == "GET" && path.startsWith(base) ->
                            respond("""{"title":"x","body":""}""", HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
                        else -> respond(listing(path), HttpStatusCode.MultiStatus, xml)
                    }
                },
            ),
            allowHttp = true,
        )
    }

    private fun res(href: String, etag: String, collection: Boolean) = buildString {
        append("<d:response><d:href>$href</d:href><d:propstat><d:prop>")
        append("""<d:getetag>"$etag"</d:getetag>""")
        if (collection) append("<d:resourcetype><d:collection/></d:resourcetype>")
        append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>")
    }

    /**
     * What the file server says about a collection: itself, and - at Depth 1 -
     * whatever has been written under it.
     *
     * The collection's own etag moves whenever anything under it does, the way
     * a real one does, so the cheap Depth 0 check never short-circuits a run
     * that ought to look inside.
     */
    private fun files(path: String, children: Boolean) = buildString {
        append("""<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">""")
        val held = onServer.filter { it.startsWith(path) }
        append(res(path, "v${held.size}", true))
        if (children && !(blindFiles && path == rootOf(blind))) {
            val under = held.map { it.removePrefix(path) }
            for (folder in under.filter { "/" in it }.map { it.substringBefore("/") }.distinct()) {
                append(res("$path$folder/", "d-$folder-${held.count { it.startsWith("$path$folder/") }}", true))
            }
            for (file in under.filter { "/" !in it }) append(res("$path$file", "e9", false))
            if (refuseFile && path.startsWith(rootOf(blind)) && path != rootOf(blind)) {
                append("<d:response><d:href>${path}note-elsewhere.json</d:href><d:propstat>")
                append("<d:prop/><d:status>HTTP/1.1 403 Forbidden</d:status></d:propstat></d:response>")
            }
        }
        append("</d:multistatus>")
    }

    /** The address books, which are not what this is about: they answer properly. */
    private fun listing(path: String) = buildString {
        append("""<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">""")
        for (href in cards.filter { it.startsWith(path) }) append(res(href, "e9", false))
        append("<d:sync-token>t-1</d:sync-token></d:multistatus>")
    }

    /** A card and a note in a book, the way somebody writes them. */
    private fun write(book: String, name: String, title: String) {
        o.selectBook(book)
        val c = o.newContact(name)
        o.add(Kind.NOTE, VCard.parse(c.vcard).uid.orEmpty(), jsonObj("title" to title, "body" to ""))
    }

    private fun note(book: String, title: String) {
        o.selectBook(book)
        o.add(
            Kind.NOTE,
            VCard.parse(store.contacts(book).first().vcard).uid.orEmpty(),
            jsonObj("title" to title, "body" to ""),
        )
    }

    private fun notesUnder(book: String) = onServer.count { it.startsWith(rootOf(book)) }

    private fun asked(book: String) = seen.any { book in it || rootOf(book) in it }

    /** Both books settled on the file transport, with rows of their own in them. */
    private suspend fun settled(): SyncState {
        ocrm()
        write(blind, "Ada Lovelace", "nota de A")
        write(other, "Lord Byron", "nota de B")
        val state = o.syncNow()
        assertEquals(0, state.pending, "the control: a server that answers properly syncs both books")
        assertEquals(club.cloudless.allo.core.Transport.FILES, state.transport, "on the file transport")
        assertEquals(2, onServer.size, "a note in each book, on the server")
        seen.clear()
        return state
    }

    /** A fresh note in each book, waiting to go up. */
    private fun somethingWaitingInBoth() {
        note(blind, "segunda de A")
        note(other, "segunda de B")
    }

    /** Settled, then asked again with the first book's folder listing blind. */
    private suspend fun blindRun(): SyncState {
        settled()
        somethingWaitingInBoth()
        blindFiles = true
        return o.syncNow()
    }

    @Test
    fun `a folder listing with nothing in it does not stop the next book`() = runTest {
        val state = blindRun()

        assertTrue(asked(other), "the next book was asked nothing at all before this (#268)")
        assertEquals(2, notesUnder(other), "and its note went up")
        assertEquals(0, state.pending, "so nothing is left waiting")
    }

    @Test
    fun `and the phone is not called offline`() = runTest {
        val state = blindRun()

        assertFalse(state.offline, "the server took a note by PUT in this very run")
        assertEquals("unfinished-book", state.error, "said as what it is instead")
        assertEquals(listOf(blind), state.unfinishedBooks, "and the book is named, not `that address book`")
    }

    @Test
    fun `the rows under the book are kept`() = runTest {
        blindRun()

        assertEquals(2, store.items(blind).size, "what #93 is about: a listing is not evidence of a deletion")
    }

    @Test
    fun `the book is listed afresh next time, not skipped on its etag`() = runTest {
        settled()
        somethingWaitingInBoth()
        // An unmistakable note of what the phone had seen. Reading the real one
        // and comparing it after reads the same whether the etag was written or
        // not when the run happens to make no difference to it.
        store.setDirEtag(blind, "", "seen-before")
        blindFiles = true
        o.syncNow()

        assertEquals(
            "seen-before",
            store.dirEtag(blind, ""),
            "a note saying the phone has seen this version would not be true: the listing was ignored",
        )
        seen.clear()
        o.syncNow()
        assertTrue(
            seen.any { it.startsWith("PROPFIND ${rootOf(blind)}") },
            "the whole point of not writing the etag down: the book gets asked again",
        )
    }

    @Test
    fun `and it is not counted as synced`() = runTest {
        settled()
        somethingWaitingInBoth()
        // Two syncs in a row land in the same millisecond, so comparing the
        // real stamps would measure the clock. These are unmistakable.
        store.setLastSync(blind, 1_700_000_000)
        store.setLastSync(other, 1_700_000_000)
        blindFiles = true
        o.syncNow()

        assertEquals(1_700_000_000, store.lastSync(blind), "nothing here finished, so no screen may say it is up to date")
        assertTrue((store.lastSync(other) ?: 0) > 1_700_000_000, "while the book that did finish is up to date")
    }

    @Test
    fun `a folder that cannot be made is the same kind of unfinished`() = runTest {
        settled()
        somethingWaitingInBoth()
        noFolders = true
        val state = o.syncNow()

        assertFalse(state.offline, "a 409 is an answer: the server is there")
        assertEquals("unfinished-book", state.error)
        assertEquals(listOf(blind), state.unfinishedBooks)
        assertTrue(asked(other), "and the book after it still got synced")
        assertEquals(2, notesUnder(other), "note and all")
        assertEquals(1, store.waitingToSendCount(), "with the one that could not be written still waiting")
    }

    @Test
    fun `a folder that refused part of itself leaves the book unfinished`() = runTest {
        settled()
        somethingWaitingInBoth()
        store.setDirEtag(blind, "", "seen-before")
        refuseFile = true
        val state = o.syncNow()

        assertFalse(state.offline, "a refusal is an answer, and the PUT in this run was taken")
        assertEquals("unfinished-book", state.error)
        assertEquals(listOf(blind), state.unfinishedBooks)
        assertTrue(asked(other), "and the book after it was still synced")
        assertEquals(2, notesUnder(other))
        // The root listing itself was believable here, so this is the guard the
        // blind listing never reaches: a book with a folder that would not tell
        // the phone everything has not been seen at this version either, and an
        // etag saying it has would stop every later sync at the Depth 0 check.
        assertEquals("seen-before", store.dirEtag(blind, ""), "not seen, so not written down")
    }

    @Test
    fun `a server that cannot be reached does stop the run`() = runTest {
        settled()
        somethingWaitingInBoth()
        unreachable = true
        val state = o.syncNow()

        assertTrue(state.offline, "this is what being offline is: nothing to talk to")
        assertEquals(emptyList(), state.unfinishedBooks, "and not one book's business")
    }

    @Test
    fun `and it heals by itself once the server answers properly`() = runTest {
        blindRun()
        blindFiles = false
        val state = o.syncNow()

        assertNull(state.error, "nothing left to say")
        assertFalse(state.offline)
        assertNotNull(store.dirEtag(blind, ""), "now the phone has seen a version of the book")
        assertNotNull(store.lastSync(blind), "and it is up to date with it")
    }
}
