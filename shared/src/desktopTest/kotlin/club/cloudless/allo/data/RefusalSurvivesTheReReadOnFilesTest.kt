package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.FileLayout
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Refusals
import club.cloudless.allo.core.Transport
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The same refusal, one transport over (#270).
 *
 * Measured as its own thing rather than assumed from the module's half, which
 * is the lesson of #266 → #268: the two pulls are written separately and the
 * one that was not measured is the one that stays broken. What came out, with
 * a file server answering 400 to the `PUT` of an edit:
 *
 * ```
 * tras el rechazo   refused=false  lo escrito=nada  la lista=0 filas
 * y un sync mas     refused=false  lo escrito=nada  la lista=0 filas
 * ```
 *
 * `readAgain` for files forgets the book's directory etags and clears the rows'
 * own etags, so the next listing reads everything back - and the pull then
 * built each row out of the file it had just read, with no refusal in it.
 */
class RefusalSurvivesTheReReadOnFilesTest {
    private val book = "/carddav/u/work/"
    private val base = "/remote.php/dav/files/ada/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private lateinit var store: SqlStore
    private lateinit var o: Ocrm

    /** What is written under the book's folder on the file server. */
    private val onServer = mutableMapOf<String, String>()

    /** The answer the file server gives to a `PUT`, when it refuses one. */
    private var refuse: Pair<Int, String>? = null

    private fun ocrm() {
        val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        store = SqlStore(db)
        o = Ocrm(
            db,
            Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(book), null))),
            HttpClient(
                MockEngine { request ->
                    val path = request.url.encodedPath
                    val m = request.method.value
                    val xml = headersOf("Content-Type", "application/xml")
                    val json = headersOf("Content-Type", "application/json")
                    when {
                        // No module here, which is what picks the file transport.
                        "prm/api" in path -> respond("""{"message":"Not Found"}""", HttpStatusCode.NotFound, json)
                        m == "MKCOL" -> respond("", HttpStatusCode.Created)
                        m == "PUT" && path.startsWith(base) -> {
                            val no = refuse
                            if (no != null) {
                                respond(no.second, HttpStatusCode.fromValue(no.first), json)
                            } else {
                                onServer[path] = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                                respond("", HttpStatusCode.Created, headersOf("ETag", "\"e-${onServer.size}\""))
                            }
                        }
                        // A contact card, which goes to CardDAV and not here.
                        m == "PUT" -> respond("", HttpStatusCode.Created, headersOf("ETag", "\"e9\""))
                        m == "GET" && path.startsWith(base) ->
                            respond(onServer[path].orEmpty(), HttpStatusCode.OK, json)
                        m == "PROPFIND" -> respond(files(path, request.headers["Depth"] == "1"), HttpStatusCode.MultiStatus, xml)
                        else -> respond(
                            """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:sync-token>t-1</d:sync-token></d:multistatus>""",
                            HttpStatusCode.MultiStatus,
                            xml,
                        )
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
     * A listing whose etags are derived from what is held, so a directory whose
     * contents changed answers a different etag - the Depth 0 etag of the book's
     * root is what stops a sync from reading any further.
     */
    private fun files(path: String, children: Boolean) = buildString {
        append("""<?xml version="1.0"?><d:multistatus xmlns:d="DAV:">""")
        val held = onServer.keys.filter { it.startsWith(path) }
        append(res(path, "v${held.size}", true))
        if (children) {
            val under = held.map { it.removePrefix(path) }
            for (folder in under.filter { "/" in it }.map { it.substringBefore("/") }.distinct()) {
                append(res("$path$folder/", "d-$folder-${held.count { it.startsWith("$path$folder/") }}", true))
            }
            for (file in under.filter { "/" !in it }) {
                append(res("$path$file", "e-$file-${onServer["$path$file"]?.length}", false))
            }
        }
        append("</d:multistatus>")
    }

    private fun note() = store.items(book).first { it.kind == Kind.NOTE }

    /** A note the file server holds, edited into something it answers 400 to. */
    private suspend fun refusedEdit(): Item {
        ocrm()
        o.selectBook(book)
        o.newContact("Ada Lovelace")
        val uid = VCard.parse(store.contacts(book).first().vcard).uid.orEmpty()
        o.add(Kind.NOTE, uid, jsonObj("title" to "nota corta", "body" to "corta"))

        val first = o.syncNow()
        assertEquals(Transport.FILES, first.transport, "el banco: tenia que haber elegido ficheros")
        assertNotNull(note().remoteId, "el banco: el servidor tenia que haberla aceptado")

        refuse = 400 to """{"message":"body: too long for this server"}"""
        o.edit(note().localId, jsonObj("title" to "lo que escribi", "body" to "x".repeat(40)))
        o.syncNow()
        return note()
    }

    @Test
    fun `a refused edit is still marked, and what was written is still there`() = runTest {
        val row = refusedEdit()
        assertTrue(row.rejected, "la relectura de los ficheros se llevaba la marca")
        assertEquals(400, row.rejectedStatus)
        assertEquals("body: too long for this server", Refusals.readable(row.rejectedReason))
        assertEquals("lo que escribi", row.rejectedInput?.string("title"))
        assertEquals(1, o.rejectedRows().size)
    }

    @Test
    fun `the file keeps the version the server took, and the row shows it`() = runTest {
        val row = refusedEdit()
        assertEquals("nota corta", row.data.string("title"), "el servidor nunca acepto el titulo nuevo")
        assertTrue("nota corta" in onServer.values.single(), "ni el fichero de arriba cambio")
    }

    @Test
    fun `it is still marked a sync later`() = runTest {
        refusedEdit()
        o.syncNow()
        val row = note()
        assertTrue(row.rejected, "un sync mas y la marca seguia desapareciendo")
        assertEquals("lo que escribi", row.rejectedInput?.string("title"))
        assertEquals(1, o.rejectedRows().size)
    }

    @Test
    fun `changing it to something the server takes clears the refusal`() = runTest {
        val row = refusedEdit()
        refuse = null
        o.edit(row.localId, jsonObj("title" to "otro titulo", "body" to "corta"))
        o.syncNow()

        val after = note()
        assertFalse(after.rejected, "aceptada, asi que ya no hay nada que decidir")
        assertNull(after.rejectedInput)
        assertEquals(0, o.rejectedRows().size)
        assertTrue("otro titulo" in onServer.values.single(), "y subio sola, sin reencolar nada a mano")
    }

    @Test
    fun `a file this phone has never seen still arrives`() = runTest {
        // The insert half, measured here too: with it removed the whole desktop
        // battery stayed green, because nothing drove a pull that reads a row
        // the phone does not have - a note written from somebody else's phone.
        val row = refusedEdit()
        val folder = row.remoteId!!.substringBefore("/")
        val root = base + ".allo/" + FileLayout.bookDir(book) + "/"
        onServer["$root$folder/note-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee.json"] =
            """{"title":"de otro telefono","body":"escrita en otro sitio","book":"$book","contact":"$folder"}"""
        o.syncNow()

        val arrived = store.items(book).single { it.remoteId.orEmpty().contains("aaaaaaaa") }
        assertEquals("de otro telefono", arrived.data.string("title"))
        assertFalse(arrived.rejected, "llego del servidor, nadie la rechazo")
        // And the refused one is still refused, which is the two halves at once.
        assertTrue(store.items(book).single { it.localId == row.localId }.rejected)
    }

    @Test
    fun `a row the server has never refused carries no mark after a pull`() = runTest {
        ocrm()
        o.selectBook(book)
        o.newContact("Ada Lovelace")
        val uid = VCard.parse(store.contacts(book).first().vcard).uid.orEmpty()
        o.add(Kind.NOTE, uid, jsonObj("title" to "nota corta", "body" to "corta"))
        o.syncNow()
        o.edit(note().localId, jsonObj("title" to "otro titulo", "body" to "corta"))
        o.syncNow()

        val row = note()
        assertFalse(row.rejected, "carrying the columns over must not invent a refusal")
        assertNull(row.rejectedStatus)
        assertNull(row.rejectedInput)
        assertEquals(0, o.rejectedRows().size)
        // And the path it is stored under is still a path, not a module id.
        assertTrue(row.remoteId.orEmpty().endsWith(".json"), "remoteId=${row.remoteId}")
        assertEquals(FileLayout.path(row), row.remoteId)
    }
}
