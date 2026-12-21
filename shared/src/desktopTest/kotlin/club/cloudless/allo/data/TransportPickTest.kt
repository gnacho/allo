package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Transport
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Picking a transport for a book, against a server that answers like one.
 *
 * [club.cloudless.allo.core.TransportTest] has the rule on its own; this is the
 * rule where it is used, because what matters about it is as much when the
 * question is asked as what the answer is - and who gets asked. A sync that
 * probed the module every time would be a request per book per sync, and worse,
 * it would be an answer the app then has to decide whether to believe.
 */
class TransportPickTest {
    private val book = "/carddav/u/contacts/"
    private val connection = Connection(
        server = "http://server.test",
        user = "ada",
        token = "t0ken",
        books = listOf(book),
        expires = null,
    )

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val seen = mutableListOf<HttpRequestData>()

    private val emptyMultistatus =
        """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"></d:multistatus>"""

    private fun rootListing(href: String) = """<?xml version="1.0"?>
        <d:multistatus xmlns:d="DAV:"><d:response>
          <d:href>$href</d:href>
          <d:propstat><d:prop>
            <d:getetag>&quot;1&quot;</d:getetag><d:resourcetype><d:collection/></d:resourcetype>
          </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
        </d:response></d:multistatus>"""

    /**
     * @param module whether the `prm` module answers.
     * @param fileRoots which WebDAV roots exist. Everything else is a 404,
     *   which is what a server says about a root it does not have.
     */
    private fun ocrm(module: Boolean, fileRoots: Set<String> = setOf("/remote.php/dav/files/ada/")): Pair<Ocrm, SqlStore> {
        val engine = MockEngine { request ->
            seen += request
            val path = request.url.encodedPath
            val xml = headersOf("Content-Type", "application/xml")
            when {
                // The address book, which is not what this is about: an empty
                // multistatus is "no contacts", and sync carries on.
                path.startsWith("/carddav") ->
                    respond(emptyMultistatus, HttpStatusCode.MultiStatus, xml)
                path.startsWith("/apps/prm") || path.startsWith("/index.php/apps/prm") || "prm" in path ->
                    if (module) respond("""{"seq":0}""", HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
                    else respond("""{"message":"Not Found"}""", HttpStatusCode.NotFound, headersOf("Content-Type", "application/json"))
                request.method.value == "PROPFIND" && fileRoots.any { path.startsWith(it) } ->
                    respond(rootListing(path), HttpStatusCode.MultiStatus, xml)
                request.method.value == "PROPFIND" ->
                    respond("not found", HttpStatusCode.NotFound)
                request.method.value == "MKCOL" -> respond("", HttpStatusCode.Created)
                else -> respond("", HttpStatusCode.OK)
            }
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        val db = OcrmDatabase(driver)
        val o = Ocrm(db, Secret(ConnectionCode.encode(connection)), HttpClient(engine), allowHttp = true)
        return o to SqlStore(db)
    }

    @Test
    fun `a server with the module uses it, and is not asked about files`() = runTest {
        val (o, store) = ocrm(module = true)
        val state = o.syncNow()

        assertEquals(Transport.MODULE, state.transport)
        assertEquals("module", store.transport(book))
        assertNull(store.fileBase(book), "nothing to look for")
        assertTrue(
            seen.none { it.method.value == "PROPFIND" && "/remote.php/" in it.url.encodedPath },
            "did not go hunting for a file root it has no use for",
        )
    }

    @Test
    fun `a server without the module keeps the rows in files instead of refusing`() = runTest {
        val (o, store) = ocrm(module = false)
        val state = o.syncNow()

        assertEquals(Transport.FILES, state.transport)
        assertEquals("files", store.transport(book))
        // Under the account's own files, in a hidden folder.
        assertEquals("/remote.php/dav/files/ada/.allo/", store.fileBase(book))
    }

    @Test
    fun `the roots are tried in turn until one answers`() = runTest {
        // A server that has no `/remote.php/dav/files/` - the old
        // compatibility root is all it offers.
        val (o, store) = ocrm(module = false, fileRoots = setOf("/remote.php/webdav/"))
        assertEquals(Transport.FILES, o.syncNow().transport)
        assertEquals("/remote.php/webdav/.allo/", store.fileBase(book))
    }

    @Test
    fun `a server with no file root either leaves everything on the phone`() = runTest {
        // No module and no WebDAV root for files. The rows stay where they
        // were written, which is here, and nothing is hidden from anybody. The
        // one thing that must not happen is an app that refuses to work.
        val (o, store) = ocrm(module = false, fileRoots = emptySet())
        val state = o.syncNow()

        assertNull(state.transport)
        assertNull(store.transport(book), "nothing recorded, so the next sync asks again")
        assertNull(state.error, "and this is not an error to show anybody")
    }

    @Test
    fun `the question is asked once and then read from the database`() = runTest {
        val (o, _) = ocrm(module = false)
        o.syncNow()
        val firstRound = seen.size
        val probes = seen.count { "prm" in it.url.encodedPath }
        assertEquals(1, probes, "asked the module once")

        seen.clear()
        o.syncNow()
        assertTrue(seen.none { "prm" in it.url.encodedPath }, "and never again")
        assertTrue(
            seen.none { it.method.value == "PROPFIND" && it.url.encodedPath == "/remote.php/dav/files/ada/" },
            "nor looked for the root again",
        )
        assertTrue(seen.size < firstRound, "${seen.size} vs $firstRound")
    }

    @Test
    fun `a book synced by an older version stays on the module`() = runTest {
        // The upgrade case: rows numbered in the module's database, and no
        // record of a transport because the column did not exist. Offering it
        // the file transport would make every row's name on the server wrong.
        val (o, store) = ocrm(module = true)
        store.setLastSync(book, 1000)

        val state = o.syncNow()
        assertEquals(Transport.MODULE, state.transport)
        assertEquals("module", store.transport(book))
        assertNotNull(store.lastSync(book))
    }

    @Test
    fun `a module that disappears is reported, not worked around`() = runTest {
        // Somebody uninstalls the module from a server the app has been using.
        // The rows are still in its database and the app cannot reach them,
        // which is a server to fix - so it says so, rather than quietly
        // starting a second copy of the history in files beside the first.
        //
        // What the previous version did here was worse than an error message:
        // it read the 404 as "this server has no CRM" and hid every screen
        // that used one.
        val (o, store) = ocrm(module = false)
        store.setTransport(book, "module", null)
        store.setLastSync(book, 1000)

        val state = o.syncNow()
        assertNotNull(state.error, "said out loud")
        assertEquals("module", store.transport(book), "and the rows are still the module's")
    }
}
