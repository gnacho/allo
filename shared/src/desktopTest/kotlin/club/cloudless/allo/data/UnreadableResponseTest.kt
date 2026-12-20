package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.UnreadableException
import club.cloudless.allo.core.VCard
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
 * What happens when the server answers, successfully, with something that is
 * not what was asked for: a login page, a proxy's own error page, HTML where
 * JSON or a multistatus belongs.
 *
 * Two different things used to go wrong, and the second is the worse one:
 *
 * - the JSON parser threw from inside sync, and sync runs when the app opens,
 *   so the app died on launch and died again on the next launch;
 * - the DAV parser did not throw at all. It read a page of HTML as a
 *   multistatus with no responses in it, and a full sync treats "the server
 *   listed nothing" as "everything here was deleted there".
 *
 * The first test is the crash. The fourth is the deletion, which is why the
 * parser now insists on seeing a `multistatus` before believing an answer.
 */
class UnreadableResponseTest {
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

    private val loginPage = """
        <!DOCTYPE html>
        <html><head><title>Sign in</title></head><body>Please sign in</body></html>
    """.trimIndent()

    /** Answers every request with the same body, the way a proxy in front of
     *  the wrong thing does. */
    private fun engineOf(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        MockEngine { respond(body, status, headersOf("Content-Type", "text/html")) }

    private fun ocrm(engine: MockEngine): Pair<Ocrm, SqlStore> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        val db = OcrmDatabase(driver)
        val o = Ocrm(db, Secret(ConnectionCode.encode(connection)), HttpClient(engine), allowHttp = true)
        return o to SqlStore(db)
    }

    private fun prm(engine: MockEngine) = KtorPrmRemote(Http(Http.client(HttpClient(engine)), connection), connection)
    private fun dav(engine: MockEngine) = KtorDavRemote(Http(Http.client(HttpClient(engine)), connection))

    @Test
    fun `a page of html instead of an answer is a sync error, not a crash`() = runTest {
        val (ocrm, _) = ocrm(engineOf(loginPage))

        // Half of the assertion is that this line returns at all.
        val state = ocrm.syncNow()

        assertEquals("unreadable", state.error)
        assertFalse(state.running)
        assertFalse(state.offline, "the server did answer, so this is not being offline")
        assertNull(state.lastSyncAt, "nothing synced, so nothing should claim it did")
    }

    @Test
    fun `an empty body is unreadable too`() = runTest {
        // A proxy that answers 200 with nothing in it.
        val (ocrm, _) = ocrm(engineOf(""))

        assertEquals("unreadable", ocrm.syncNow().error)
    }

    @Test
    fun `the message says what was being read and what came back`() = runTest {
        val e = runCatching { dav(engineOf(loginPage)).syncCollection(book, null) }.exceptionOrNull()

        assertNotNull(e)
        assertTrue(e is UnreadableException, "was ${e::class.simpleName}: ${e.message}")
        assertTrue(e.message!!.startsWith("sync-collection:"), e.message!!)
        assertTrue(e.message!!.contains("<!DOCTYPE html>"), "the body is the diagnosis: ${e.message}")
    }

    @Test
    fun `contacts already on the phone survive a server that answers with html`() = runTest {
        val (ocrm, store) = ocrm(engineOf(loginPage))
        store.upsertContact(StoredContact(book + "ada.vcf", book, "etag-1", VCard.create("ada", "Ada").write()))
        // No sync token, so this is a full sync: the one that works out what
        // was deleted on the server from what the server did not list.
        assertNull(store.syncToken(book))

        ocrm.syncNow()

        assertEquals(1, store.contacts(book).size, "a page of HTML must not empty the address book")
        assertEquals("Ada", store.contacts(book).single().let { VCard.parse(it.vcard).formattedName })
    }

    @Test
    fun `html with a 200 means the CRM is not there, rather than being a yes`() = runTest {
        // Only the status used to be looked at, so this answered true and the
        // next request walked straight into the parser.
        assertFalse(prm(engineOf(loginPage)).available(book))
    }

    @Test
    fun `a real answer still reads`() = runTest {
        assertTrue(prm(engineOf("""{"changes":[],"next":7,"more":false}""")).available(book))
        assertEquals(7, prm(engineOf("""{"changes":[],"next":7,"more":false}""")).changes(book, 0, 500).next)

        val multistatus = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:sync-token>t-9</d:sync-token></d:multistatus>"""
        assertEquals("t-9", dav(engineOf(multistatus)).syncCollection(book, null).token)
    }
}
