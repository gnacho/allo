package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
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
 * An address book that answers without listing what it holds, and everything
 * the run used to abandon because of it.
 *
 * A listing that comes back empty while the phone holds cards is not believed,
 * which is right and is #93: that is what a 207 of refusals looks like, and
 * what a proxy's idea of an answer looks like, and an address book that really
 * was emptied is far rarer than either. The cards stay.
 *
 * What was wrong is that it was reported as [ContactSync.Report.offline], and
 * offline means *stop*. Measured on the real `syncNow`, two paired books with a
 * note waiting in each and a server that lists back whatever it is given except
 * for the first book:
 *
 * ```
 * control                 10 requests, both books end to end, 0 rows waiting
 * first book lists nothing  PUT <card>.vcf, REPORT /carddav/u/work/ - and stop
 *                           2 rows waiting, offline = true
 * again                     REPORT /carddav/u/work/ - and stop
 * ```
 *
 * The phone was not offline: in that same run the server took a card by PUT and
 * answered 201. The book's own notes and tasks were never sent, the other book
 * was asked nothing at all, it never settled, and the screen said the changes
 * would be sent once the network came back - from a network that was working
 * the whole time (#266).
 */
class DoubtedListingDoesNotStopTheRestTest {
    private val blind = "/carddav/u/work/"
    private val other = "/carddav/u/home/"

    private class Secret(private val value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) {}
        override fun clear() {}
    }

    private val seen = mutableListOf<String>()
    private val onServer = mutableSetOf<String>()

    /** What the book's last successful sync was stamped with, before it was lied to. */
    private var stampBefore: Long? = null

    private lateinit var db: OcrmDatabase
    private lateinit var store: SqlStore
    private lateinit var o: Ocrm

    /**
     * @param books what the pairing code names, in order.
     * @param blindBook the one that answers 207 with nothing under it, however
     *   much it is given. Null for the control: a server that lists what it has.
     * @param broken a book that answers 5xx, to keep the two apart.
     */
    private fun ocrm(books: List<String>, blindBook: String? = blind, broken: String? = null, reuse: Boolean = false): Ocrm {
        if (!reuse) {
            db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
            store = SqlStore(db)
        }
        o = Ocrm(
            db,
            Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", books, null))),
            HttpClient(
                MockEngine { request ->
                    val path = request.url.encodedPath
                    seen += "${request.method.value} ${path.substringAfterLast("/v1/").substringBefore("?")}"
                    val xml = headersOf("Content-Type", "application/xml")
                    when {
                        broken != null && path.startsWith(broken) ->
                            respond("", HttpStatusCode.ServiceUnavailable, xml)
                        request.method.value == "POST" && path.contains("/prm/api/") ->
                            respond("""{"id":"r-${seen.size}"}""", HttpStatusCode.Created, headersOf("Content-Type", "application/json"))
                        path.contains("/prm/api/") ->
                            respond("""{"changes":[],"next":0,"more":false}""", HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
                        request.method.value == "PUT" -> {
                            onServer += path
                            respond("", HttpStatusCode.Created, headersOf("ETag", "\"e9\""))
                        }
                        else -> respond(listing(path, blindBook), HttpStatusCode.MultiStatus, xml)
                    }
                },
            ),
            allowHttp = true,
        )
        return o
    }

    private fun listing(path: String, blindBook: String?) = buildString {
        append("""<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">""")
        val held = if (path == blindBook) emptyList() else onServer.filter { it.startsWith(path) }
        for (href in held) {
            append("<d:response><d:href>$href</d:href><d:propstat><d:prop>")
            append("""<d:getetag>"e9"</d:getetag>""")
            append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>")
        }
        // A real one hands back a token, and without one nothing could be
        // learned from an answer whether the code tried to or not: storing
        // `null` reads the same as storing nothing.
        append("<d:sync-token>t-1</d:sync-token></d:multistatus>")
    }

    /** A card and a note in a book, the way somebody writes them. */
    private fun write(book: String, name: String, title: String) {
        o.selectBook(book)
        val c = o.newContact(name)
        o.add(Kind.NOTE, VCard.parse(c.vcard).uid.orEmpty(), jsonObj("title" to title, "body" to ""))
    }

    /** Both books with something of their own in them, already synced once. */
    private suspend fun settled(books: List<String> = listOf(blind, other)): SyncState {
        ocrm(books, blindBook = null)
        write(blind, "Ada Lovelace", "nota de A")
        write(other, "Lord Byron", "nota de B")
        val state = o.syncNow()
        // The listing is only doubted when it comes back empty *and* the phone
        // holds cards, so the setup has to have got cards onto the phone first.
        assertEquals(0, state.pending, "the control: a server that lists what it has syncs everything")
        return state
    }

    /** A fresh note in each book, waiting to be sent. */
    private fun somethingWaitingInBoth() {
        for (book in listOf(blind, other)) {
            o.selectBook(book)
            o.add(
                Kind.NOTE,
                VCard.parse(store.contacts(book).first().vcard).uid.orEmpty(),
                jsonObj("title" to "nota nueva", "body" to ""),
            )
        }
    }

    /**
     * The same two books, synced once against a server that answers properly,
     * and then asked again with the first one answering 207 with nothing in it.
     */
    private suspend fun doubtedRun(books: List<String> = listOf(blind, other)): SyncState {
        settled(books)
        val card = store.contacts(blind).first().href
        // The same database, now being lied to: a book has to have synced
        // before for its listing to be a full one that can be doubted.
        ocrm(books, reuse = true)
        // No token, so this is a full listing - which is every first sync, and
        // every sync after a server refuses the token it was given (RFC 6578).
        // A full listing is the only kind there is anything to doubt about: an
        // incremental one says what changed, not what the book holds.
        store.setSyncToken(blind, null)
        somethingWaitingInBoth()
        // Edited, so this run also has a PUT the server accepts: whatever else
        // is said about it, the phone is not offline while it happens.
        o.editContact(card) { it.set("NICKNAME", "Condesa") }
        // An unmistakable one. Reading the real stamp and comparing it after
        // measures the clock: both runs land in the same millisecond, and the
        // check passed with `setLastSync` called unconditionally - measured, by
        // breaking it exactly that way.
        stampBefore = 1_700_000_000
        store.setLastSync(blind, stampBefore!!)
        seen.clear()
        return o.syncNow()
    }

    private fun asked(book: String) = seen.any { it.endsWith(book) }

    @Test
    fun `the measured failure - the other book is asked, and everything waiting is sent`() = runTest {
        val state = doubtedRun()

        assertTrue(asked(other), "the other book was not asked a single question")
        assertEquals(0, state.pending, "two notes stayed waiting, in a run where a card was accepted")
        assertEquals(0, store.pendingOps().size)
    }

    @Test
    fun `the book that was not believed still sends its own notes and tasks`() = runTest {
        doubtedRun()

        // The trade #103 was about, named in `ContactSync` itself: one card's
        // worth of doubt used to cost every row in the book.
        assertEquals(2, seen.count { it == "POST notes" }, "one note waiting in each book")
    }

    @Test
    fun `the cards are kept, which is what the doubt was for`() = runTest {
        doubtedRun()

        assertEquals(1, store.contacts(blind).size, "an answer that cannot be believed is not a deletion")
        assertNotNull(store.contacts(blind).firstOrNull { !it.isNew }, "and it is the card that was there")
    }

    @Test
    fun `nothing is learned from the answer, so the book is listed afresh`() = runTest {
        doubtedRun()
        seen.clear()

        o.syncNow()

        // The token, not the request: a sync-collection REPORT carrying a
        // token is still a REPORT to that path, so asking whether the book was
        // asked anything answers yes either way - measured, by storing the
        // token anyway and watching this test pass.
        assertNull(store.syncToken(blind), "a token kept here means the book is never listed in full again")
        assertTrue(asked(blind))
        assertEquals(
            stampBefore, store.lastSync(blind),
            "nothing here finished, so nothing may say this book synced just now",
        )
        assertNotNull(store.lastSync(other), "while the book that did sync says so")
    }

    @Test
    fun `the screen is told which book, and is not told the phone is offline`() = runTest {
        val state = doubtedRun()

        assertEquals("doubted-book", state.error)
        assertEquals(listOf(blind), state.doubtedBooks, "`that address book` names nothing when two are paired")
        assertFalse(state.offline, "the server took a card by PUT in this very run")
    }

    @Test
    fun `the answer may not depend on the order the pairing code lists them in`() = runTest {
        val first = doubtedRun(listOf(blind, other))
        onServer.clear()
        val second = doubtedRun(listOf(other, blind))

        assertEquals(first.error, second.error, "the same server and the same fault, in another order")
        assertEquals(first.doubtedBooks, second.doubtedBooks)
        assertEquals(first.pending, second.pending)
    }

    @Test
    fun `a server that is simply broken is still offline, and still stops the run`() = runTest {
        // The distinction asserted rather than assumed: 5xx is nothing to go
        // and look at and nothing else will work either, so the run stops.
        val state = ocrm(listOf(blind, other), blindBook = null, broken = blind).syncNow()

        assertTrue(state.offline)
        assertEquals(emptyList(), state.doubtedBooks)
        assertFalse(asked(other), "there is no point asking the next book over a dead server")
    }
}
