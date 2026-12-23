package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Refusals
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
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
 * A refusal outlives the re-read the refusal itself asks for (#270).
 *
 * `refused_hint` promises that what was written is kept and that opening one to
 * change it sends it again. #138 settled that for a refused *create* and #234
 * for the wording of a refused *edit*, and both were measured over
 * `Outbox.push` with the re-read stubbed as a counter. Run over a whole
 * `syncNow`, with a server whose change log answers, it came out like this:
 *
 * ```
 * el pull responde      refused=false  razon=nada  lo escrito=nada  la lista=0 filas
 * el pull no devuelve nada (control)   refused=true   title: not allowed  conservado  1 fila
 * ```
 *
 * The mechanism is why: a content 4xx drops the op, marks the row and reads the
 * book again from the start so the phone stops showing an edit that will never
 * land. The pull then rebuilt the row out of the server's answer - and a
 * server's answer carries nothing about a refusal, so every refusal column went
 * back to its default in the same run that had just written them.
 *
 * So this drives the real `syncNow` against a module that refuses, and asserts
 * on the database afterwards rather than on the report, because the report is
 * in memory and the next run starts it at zero, which was #138's bug.
 *
 * The server's version replacing [Item.data] stays: that is deliberate, and
 * `the row shows the server's version` is here to keep it that way.
 */
class RefusalSurvivesTheReReadTest {
    private val book = "/carddav/u/work/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private lateinit var store: SqlStore
    private lateinit var o: Ocrm

    /** What the module holds, by id, so what it was told can be checked. */
    private val onServer = mutableMapOf<String, String>()

    /**
     * The module's change log, which a bench answering `{"changes":[]}` to
     * everything does not have - and without it the book is never read again,
     * which is the one thing this is about.
     */
    private val log = mutableListOf<String>()

    /** The answer the module gives to a write, when it refuses one. */
    private var refuse: Pair<Int, String>? = null

    /** A server that hands nothing back, to tell the push's doing from the pull's. */
    private var freezeLog = false

    private fun body(request: HttpRequestData) =
        (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString()?.trim().orEmpty()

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
                    val json = headersOf("Content-Type", "application/json")
                    when {
                        "prm/api" in path && (m == "POST" || m == "PUT") -> {
                            val no = refuse
                            if (no != null) {
                                respond(no.second, HttpStatusCode.fromValue(no.first), json)
                            } else {
                                val id = if (m == "POST") "r-${onServer.size + 1}" else path.substringAfterLast("/")
                                val sent = body(request)
                                // The answer carries back what was sent plus the
                                // id, as the module's does. A bench answering
                                // only `{"id":…}` makes the sync look like it
                                // wipes rows, which it does not.
                                val kept = if (sent.length > 2) sent.dropLast(1) + ""","id":"$id"}""" else """{"id":"$id"}"""
                                onServer[id] = kept
                                val coll = path.substringBefore("/$id").substringAfterLast("/")
                                val wire = Kind.entries.first { it.collection == coll }.wire
                                log += """{"seq":${log.size + 1},"kind":"$wire","op":"upsert","id":"$id","item":$kept}"""
                                respond(kept, if (m == "POST") HttpStatusCode.Created else HttpStatusCode.OK, json)
                            }
                        }
                        "prm/api" in path && m == "DELETE" -> respond("", HttpStatusCode.NoContent)
                        "prm/api" in path -> {
                            val since = request.url.parameters["since"]?.toLongOrNull() ?: 0L
                            val page = if (freezeLog) emptyList() else log.drop(since.toInt())
                            respond(
                                """{"changes":[${page.joinToString(",")}],"next":${log.size},"more":false}""",
                                HttpStatusCode.OK,
                                json,
                            )
                        }
                        m == "PUT" -> respond("", HttpStatusCode.Created, headersOf("ETag", "\"e9\""))
                        else -> respond(
                            """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:sync-token>t-1</d:sync-token></d:multistatus>""",
                            HttpStatusCode.MultiStatus,
                            headersOf("Content-Type", "application/xml"),
                        )
                    }
                },
            ),
            allowHttp = true,
        )
    }

    private fun note() = store.items(book).first { it.kind == Kind.NOTE }

    /** A note the module has accepted and holds, which is what an edit needs. */
    private suspend fun accepted(): Item {
        ocrm()
        o.selectBook(book)
        o.newContact("Ada Lovelace")
        val uid = VCard.parse(store.contacts(book).first().vcard).uid.orEmpty()
        o.add(Kind.NOTE, uid, jsonObj("title" to "nota corta", "body" to "corta"))
        o.syncNow()
        return note().also { assertNotNull(it.remoteId, "el banco: el modulo tenia que haberla aceptado") }
    }

    /** That note edited into something the module answers 400 to, synced. */
    private suspend fun refusedEdit(): Item {
        val row = accepted()
        refuse = 400 to """{"message":"title: not allowed"}"""
        o.edit(row.localId, jsonObj("title" to "lo que escribi", "body" to "nuevo cuerpo"))
        o.syncNow()
        return note()
    }

    @Test
    fun `a refused edit is still marked after the run that re-read the book`() = runTest {
        val row = refusedEdit()
        assertTrue(row.rejected, "la marca la borro la relectura que el propio rechazo provoca")
        assertEquals(400, row.rejectedStatus)
        assertEquals("title: not allowed", Refusals.readable(row.rejectedReason))
    }

    @Test
    fun `the words that were refused are still there`() = runTest {
        val input = refusedEdit().rejectedInput
        assertNotNull(input, "era la unica copia de lo que alguien escribio")
        assertEquals("lo que escribi", input.string("title"))
        assertEquals("nuevo cuerpo", input.string("body"))
    }

    @Test
    fun `the screen listing refusals can still see it`() = runTest {
        refusedEdit()
        assertEquals(1, o.rejectedRows().size, "la pantalla de rechazados leia la base de datos, no el informe")
    }

    @Test
    fun `the row shows the server's version, which is the deliberate part`() = runTest {
        val row = refusedEdit()
        assertEquals("nota corta", row.data.string("title"), "el servidor nunca acepto el titulo nuevo")
        assertEquals("""{"title":"nota corta","body":"corta"""", onServer.values.single().take(36))
    }

    @Test
    fun `changing it to something the server takes clears the refusal`() = runTest {
        val row = refusedEdit()
        refuse = null
        o.edit(row.localId, jsonObj("title" to "otro titulo", "body" to "nuevo cuerpo"))
        o.syncNow()

        val after = note()
        assertFalse(after.rejected, "aceptada, asi que ya no hay nada que decidir")
        assertNull(after.rejectedInput)
        assertEquals(0, o.rejectedRows().size)
        assertTrue("otro titulo" in onServer.values.single(), "y se fue sola, sin que nadie reencolara nada")
    }

    @Test
    fun `a refused create keeps its row through the same run`() = runTest {
        ocrm()
        o.selectBook(book)
        o.newContact("Ada Lovelace")
        val uid = VCard.parse(store.contacts(book).first().vcard).uid.orEmpty()
        refuse = 422 to """{"message":"body: too long for this server"}"""
        o.add(Kind.NOTE, uid, jsonObj("title" to "nota larga", "body" to "x".repeat(20)))
        o.syncNow()

        val row = note()
        assertTrue(row.rejected)
        assertEquals(422, row.rejectedStatus)
        // Null on a create, and not an oversight: nothing of it ever reached a
        // server, so `data` is still the words themselves (#234).
        assertNull(row.rejectedInput)
        assertEquals("nota larga", row.data.string("title"))
        assertEquals(1, o.rejectedRows().size)
    }

    @Test
    fun `a row the server has never refused carries no mark after a pull`() = runTest {
        val row = accepted()
        o.edit(row.localId, jsonObj("title" to "otro titulo", "body" to "corta"))
        o.syncNow()

        val after = note()
        assertFalse(after.rejected, "carrying the columns over must not invent a refusal")
        assertNull(after.rejectedStatus)
        assertNull(after.rejectedInput)
        assertEquals(0, o.rejectedRows().size)
        assertEquals("otro titulo", after.data.string("title"))
    }

    @Test
    fun `a row this phone has never seen still arrives`() = runTest {
        // Not a refusal at all, and here because of what happened when the
        // insert half of `upsertItemFromServer` was removed to check this was
        // being measured: the whole desktop battery, 902 tests, stayed green.
        // Nothing anywhere drove a pull that brings a row the phone does not
        // have - somebody else's phone adding a note - over a real database.
        accepted()
        onServer["r-9"] = """{"title":"de otro telefono","body":"escrita en otro sitio","book":"$book"}"""
        log += """{"seq":${log.size + 1},"kind":"note","op":"upsert","id":"r-9","item":${onServer["r-9"]}}"""
        o.syncNow()

        val arrived = store.items(book).single { it.remoteId == "r-9" }
        assertEquals("de otro telefono", arrived.data.string("title"))
        assertFalse(arrived.rejected, "llego del servidor, nadie la rechazo")
        assertEquals(2, store.items(book).count { it.kind == Kind.NOTE }, "y la de aqui sigue aqui")
    }

    @Test
    fun `the pull is what used to erase it, and the push is not`() = runTest {
        // The control the fix was measured against: the same refused edit with
        // the change log handing nothing back kept its mark even before any of
        // this, which is how the pull was found to be the one erasing it.
        val row = accepted()
        refuse = 400 to """{"message":"title: not allowed"}"""
        freezeLog = true
        o.edit(row.localId, jsonObj("title" to "lo que escribi", "body" to "nuevo cuerpo"))
        o.syncNow()
        assertTrue(note().rejected, "el push marca la fila; eso ya funcionaba")

        // And a further run with the log answering again. Nothing is asserted
        // about `data` here: the rewind the refusal asked for was spent on the
        // pull of the previous run, so this one asks `since=1` and the row does
        // not come back at all. Which run re-reads it is `a refused edit is
        // still marked…` above; this one is only about the mark outliving more
        // than one run.
        freezeLog = false
        o.syncNow()
        val after = note()
        assertTrue(after.rejected, "sigue rechazada un sync despues")
        assertEquals("lo que escribi", after.rejectedInput?.string("title"))
        assertEquals(1, o.rejectedRows().size)
    }
}
