package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Cadence
import club.cloudless.allo.core.Calls
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Import
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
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
 * One person the phone holds two cards for is read whole (#258).
 *
 * Two cards for one person is not an odd case: it is what moving a book into
 * an account leaves behind (#160, #254) and what a restore files (#130). The
 * lists the home screen, the daily notification and the weekly digest are
 * built from ended in `distinctBy { it.uid }` over `everyBookHere()`, which
 * puts the **open book first** - so the app read the card in whatever book it
 * happened to be sitting on and dropped the other one entire.
 *
 * Measured on a device, same database, same cards, nothing changed between
 * the two readings but the book selected on another screen:
 *
 * ```
 * open book            Needs attention        Upcoming                      ringing phone
 * local:default/       "...Lord Byron..."     "2 Jan 2027 · in 10 days"     "Ada Lovelace · ...owes 20.00 EUR..."
 * /carddav/u/work/     he is not there        "Nothing coming up"           nothing at all (0 notifications)
 * ```
 *
 * The rhythm was given through the sheet and nobody was chased; a birthday ten
 * days off stopped existing; a ringing phone stopped knowing who was calling.
 * No screen said a card was being ignored.
 *
 * The same mistake as #238 (the readable file), #252 (the mirror) and #256
 * (restoring a backup), and the same answer: fold the copies rather than pick
 * one of them.
 */
class OnePersonTwoCardsTest {
    private val account = "/carddav/u/work/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String, build: VCard.() -> Unit = {}) {
        val c = VCard.create(uid, name)
        c.build()
        store.upsertContact(
            StoredContact("$book$uid.vcf", book, if (LocalBook.isLocal(book)) null else "\"e1\"", c.write()),
        )
    }

    /**
     * The measured shape: everything somebody wrote about this person is on
     * the card in the phone's own book, and the account's copy is the bare
     * one - which is what a card that was pushed to a server it had never been
     * on looks like until somebody fills it in again.
     */
    private fun richCardInTheOwnBook() {
        card(account, "uid-ada", "Ada")
        card(LocalBook.ID, "uid-ada", "Ada Lovelace") {
            set("TEL", "+34600111222")
            set("BDAY", "19880102")
            Cadence.put(this, Cadence.WEEKLY)
        }
    }

    @Test
    fun `the rhythm is read with the account's book open`() {
        richCardInTheOwnBook()
        o.selectBook(account)

        val ada = assertNotNull(o.peopleEverywhere().singleOrNull { it.uid == "uid-ada" })

        assertEquals(Cadence.WEEKLY, ada.cadence, "a rhythm nobody can see is a promise that only people with one are chased")
    }

    @Test
    fun `the birthday is read with the account's book open`() {
        richCardInTheOwnBook()
        o.selectBook(account)

        val ada = assertNotNull(o.peopleEverywhere().singleOrNull { it.uid == "uid-ada" })

        assertEquals(Triple(1988, 1, 2), ada.birthday)
    }

    @Test
    fun `a ringing phone knows the number whichever book is open`() {
        richCardInTheOwnBook()
        o.selectBook(account)

        assertEquals("uid-ada", Calls.match("+34600111222", o.cardsForCalls()))
    }

    @Test
    fun `the person is chased when the rhythm has run out`() {
        // The whole way through, not just the field: nobody has logged a word
        // about her, so a weekly rhythm is past and the digest is what says so.
        richCardInTheOwnBook()
        o.selectBook(account)

        assertEquals(listOf("uid-ada"), o.overduePeople().map { it.person.uid })
    }

    @Test
    fun `the answer does not depend on which book is open`() {
        // The thing that made this hard to see: with the other book open the
        // app was right, so whoever tried it once may well have been looking
        // at the half that worked.
        richCardInTheOwnBook()

        o.selectBook(account)
        val fromTheAccount = o.peopleEverywhere().single { it.uid == "uid-ada" }
        o.selectBook(LocalBook.ID)
        val fromTheOwnBook = o.peopleEverywhere().single { it.uid == "uid-ada" }

        assertEquals(fromTheOwnBook, fromTheAccount)
    }

    @Test
    fun `two cards are still one person`() {
        // Why it was written as a dedup in the first place, and it still holds:
        // one entry each, or one birthday is announced twice.
        richCardInTheOwnBook()
        o.selectBook(account)

        assertEquals(1, o.peopleEverywhere().count { it.uid == "uid-ada" })
        assertEquals(1, o.cardsForCalls().count { it.uid == "uid-ada" })
    }

    @Test
    fun `the numbers on both cards are all hers`() {
        card(account, "uid-ada", "Ada") { set("TEL", "+34900112233") }
        card(LocalBook.ID, "uid-ada", "Ada Lovelace") { set("TEL", "+34600111222") }
        o.selectBook(account)

        val numbers = assertNotNull(o.cardsForCalls().singleOrNull { it.uid == "uid-ada" }).numbers

        assertEquals(setOf("+34900112233", "+34600111222"), numbers.toSet())
    }

    @Test
    fun `the fuller name is the one she is called`() {
        richCardInTheOwnBook()
        o.selectBook(account)

        assertEquals("Ada Lovelace", o.peopleEverywhere().single { it.uid == "uid-ada" }.name)
    }

    @Test
    fun `the shorter rhythm is the one kept`() {
        // There is no screen for giving somebody two rhythms - the sheet writes
        // to the card of the open book - so two is already a mistake, and of
        // the two ways to be wrong only one keeps the promise that a person
        // with a rhythm is chased.
        val weekly = Feed.onePerson(
            listOf(person("Ada", Cadence.YEARLY), person("Ada", Cadence.WEEKLY)),
        )
        val sameEitherWay = Feed.onePerson(
            listOf(person("Ada", Cadence.WEEKLY), person("Ada", Cadence.YEARLY)),
        )

        assertEquals(Cadence.WEEKLY, weekly.cadence)
        assertEquals(Cadence.WEEKLY, sameEitherWay.cadence)
    }

    @Test
    fun `a card with nothing on it takes nothing away`() {
        // The account's copy says nothing about a rhythm; it does not say
        // there is none.
        val folded = Feed.onePerson(listOf(person("Ada", null), person("Ada Lovelace", Cadence.MONTHLY)))

        assertEquals(Cadence.MONTHLY, folded.cadence)
        assertEquals("Ada Lovelace", folded.name)
        assertTrue(Feed.onePerson(listOf(person("Ada", null), person("Ada", null))).cadence == null)
    }

    @Test
    fun `somebody whose number is on their other card is already here`() {
        // #260, the hypothesis left open by #258 and then measured: the
        // duplicate check was handed one card, so a number the app already had
        // under the book that was not open counted as never seen, and ticking
        // her on `Import from the phone` wrote a second card under a second
        // uid. The name-only guess is what hid it, and it only holds while the
        // names are close - the account card here says "Ada".
        richCardInTheOwnBook()
        o.selectBook(account)

        val plan = Import.plan(
            Import.Person(id = "1", name = "Ada Lovelace Movil", phones = listOf(Import.Entry("+34600111222"))),
            o.knownForImport(),
        )

        assertEquals("uid-ada", plan.match)
    }

    @Test
    fun `the duplicate check is given one card per person, holding both`() {
        card(account, "uid-ada", "Ada") { set("EMAIL", "ada@example.org") }
        card(LocalBook.ID, "uid-ada", "Ada Lovelace") { set("TEL", "+34600111222") }
        o.selectBook(account)

        val known = assertNotNull(o.knownForImport().singleOrNull { it.uid == "uid-ada" })

        assertEquals(listOf("+34600111222"), known.card.phones)
        assertEquals(listOf("ada@example.org"), known.card.emails)
    }

    private fun person(name: String, cadence: Cadence?) = Feed.Person("uid-ada", name, cadence)
}
