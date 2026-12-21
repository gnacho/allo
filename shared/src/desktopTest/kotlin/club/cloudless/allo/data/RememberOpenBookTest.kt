package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Which book the app comes back to when it is opened again (#119).
 *
 * A second [Ocrm] over the same database is what a relaunch is: the process
 * went away, the tables did not. Real SQLite, because the whole question is
 * what was written down.
 *
 * Measured on a device before the fix, one install throughout:
 *
 * ```
 * right after pairing: Contacts -> "This phone" · Marta Offline   (#111 working)
 * after a force-stop:  Contacts -> "/carddav/u/work/"             (#111 undone)
 *                      Home     -> "Synced today", 2 People
 *                      Marta still in local:default/, untouched
 * ```
 */
class RememberOpenBookTest {
    private val first = "/carddav/u/work/"
    private val second = "/carddav/u/shared/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(first, second), null)

    /** Survives a relaunch, as the real one does. */
    private class Secret(private var value: String? = null) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val secrets = Secret()
    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)

    private fun launch() = Ocrm(
        db,
        secrets,
        HttpClient(MockEngine { respond("<d:multistatus xmlns:d=\"DAV:\"/>", HttpStatusCode.MultiStatus) }),
        allowHttp = true,
    )

    @Test
    fun `a phone that paired with something of its own stays on its own book`() = runTest {
        // The device measurement above, as a test. #111 decides this on
        // somebody's behalf; before #119 that decision died with the process.
        val o = launch()
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        assertEquals(Ocrm.ConnectResult.Ok, o.connect(ConnectionCode.encode(connection)))
        assertEquals(LocalBook.ID, o.book.value, "#111")

        assertEquals(LocalBook.ID, launch().book.value, "closing the app is not a change of mind")
    }

    @Test
    fun `a book chosen in the picker is the one reopened`() {
        store.openBook(LocalBook.ID)
        secrets.save(ConnectionCode.encode(connection))

        launch().selectBook(second)

        assertEquals(second, launch().book.value)
    }

    @Test
    fun `the most recent choice wins, not the first`() {
        secrets.save(ConnectionCode.encode(connection))
        val o = launch()
        o.selectBook(second)
        o.selectBook(LocalBook.ID)
        o.selectBook(first)

        assertEquals(first, launch().book.value)
    }

    @Test
    fun `a remembered book that no longer exists is not reopened`() {
        // The pairing code named different books, or one was removed from the
        // account. Reopening it would be a screen with nothing on it and no
        // way of knowing why.
        secrets.save(ConnectionCode.encode(connection))
        launch().selectBook(second)
        secrets.save(ConnectionCode.encode(connection.copy(books = listOf(first))))

        assertEquals(first, launch().book.value)
    }

    @Test
    fun `disconnecting beats whatever was last open`() = runTest {
        secrets.save(ConnectionCode.encode(connection))
        val o = launch()
        o.selectBook(first)
        o.disconnect()

        assertEquals(LocalBook.ID, o.book.value)
        assertEquals(LocalBook.ID, launch().book.value, "there is no account to go back to")
        // And it is written down, on a phone that never opened its own book
        // before - one that started with an account. Disconnecting wipes the
        // account's rows, so today nothing else could be reopened and this
        // looks like a formality; it is the invariant that keeps it one. The
        // moment a second local book exists, or the fallback changes, an
        // unwritten choice here becomes the same bug again.
        assertEquals(LocalBook.ID, store.lastOpenedBook(), "the book on screen is always the book written down")
    }

    @Test
    fun `moving a book into the account reopens there`() = runTest {
        // `adoptLocal` moves the phone's own rows into an account book and
        // shows it; the local book it came from is gone afterwards, so the
        // choice has to be the one that survives.
        val o = launch()
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        assertEquals(Ocrm.ConnectResult.Ok, o.connect(ConnectionCode.encode(connection)))
        // Into the second book on purpose: the first one is where the fallback
        // rule lands anyway, so adopting into it would pass without anything
        // having been remembered at all.
        o.adoptLocal(second)

        assertEquals(second, o.book.value)
        assertEquals(second, launch().book.value)
    }

    @Test
    fun `every path that settles on a book writes it down`() = runTest {
        // The invariant the whole fix rests on: what is on screen and what is
        // remembered are never two different answers. Checked path by path
        // because each of them decides a book in its own way, and one of them
        // forgetting is invisible until the app is reopened - which is the
        // exact shape of #119.
        val o = launch()
        fun agree(where: String) = assertEquals(o.book.value, store.lastOpenedBook(), where)

        o.useWithoutAccount()
        agree("starting without an account")

        o.newContact("Marta Offline")
        assertEquals(Ocrm.ConnectResult.Ok, o.connect(ConnectionCode.encode(connection)))
        agree("connecting an account")

        o.selectBook(second)
        agree("the picker")

        o.disconnect()
        agree("disconnecting")
    }

    @Test
    fun `an install from before this column opens where it always did`() {
        // Nobody's app is allowed to open somewhere new because they updated
        // it: with nothing ever chosen, the old rule stands.
        store.openBook(LocalBook.ID)
        store.setLastSync(first, 1_000L)
        secrets.save(ConnectionCode.encode(connection))

        assertNull(store.lastOpenedBook())
        assertEquals(first, launch().book.value)
    }

    @Test
    fun `a phone with no account reopens its own book`() {
        launch().useWithoutAccount()

        assertEquals(LocalBook.ID, launch().book.value)
    }

    @Test
    fun `remembering a book decides nothing about how it syncs`() {
        // The row this creates can be the first one a book ever has, and
        // `Transports.pick` reads NULL columns on it as answers: `transport`
        // NULL plus `last_sync_at` NULL means "not decided yet", while
        // `transport` NULL with a sync behind it means "decided before that
        // column existed". Opening a book must not be mistaken for either.
        secrets.save(ConnectionCode.encode(connection))
        launch().selectBook(first)

        assertNull(store.transport(first))
        assertNull(store.lastSync(first))
        assertNull(db.ocrmQueries.bookState(first).executeAsOne().dav_token)
        assertEquals(0L, db.ocrmQueries.bookState(first).executeAsOne().prm_cursor)
    }
}
