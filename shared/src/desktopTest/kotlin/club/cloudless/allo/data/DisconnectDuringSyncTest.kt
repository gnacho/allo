package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** An answer that arrives after the account was disconnected writes nothing. */
class DisconnectDuringSyncTest {
    private val work = "/carddav/u/work/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })

    private fun answer(card: String) = """<d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav">
        <d:response><d:href>${work}a.vcf</d:href><d:propstat><d:prop><d:getetag>"e1"</d:getetag>$card</d:prop>
        <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response><d:sync-token>t1</d:sync-token></d:multistatus>"""

    @Test
    fun `the account's cards do not come back`() = runBlocking {
        lateinit var o: Ocrm
        val engine = MockEngine { request ->
            val body = (request.body as? TextContent)?.text.orEmpty()
            when {
                "multiget" in body -> {
                    o.disconnect()
                    respond(answer("<c:address-data>${VCard.create("a", "Ada").write()}</c:address-data>"), HttpStatusCode.MultiStatus)
                }
                "sync-collection" in body -> respond(answer(""), HttpStatusCode.MultiStatus)
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
        val code = ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(work), null))
        o = Ocrm(db, Secret(code), HttpClient(engine), allowHttp = true)

        val state = o.syncNow()

        assertEquals(emptyList(), db.ocrmQueries.allContacts().executeAsList().map { it.href })
        assertFalse(state.running)
        assertFalse(state.offline, "disconnecting is not a network problem")
    }
}
