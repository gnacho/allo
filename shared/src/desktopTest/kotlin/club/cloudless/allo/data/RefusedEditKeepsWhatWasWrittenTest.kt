package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Crm
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Outbox
import club.cloudless.allo.core.PendingOp
import club.cloudless.allo.core.PrmSync
import club.cloudless.allo.core.ServerException
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.Zone
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An edit the server refuses keeps what somebody wrote (#234).
 *
 * #138 settled the refused *create*: the row stays, marked, listed, and an edit
 * offers it again. The refused *edit* was left doing something else, and
 * measured with a probe over this same code it came out like this:
 *
 * ```
 * ANTES   texto=LO QUE ACABO DE ESCRIBIR  ops=1  rejected=0
 * DESPUES marcada=false  ops=0
 *         rejectedItems (what the screen can open)=0
 *         informe: rejected=1  offline=false   -> the screen says "Synced"
 *         readAgain llamado 1 vez
 * ```
 *
 * The op dropped, the row unmarked, the count at zero, no way into the screen
 * that lists refusals, the book read again so the server's older words replace
 * the new ones - and a run reporting success, which the Sync screen turns into
 * "Synced". The words were gone and nothing anywhere said so.
 *
 * Both halves are kept now. The book is still read again, because a phone
 * showing an edit that will never land is what that re-read is for; and the
 * refused wording is kept beside the row, because the op carrying it has just
 * been dropped and nothing else holds a copy.
 */
class RefusedEditKeepsWhatWasWrittenTest {
    private val book = "/prm/u/mine/"
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) }
    private val db = OcrmDatabase(driver)
    private val store = SqlStore(db)

    /** A row the server already holds, as it is after a successful sync. */
    private fun onTheServer(body: String): Item {
        store.upsertContact(StoredContact("${book}uid-ada.vcf", book, "\"e1\"", VCard.create("uid-ada", "Ada").write()))
        val row = Item(
            localId = "L1",
            remoteId = "R1",
            kind = Kind.NOTE,
            book = book,
            contact = "uid-ada",
            data = jsonObj("body" to body),
            updatedAt = 1_000L,
        )
        store.upsertItem(row)
        return row
    }

    private suspend fun refuse(status: Int, reason: String): Pair<PrmSync.Report, Int> {
        var reread = 0
        val report = Outbox(store, { reread++ }, { 9_999L })
            .push(book, PrmSync.Report()) { _, _ -> throw ServerException(status, reason) }
        return report to reread
    }

    @Test
    fun `the words that were refused are kept, and the row is marked`() = runTest {
        onTheServer("what the server has")
        store.upsertItem(store.item("L1")!!.copy(data = jsonObj("body" to "what I just wrote"), updatedAt = 2_000L))
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "what I just wrote")))

        val (report, reread) = refuse(400, "body: too long")

        val after = assertNotNull(store.item("L1"))
        assertTrue(after.rejected, "marked, so it is counted and can be opened")
        assertEquals(400, after.rejectedStatus)
        assertEquals("body: too long", after.rejectedReason, "the server's own words")
        assertEquals("what I just wrote", after.rejectedInput?.string("body"), "and the ones that were refused")
        assertEquals(1, reread, "the book is still read again: the phone must not show an edit that cannot land")
        assertEquals(1, report.rejected.size)
        assertTrue(store.pendingOps().isEmpty(), "not queued again: a 400 about the content is for ever")
    }

    @Test
    fun `the screen listing refusals can see it`() = runTest {
        // The count on the Sync screen and the way into the Refused screen are
        // the same list. Zero of them meant the refusal had happened to
        // nobody.
        onTheServer("older")
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "newer")))

        refuse(422, "no")

        assertEquals(listOf("L1"), store.rejectedItems().map { it.localId })
    }

    @Test
    fun `a form opens on the refused wording, not the server's`() = runTest {
        // Whoever is being asked to change what the server would not take has
        // to be shown what they wrote. `asWritten` is what every form reads.
        onTheServer("the server's older wording")
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "mine, refused")))

        refuse(409, "conflict")

        val after = assertNotNull(store.item("L1"))
        assertEquals("the server's older wording", after.data.string("body"), "the row is still the server's")
        assertEquals("mine, refused", after.asWritten.string("body"), "and the form opens on mine")
    }

    @Test
    fun `an edit merges with the row rather than replacing it`() = runTest {
        // An update carries the fields that changed. The rest of the row is
        // still the row, so a form must not open with the other fields blank.
        store.upsertContact(StoredContact("${book}uid-ada.vcf", book, "\"e1\"", VCard.create("uid-ada", "Ada").write()))
        store.upsertItem(
            Item("L2", "R2", Kind.TASK, book, "uid-ada", jsonObj("title" to "ring back", "description" to "about the invoice"), 1_000L),
        )
        store.enqueue(PendingOp.Update(store.nextOpId(), "L2", Kind.TASK, jsonObj("title" to "ring back today")))

        refuse(400, "no")

        val after = assertNotNull(store.item("L2"))
        assertEquals("ring back today", after.asWritten.string("title"))
        assertEquals("about the invoice", after.asWritten.string("description"), "the field nobody touched is still there")
    }

    @Test
    fun `changing it offers it again as an edit, not as a second copy`() = runTest {
        // The way back from a refusal. A create goes again as a create because
        // nothing of it ever landed; an edit is a row the server holds, and
        // offering it as a create would ask for a second copy of somebody who
        // is already up there.
        onTheServer("older")
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "too long for the server")))
        refuse(400, "body: too long")

        Crm(store, { "L9" }, { 3_000L }, Zone.UTC).update("L1", jsonObj("body" to "shorter"))

        val op = assertNotNull(store.pendingOps().singleOrNull(), "exactly one op")
        assertTrue(op is PendingOp.Update, "an update, because the server already has this row")
        assertEquals("shorter", (op as PendingOp.Update).input.string("body"))
        val after = assertNotNull(store.item("L1"))
        assertTrue(!after.rejected, "the refusal was about what the row said, and it has stopped saying it")
        assertNull(after.rejectedInput, "and the refused wording goes with the refusal")
    }

    @Test
    fun `a refused create still keeps its row and carries no separate copy`() = runTest {
        // The #138 half, unchanged, and here so that changing one cannot
        // quietly change the other. A create never reached the server, so the
        // row itself is still what was written and there is nothing to keep
        // beside it.
        store.upsertContact(StoredContact("${book}uid-ada.vcf", book, "\"e1\"", VCard.create("uid-ada", "Ada").write()))
        store.upsertItem(Item("L3", null, Kind.NOTE, book, "uid-ada", jsonObj("body" to "never sent anywhere"), 1_000L))
        store.enqueue(PendingOp.Create(store.nextOpId(), "L3", Kind.NOTE, book, "uid-ada", jsonObj("body" to "never sent anywhere")))

        val (_, reread) = refuse(422, "body: required")

        val after = assertNotNull(store.item("L3"))
        assertTrue(after.rejected)
        assertEquals("never sent anywhere", after.data.string("body"), "the row is what was written")
        assertNull(after.rejectedInput, "no second copy of it: there is only one")
        assertEquals("never sent anywhere", after.asWritten.string("body"))
        assertEquals(0, reread, "nothing of it is on the server, so there is nothing to read again")
    }

    @Test
    fun `a 429 is still not a refusal of the content`() = runTest {
        // The rule this sits inside. "Not now" belongs in a queue, and a row
        // marked refused for a 429 would be asking somebody to change words
        // the server never objected to (#92).
        onTheServer("older")
        store.enqueue(PendingOp.Update(store.nextOpId(), "L1", Kind.NOTE, jsonObj("body" to "newer")))

        val (report, reread) = refuse(429, "too many requests")

        val after = assertNotNull(store.item("L1"))
        assertTrue(!after.rejected, "not refused: it has not been turned down, it has been asked to wait")
        assertEquals(1, store.pendingOps().size, "still queued")
        assertEquals(0, reread)
        assertTrue(report.offline, "and the run does not look finished")
    }
}
