package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Calls
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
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
import kotlin.test.assertTrue

/**
 * A read that promises everywhere is asked of every book (#219).
 *
 * `books()` is what the database and the pairing agree on. A book this phone
 * has rows in and the pairing no longer names - an account that was changed,
 * unpaired, or a book the server stopped listing - is not in it. The
 * difference has cost something four times: #140 the backup, #166 the readable
 * file, #172 the way back in, #218 the importer, which copied somebody in a
 * second time because it could not see the card it already had.
 *
 * Measured before the fix, real SQLite, one person and one note filed under
 * such a book:
 *
 * ```
 * itemsOfAnywhere        = 0
 * knownAnywhere          = false
 * allItemsEverywhere     = 0
 * peopleEverywhere       = 0
 * contactListEverywhere  = 0
 * ```
 *
 * The note is in the database and nothing can see it.
 */
class ReadsSeeEveryBookTest {
    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(v: String) { value = v }
        override fun clear() { value = null }
    }

    /** A book with rows in it that the pairing does not name. */
    private val dropped = "/carddav/u/family/"
    private val connection = Connection("http://server.test", "ada", "token", listOf("/carddav/u/work/"), null)
    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    /** Her card and one note about her, both under the book nobody is listing. */
    private fun sheIsInABookThePairingStoppedNaming() {
        o.useWithoutAccount()
        val card = VCard.create("uid-mary", "Mary Somerville")
        card.set("TEL", "+34600999888")
        store.upsertContact(StoredContact("${dropped}mary.vcf", dropped, "\"e1\"", card.write()))
        store.upsertItem(
            Item("note-1", null, Kind.NOTE, dropped, "uid-mary", jsonObj("text" to "What she wrote"), 1_700_000_000),
        )
        o.selectBook(LocalBook.ID)
    }

    @Test
    fun `the list of everybody holds her`() {
        sheIsInABookThePairingStoppedNaming()

        val everybody = o.contactListEverywhere()

        assertEquals(listOf("Mary Somerville"), everybody.map { it.name })
    }

    @Test
    fun `her card is found by uid`() {
        sheIsInABookThePairingStoppedNaming()

        val row = o.personAnywhere("uid-mary")

        assertNotNull(row, "her card is in the database, under a book nobody is listing")
        assertEquals(dropped, row.book)
    }

    @Test
    fun `what is filed about her is found`() {
        sheIsInABookThePairingStoppedNaming()

        // Not only the loop over books: `aliveUidsEverywhere` decides whether a
        // row has an owner, and with the narrow answer her note had none and
        // was dropped as an orphan even once the loop had read it.
        assertEquals(1, o.itemsOfAnywhere("uid-mary").size, "her note is in the database")
        assertEquals(1, o.itemsOfKindEverywhere(Kind.NOTE).size)
        assertEquals(1, o.allItemsEverywhere().size)
    }

    @Test
    fun `she is somebody the screens that remind can see`() {
        sheIsInABookThePairingStoppedNaming()

        assertEquals(listOf("uid-mary"), o.peopleEverywhere().map { it.uid })
    }

    @Test
    fun `a call from her number is recognised`() {
        sheIsInABookThePairingStoppedNaming()

        // The whole of what a notification needs: who, their sheet, and what is
        // filed about them. This is the read #123 was opened about, and it went
        // through the narrow question too.
        val known = o.knownAnywhere("uid-mary")

        assertNotNull(known, "an unknown caller is what a phone that already has her card says")
        assertEquals("Mary Somerville", known.who.name)
        assertEquals(1, known.items.size, "and her note comes with her")
    }

    /**
     * A row filed under the dropped book about somebody who is in no book.
     *
     * With somebody in the open book, because `Orphans.isOrphan` refuses to
     * call anything an orphan while the list of living contacts is empty - a
     * read of the address book that came back with nothing can never cascade
     * into offering to delete everything stored against it. Measured: without
     * her, every test here passes with the question broken on purpose, because
     * the refusal answers first.
     */
    private fun aRowLeftBehindThere() {
        o.newContact("Marta Offline")
        store.upsertItem(
            Item("note-gone", null, Kind.NOTE, dropped, "uid-nobody", jsonObj("text" to "about somebody deleted elsewhere"), 1_700_000_000),
        )
    }

    /** Her card, and a task, a relationship and an activity against her, all
     *  under the book nobody is listing. */
    private fun everythingAboutHerIsThere() {
        sheIsInABookThePairingStoppedNaming()
        store.upsertItem(
            Item("task-1", null, Kind.TASK, dropped, "uid-mary", jsonObj("title" to "Call her", "due_at" to 1_000L), 1_700_000_000),
        )
        store.upsertItem(
            Item("rel-1", null, Kind.RELATIONSHIP, dropped, "uid-mary", jsonObj("type" to "colleague", "other" to "uid-mary"), 1_700_000_000),
        )
    }

    @Test
    fun `a task filed against her is in today's notification`() {
        sheIsInABookThePairingStoppedNaming()
        store.upsertItem(
            Item("task-1", null, Kind.TASK, dropped, "uid-mary", jsonObj("title" to "Call her", "due_at" to 1_000L), 1_700_000_000),
        )

        val due = o.dueToday()

        assertEquals(listOf("Call her"), due.map { it.label }, "a task with a date on it is what the notification is for")
    }

    @Test
    fun `she is not chased on the day she was called`() {
        o.useWithoutAccount()
        // A rhythm, so she is somebody this app chases at all.
        val card = VCard.create("uid-mary", "Mary Somerville")
        card.set("X-ALLO-CADENCE", "monthly")
        store.upsertContact(StoredContact("${dropped}mary.vcf", dropped, "\"e1\"", card.write()))
        // And she was called today. The record of it is filed where she is.
        store.upsertItem(
            Item("act-1", null, Kind.ACTIVITY, dropped, "uid-mary", jsonObj("kind" to "call", "happened_at" to o.nowSeconds()), 1_700_000_000),
        )
        o.selectBook(LocalBook.ID)

        val chased = o.overduePeople()

        // Measured before this: 1. Her card was read everywhere and her
        // activities in the pairing's books, and `Feed.overdue` reads nothing
        // on record as nothing at all, so the app said she had been neglected
        // on the day she was spoken to (#226).
        assertTrue(chased.isEmpty(), "she was called today, and the call is on record where she is")
    }

    @Test
    fun `her number is recognised when the phone rings`() {
        sheIsInABookThePairingStoppedNaming()

        // What `CallWatch` does with it: the number, then the uid, then
        // everything known about them. The second half has looked everywhere
        // since #123, so a narrow answer here is the whole failure: the uid
        // never arrives (#226).
        val uid = Calls.match("+34600999888", o.cardsForCalls())

        assertEquals("uid-mary", uid, "her name and her number are in the same file")
        assertNotNull(o.knownAnywhere("uid-mary"), "and the rest of the call path can see her")
    }

    @Test
    fun `deleting her takes the rows filed against her in that book too`() {
        everythingAboutHerIsThere()

        o.deleteContact("${dropped}mary.vcf")

        // The confirmation says everything stored against her goes too, and
        // measured before this it did not: her card went and the rows stayed,
        // with the orphan review offering none of them (#226).
        assertTrue(o.allItemsEverywhere().isEmpty(), "nothing of hers is left behind")
    }

    @Test
    fun `a relationship somebody else filed about her goes with her`() {
        sheIsInABookThePairingStoppedNaming()
        // Filed under the dropped book, about her, by somebody else. Left
        // behind it reads as `Unnamed` on a sheet for ever: there is no name to
        // fall back to (#146).
        store.upsertItem(
            Item("rel-theirs", null, Kind.RELATIONSHIP, dropped, "uid-someone", jsonObj("type" to "colleague", "other" to "uid-mary"), 1_700_000_000),
        )

        o.deleteContact("${dropped}mary.vcf")

        assertTrue(
            o.allItemsEverywhere().none { it.localId == "rel-theirs" },
            "a relationship pointing at somebody who has gone is not left to resolve to nobody",
        )
    }

    @Test
    fun `somebody starred in a dropped book is still a favourite`() {
        sheIsInABookThePairingStoppedNaming()

        // Starring is the one piece of this that is a choice rather than a
        // record. #212 argued that it has to survive a new phone; this is the
        // same argument about a server that stopped listing a book.
        o.setFavorite("${dropped}mary.vcf", true)

        assertEquals(listOf("Mary Somerville"), o.favoritesEverywhere().map { it.name })
    }

    @Test
    fun `somebody looked at in a dropped book is recently viewed`() {
        sheIsInABookThePairingStoppedNaming()

        o.viewed("${dropped}mary.vcf")

        assertEquals(listOf("Mary Somerville"), o.recentsEverywhere().map { it.name })
    }

    @Test
    fun `a row left behind in a dropped book is offered for deletion`() {
        sheIsInABookThePairingStoppedNaming()
        aRowLeftBehindThere()

        // The notice on the home screen says these are rows left pointing at
        // somebody this phone no longer has, and offers to tidy them. Filed
        // under a book the pairing stopped naming, such a row was on no screen,
        // untouched by the tap that claims to tidy everything, and copied into
        // every backup for as long as the app lived.
        assertEquals(listOf("note-gone"), o.orphansEverywhere().map { it.localId })
    }

    @Test
    fun `tidying takes the row left behind with it`() {
        sheIsInABookThePairingStoppedNaming()
        aRowLeftBehindThere()

        o.removeOrphans()

        assertTrue(o.orphansEverywhere().isEmpty(), "the notice should not come straight back (#150)")
        assertEquals(1, o.itemsOfAnywhere("uid-mary").size, "and hers is still here")
    }

    @Test
    fun `her note is not offered for deletion`() {
        sheIsInABookThePairingStoppedNaming()
        o.newContact("Marta Offline")

        // The dangerous half of the same question, and the reason
        // `aliveUidsEverywhere` was widened first: a narrow answer there does
        // not hide a row, it declares its owner missing - and a row whose owner
        // is missing is a row somebody is invited to delete.
        assertTrue(
            o.orphansEverywhere().none { it.localId == "note-1" },
            "her card is right there, in the book her note is in",
        )
    }
}
