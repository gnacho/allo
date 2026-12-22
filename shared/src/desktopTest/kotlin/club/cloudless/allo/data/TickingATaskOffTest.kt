package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Ticking a task off, end to end, which is what the checkbox #188 put back on
 * the task list actually does.
 *
 * The screen writes `completed`, the row comes back holding `completed_at`,
 * and `Feed.openTasks` reads the second one. Three pieces, each with its own
 * test somewhere, and nothing had ever checked that the chain joins up - so a
 * checkbox could be drawn, tapped, and leave the list it is in unchanged.
 *
 * Measured before this: the task list drew a tick that was `Icon(Check,
 * null)`, decoration, while the person's sheet drew a working `Checkbox` over
 * the same row. The one screen that exists for open tasks was the only place
 * a task could not be ticked off.
 */
class TickingATaskOffTest {
    private val book = "/carddav/u/contacts/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(book), null)

    private class Secret(private val value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) {}
        override fun clear() {}
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val ocrm = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    init {
        store.upsertContact(StoredContact("${book}ada.vcf", book, "\"e\"", VCard.create("ada", "Ada Lovelace").write()))
        store.openBook(book)
    }

    private fun openTitles() = Feed.openTasks(ocrm.itemsOfKindEverywhere(Kind.TASK)).map { it.data.string("title") }

    @Test
    fun `ticking a task off takes it out of the list it was in`() {
        val task = ocrm.add(Kind.TASK, "ada", jsonObj("title" to "Ring the vet", "description" to ""))
        assertEquals(listOf("Ring the vet"), openTitles(), "it has to be in the list before it can leave it")

        // What the checkbox sends: `completed`, not `completed_at`. The row
        // comes back holding the second, worked out here rather than waited
        // for from the server, so the screen is right before it syncs.
        ocrm.edit(task.localId, jsonObj("completed" to true))

        assertEquals(emptyList(), openTitles())
        assertNotNull(
            ocrm.itemsOfKindEverywhere(Kind.TASK).single().data.long("completed_at"),
            "ticked off and no date on it would sync as still open",
        )
    }

    @Test
    fun `unticking it puts it back, because a tick is a mistake somebody makes`() {
        val task = ocrm.add(Kind.TASK, "ada", jsonObj("title" to "Renew the passport", "description" to ""))
        ocrm.edit(task.localId, jsonObj("completed" to true))
        assertEquals(emptyList(), openTitles())

        ocrm.edit(task.localId, jsonObj("completed" to false))

        assertEquals(listOf("Renew the passport"), openTitles())
        assertNull(ocrm.itemsOfKindEverywhere(Kind.TASK).single().data.long("completed_at"))
    }

    @Test
    fun `ticking one off leaves the others alone`() {
        // The list redraws itself around the row that left, and `localId` is
        // what tells the rows apart while it does.
        val a = ocrm.add(Kind.TASK, "ada", jsonObj("title" to "first", "description" to ""))
        ocrm.add(Kind.TASK, "ada", jsonObj("title" to "second", "description" to ""))
        ocrm.add(Kind.TASK, "ada", jsonObj("title" to "third", "description" to ""))
        assertEquals(3, openTitles().size)

        ocrm.edit(a.localId, jsonObj("completed" to true))

        assertEquals(setOf("second", "third"), openTitles().toSet())
    }

    @Test
    fun `the number the home screen shows and the list behind it move together`() {
        // They are the same function, which is the point of #186, and this is
        // the test that says so over a real database rather than over a list
        // built in a test.
        val task = ocrm.add(Kind.TASK, "ada", jsonObj("title" to "only one", "description" to ""))
        val items = { ocrm.itemsOfKindEverywhere(Kind.TASK) }
        assertEquals(1, Feed.openTasks(items()).size)

        ocrm.edit(task.localId, jsonObj("completed" to true))

        assertEquals(0, Feed.openTasks(items()).size)
    }

    @Test
    fun `a task ticked off is still there, because done is not deleted`() {
        val task = ocrm.add(Kind.TASK, "ada", jsonObj("title" to "kept", "description" to ""))
        ocrm.edit(task.localId, jsonObj("completed" to true))

        assertEquals(
            listOf("kept"),
            ocrm.itemsOfKindEverywhere(Kind.TASK).map { it.data.string("title") },
            "the sheet shows it with the box ticked - ticking is not a way to delete",
        )
    }
}
