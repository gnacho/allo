package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Participants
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

/**
 * A shared activity (#59): one row that names several people, read from every
 * participant's sheet, counted for every participant, and kept while any of
 * them is still alive.
 */
class SharedActivityTest {
    private val account = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(account), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(uid: String, name: String, book: String = account) =
        store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", VCard.create(uid, name).write()))

    private fun activity(owner: String, vararg guests: String) = o.add(
        Kind.ACTIVITY, owner,
        jsonObj("summary" to "lunch", "happened_at" to 1000L, "participants" to Participants.list(owner, guests.toList())),
    )

    private fun summaries(uid: String) = o.itemsOf(uid).map { it.data.string("summary") }

    // The call briefing reads every book, because a ringing phone has no open
    // book, and it says how long since the last interaction (#326). A lunch the
    // caller was a guest at is contact with them on the sheet and in cadence,
    // so the briefing has to count it too - once, and from any open book.
    @Test
    fun `the call briefing counts an interaction the caller was a guest at`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-bob", "Bob")
        o.selectBook(account)
        activity("uid-ada", "uid-bob")
        o.add(Kind.NOTE, "uid-bob", jsonObj("body" to "likes tea"))
        o.selectBook("local:default/")

        val bob = o.itemsOfAnywhere("uid-bob")
        assertEquals(listOf("lunch"), bob.filter { it.kind == Kind.ACTIVITY }.map { it.data.string("summary") }, "the shared lunch, once")
        assertEquals(1, bob.count { it.kind == Kind.NOTE }, "his own rows are still there")
        assertEquals(1, o.itemsOfAnywhere("uid-ada").count { it.kind == Kind.ACTIVITY }, "the owner's copy is not doubled")

        val brief = club.cloudless.allo.core.Calls.brief(bob, null, club.cloudless.allo.core.CivilDate.ofEpochSecond(1000L + 86_400L * 3))
        assertEquals(3L, brief.daysSinceLast, "three days since the lunch, not \"never\"")
        assertEquals("lunch", brief.lastSummary)
    }

    @Test
    fun `a guest's sheet shows the shared activity once`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-bob", "Bob")
        card("uid-carol", "Carol")
        o.selectBook(account)
        activity("uid-ada", "uid-bob", "uid-carol")

        assertEquals(listOf("lunch"), summaries("uid-ada"), "the owner's sheet")
        assertEquals(listOf("lunch"), summaries("uid-bob"), "a guest's sheet")
        assertEquals(listOf("lunch"), summaries("uid-carol"), "the other guest's sheet")
        assertEquals(1, o.itemsOf("uid-bob").size, "once, not once per participant")
    }

    @Test
    fun `an activity is not an orphan while a guest remains`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-bob", "Bob")
        card("uid-carol", "Carol")
        o.selectBook(account)
        activity("uid-ada", "uid-bob")

        // The owner's card going away elsewhere, arriving by sync.
        db.ocrmQueries.removeContact("${account}uid-ada.vcf")

        assertEquals(emptyList(), o.orphansEverywhere(), "the guest keeps the row from being orphaned")

        db.ocrmQueries.removeContact("${account}uid-bob.vcf")

        assertEquals(listOf(Kind.ACTIVITY), o.orphansEverywhere().map { it.kind }, "nobody left, so it is offered")
    }

    @Test
    fun `deleting a guest leaves the activity and drops them from the list`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-bob", "Bob")
        card("uid-carol", "Carol")
        o.selectBook(account)
        activity("uid-ada", "uid-bob", "uid-carol")

        o.deleteContact("${account}uid-bob.vcf")

        assertEquals(
            listOf("uid-ada", "uid-carol"),
            Participants.of(o.itemsOf("uid-ada").single().data, "uid-ada").toList(),
            "the lunch happened, with one fewer guest",
        )
        assertEquals(1, o.itemsOf("uid-carol").size, "and the other guest still sees it")
    }

    @Test
    fun `deleting the owner while guests remain does not delete the activity`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-bob", "Bob")
        card("uid-carol", "Carol")
        o.selectBook(account)
        activity("uid-ada", "uid-bob", "uid-carol")

        o.deleteContact("${account}uid-ada.vcf")

        assertEquals(listOf("lunch"), summaries("uid-bob"), "the guest still sees the lunch")
        assertEquals(listOf("lunch"), summaries("uid-carol"), "and so does the other")
        assertEquals(emptyList(), o.orphansEverywhere(), "and it is not offered either")
    }

    @Test
    fun `an activity that is theirs alone still goes with them`() {
        card("uid-ada", "Ada Lovelace")
        card("uid-bob", "Bob")
        o.selectBook(account)
        activity("uid-ada")

        o.deleteContact("${account}uid-ada.vcf")

        assertEquals(emptyList(), o.itemsOf("uid-bob"), "nobody else was at it")
        assertEquals(emptyList(), o.orphansEverywhere(), "so it went with her, not to the review")
    }
}
