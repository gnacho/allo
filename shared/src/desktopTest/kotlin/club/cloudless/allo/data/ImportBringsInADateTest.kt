package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Import
import club.cloudless.allo.core.Kind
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An import brings in the dates the phone has and this app does not (#304).
 *
 * Measured on a device: a card called Marta Gil with nothing but a name, and
 * one raw contact in the phone's address book with the same name and one
 * `contact_event` row, `2010-06-05`. With `data2 = 1` - `TYPE_ANNIVERSARY` -
 * the screen put her under "Already here, nothing to add", said "Already has
 * everything the phone knows", and gave the row no checkbox: tapping Import
 * wrote nothing. With `data2 = 3` and nothing else changed, the same row read
 * "Adds birthday" and could be ticked.
 *
 * Reading the row as a birthday would be worse than dropping it - it would
 * have the app congratulate somebody on the wrong day - so it keeps being read
 * as what it is. What changed is that this app keeps those: `Kind.DATE` holds
 * four kinds, the form offers them, `Titles` names a row by them and the
 * reminders announce them.
 *
 * Real SQLite, because the new part of an import is a row beside the card
 * rather than a line in it, and which book that row lands in is the question
 * a mock cannot answer.
 */
class ImportBringsInADateTest {
    private val work = "/carddav/u/work/"
    private val family = "/carddav/u/family/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(work, family), null)

    private class Secret(private val value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) {}
        override fun clear() {}
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String, phone: String? = null) {
        val c = VCard.create(uid, name)
        phone?.let { c.add("TEL", it) }
        store.upsertContact(
            StoredContact("$book$uid.vcf", book, if (LocalBook.isLocal(book)) null else "\"e1\"", c.write()),
        )
    }

    private fun fromThePhone(
        name: String,
        phone: String? = null,
        occasions: List<Import.Occasion> = emptyList(),
        birthday: Triple<Int?, Int, Int>? = null,
    ) = Import.Person(
        id = "phone-$name",
        name = name,
        phones = phone?.let { listOf(Import.Entry(it)) }.orEmpty(),
        birthday = birthday,
        occasions = occasions,
    )

    private val wedding = Import.Occasion("anniversary", 2010, 6, 5)

    private fun dates(uid: String) = o.itemsOfKindEverywhere(Kind.DATE).filter { it.contact == uid }

    /** The measured failure, at the level the screen reads. */
    @Test
    fun `a wedding date is something to add`() {
        o.selectBook(work)
        card(work, "uid-marta", "Marta Gil", phone = "+34611222333")

        val plan = Import.plan(fromThePhone("Marta Gil", "+34611222333", listOf(wedding)), o.knownForImport())

        assertFalse(plan.isNoop, "which is the sentence that was false: nothing to add, about a wedding")
        assertEquals(1, plan.additions)
        assertEquals(0, plan.cardAdditions, "and nothing of it goes onto the card")
        assertEquals(listOf(wedding), plan.occasions)
    }

    @Test
    fun `importing it files the date against them`() {
        o.selectBook(work)
        card(work, "uid-marta", "Marta Gil", phone = "+34611222333")

        val plan = Import.plan(fromThePhone("Marta Gil", "+34611222333", listOf(wedding)), o.knownForImport())
        val written = o.importPeople(listOf(plan))

        assertEquals(0, written.created, "she was here")
        assertEquals(1, written.completed)
        val filed = dates("uid-marta")
        assertEquals(1, filed.size)
        assertEquals("anniversary", filed.single().data.string("kind"))
        assertEquals(2010L, filed.single().data.long("year"))
        assertEquals(6L, filed.single().data.long("month"))
        assertEquals(5L, filed.single().data.long("day"))
        assertEquals("", filed.single().data.string("label"), "no label: the phone has none for a wedding")
    }

    /** The second import, which is the one that duplicates if nothing looks. */
    @Test
    fun `the same date is not offered twice`() {
        o.selectBook(work)
        card(work, "uid-marta", "Marta Gil", phone = "+34611222333")
        val person = fromThePhone("Marta Gil", "+34611222333", listOf(wedding))
        o.importPeople(listOf(Import.plan(person, o.knownForImport())))

        val again = Import.plan(person, o.knownForImport())

        assertTrue(again.isNoop, "now it really does have everything the phone knows")
        assertEquals(1, dates("uid-marta").size, "and a second import writes no second row")
        assertEquals(0, o.importPeople(listOf(again)).total)
    }

    /**
     * The year is the half of a date the two copies disagree about most: the
     * phone keeps plenty of anniversaries without one.
     */
    @Test
    fun `the same day without a year is the same date`() {
        o.selectBook(work)
        card(work, "uid-marta", "Marta Gil", phone = "+34611222333")
        o.importPeople(listOf(Import.plan(fromThePhone("Marta Gil", "+34611222333", listOf(wedding)), o.knownForImport())))

        val noYear = fromThePhone("Marta Gil", "+34611222333", listOf(Import.Occasion("anniversary", null, 6, 5)))

        assertTrue(Import.plan(noYear, o.knownForImport()).isNoop)
        val otherDay = fromThePhone("Marta Gil", "+34611222333", listOf(Import.Occasion("anniversary", null, 6, 6)))
        assertFalse(Import.plan(otherDay, o.knownForImport()).isNoop, "a different day is a different date")
        val otherKind = fromThePhone("Marta Gil", "+34611222333", listOf(Import.Occasion("custom", 2010, 6, 5)))
        assertFalse(Import.plan(otherKind, o.knownForImport()).isNoop, "and so is another kind of date")
    }

    @Test
    fun `a date somebody named keeps the name`() {
        o.selectBook(work)
        card(work, "uid-marta", "Marta Gil", phone = "+34611222333")
        val named = Import.Occasion("custom", null, 9, 1, "Gotcha day")

        o.importPeople(listOf(Import.plan(fromThePhone("Marta Gil", "+34611222333", listOf(named)), o.knownForImport())))

        assertEquals("Gotcha day", dates("uid-marta").single().data.string("label"))
        assertEquals("custom", dates("uid-marta").single().data.string("kind"))
    }

    /** A birthday is still a card field and not a row, which is what every
     *  other client reading the card expects of it. */
    @Test
    fun `a birthday still goes on the card`() {
        o.selectBook(work)
        card(work, "uid-marta", "Marta Gil", phone = "+34611222333")

        val plan = Import.plan(fromThePhone("Marta Gil", "+34611222333", birthday = Triple(1985, 3, 14)), o.knownForImport())
        o.importPeople(listOf(plan))

        assertEquals(1, plan.cardAdditions)
        assertTrue(dates("uid-marta").isEmpty(), "no row of its own")
        assertEquals(Triple(1985, 3, 14), VCard.parse(store.contacts(work).single().vcard).birthday)
    }

    /**
     * The row goes in the book the card is in, not the book on screen: a row
     * in one book about a card in another is an orphan the moment it is
     * written (#121).
     */
    @Test
    fun `the date lands in the book the card is in`() {
        card(family, "uid-marta", "Marta Gil", phone = "+34611222333")
        o.selectBook(work)

        o.importPeople(listOf(Import.plan(fromThePhone("Marta Gil", "+34611222333", listOf(wedding)), o.knownForImport())))

        assertEquals(listOf(family), dates("uid-marta").map { it.book }, "beside her card, not beside the open book")
    }

    @Test
    fun `somebody new arrives with their dates`() {
        o.selectBook(work)

        val plan = Import.plan(fromThePhone("Nina Nueva", "+34699888777", listOf(wedding)), o.knownForImport())
        val written = o.importPeople(listOf(plan))

        assertEquals(1, written.created)
        val uid = VCard.parse(store.contacts(work).single().vcard).uid
        assertEquals(listOf("anniversary"), dates(uid!!).map { it.data.string("kind") })
        assertEquals(listOf(work), dates(uid).map { it.book })
    }

    /**
     * A card is not sent back to the server for the sake of a row filed next
     * to it: there is nothing in the card to change.
     */
    @Test
    fun `a date alone does not queue the card`() {
        o.selectBook(work)
        card(work, "uid-marta", "Marta Gil", phone = "+34611222333")
        assertFalse(store.contacts(work).single().dirty, "the control: it starts clean")

        o.importPeople(listOf(Import.plan(fromThePhone("Marta Gil", "+34611222333", listOf(wedding)), o.knownForImport())))

        assertFalse(store.contacts(work).single().dirty, "nothing of the card changed, so nothing is queued")
        assertNull(VCard.parse(store.contacts(work).single().vcard).birthday)
    }
}
