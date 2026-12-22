package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * A refused sync leaves the last successful time alone, and that is why a
 * screen has to read the error (#181).
 *
 * Measured on a device against a server answering `401` to everything, which
 * is what a token revoked on the web does: every request refused, and the home
 * screen still reading `Synced today`. The sentence was not stale by accident
 * - `lastSyncAt` is deliberately kept at the last run that worked, so that
 * somebody can see how long it has been - and a screen that reads the time
 * without reading the error reads a true fact as a reassurance.
 *
 * So these are the two halves asserted together: the error is there, and the
 * time is unchanged. Nothing can be inferred from the time alone.
 */
class RefusedSyncIsNotSyncedTest {
    private val book = "/carddav/u/contacts/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(book), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    /** A database that has synced before, the way a paired phone has. */
    private fun paired(status: HttpStatusCode, lastSync: Long?): Pair<Ocrm, SqlStore> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        val db = OcrmDatabase(driver)
        val store = SqlStore(db)
        if (lastSync != null) store.setLastSync(book, lastSync)
        val o = Ocrm(
            db,
            Secret(ConnectionCode.encode(connection)),
            HttpClient(MockEngine { respond("", status) }),
            allowHttp = true,
        )
        return o to store
    }

    @Test
    fun `a revoked token is an error and the old time stays put`() = runTest {
        val (ocrm, _) = paired(HttpStatusCode.Unauthorized, lastSync = 1_700_000_000)
        assertEquals(1_700_000_000, ocrm.sync.value.lastSyncAt, "the last run that worked")

        val state = ocrm.syncNow()

        assertEquals("unauthorized", state.error)
        assertFalse(state.offline, "the server answered, so this is not being offline")
        assertEquals(
            1_700_000_000, state.lastSyncAt,
            "unchanged, which is the honest thing to do and the reason a screen cannot read it alone",
        )
    }

    @Test
    fun `a server that is simply broken is told apart from being offline`() = runTest {
        // 5xx is read as offline on purpose - nothing is wrong with the phone
        // or the pairing, so there is nothing to go and look at. This is here
        // so that the distinction is asserted rather than assumed.
        val (ocrm, _) = paired(HttpStatusCode.ServiceUnavailable, lastSync = null)

        val state = ocrm.syncNow()

        assertEquals(null, state.error)
        assertEquals(true, state.offline)
    }

    @Test
    fun `an address book that is not there says which thing is missing`() = runTest {
        val (ocrm, _) = paired(HttpStatusCode.NotFound, lastSync = 1_700_000_000)

        val state = ocrm.syncNow()

        assertEquals("missing-book", state.error, "not `server 404`, which says nothing about what to do")
        assertNotNull(state.lastSyncAt, "and the time it last worked is still true")
    }
}
