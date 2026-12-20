package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Crm
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Zone
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The outbox counter the home screen reads (`SyncState.pending`).
 *
 * It counts what can be sent, not what is queued: a row written to the phone's
 * own book is waiting to be moved into an account, not waiting to be sent, and
 * counting it was what made the home screen promise a change that would never
 * go anywhere. These run against SQLite because the answer lives in the query.
 */
class PendingCountTest {
    private val account = "/carddav/u/contacts/"

    private fun store(): SqlStore {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        return SqlStore(OcrmDatabase(driver))
    }

    private fun crm(store: SqlStore): Crm {
        var n = 0
        return Crm(store, { "L${++n}" }, { 0L }, Zone.UTC)
    }

    @Test
    fun `rows in the phones own book are not counted as pending`() {
        val store = store()
        val crm = crm(store)
        crm.create(Kind.NOTE, LocalBook.ID, "uid-1", jsonObj("title" to "mine"))
        val reminder = crm.create(Kind.REMINDER, LocalBook.ID, "uid-1", jsonObj(
            "label" to "Cumple", "frequency" to "yearly", "recur_every" to 1, "year" to null, "month" to 1, "day" to 2,
        ))
        // A dismiss has no book of its own: it follows the row, so it exercises
        // the join rather than the op's book column.
        crm.dismissReminder(reminder.localId, CivilDate(2026, 12, 19))

        assertEquals(0L, store.pendingCount())
        // Still queued, though: moving the book into an account is what sends them.
        assertEquals(3, store.pendingOps().size)
    }

    @Test
    fun `rows in an accounts book are counted as pending`() {
        val store = store()
        val crm = crm(store)
        crm.create(Kind.NOTE, account, "uid-1", jsonObj("title" to "theirs"))

        assertEquals(1L, store.pendingCount())
    }

    @Test
    fun `adopting the local book into an account makes its rows countable`() {
        val store = store()
        val crm = crm(store)
        crm.create(Kind.NOTE, LocalBook.ID, "uid-1", jsonObj("title" to "mine"))
        store.adoptLocalInto(LocalBook.ID, account)

        // The op now points at a real book and counts, which is the whole
        // mechanism that sends what was written before an account existed. A
        // fix that stopped queueing local rows would leave nothing to move.
        assertEquals(1L, store.pendingCount())
    }
}
