package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Notify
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * That a birthday on a stored card survives the trip out of the database and
 * into the lists that say what is coming (#98).
 *
 * `CardBirthdayTest` proves the rules; this proves the wiring, which is where
 * the first attempt at #98 still failed: the rules were right, every unit test
 * passed, and the home screen showed nothing because it assembled its own
 * people out of names and cadences and never asked for the birthday. A list of
 * people with the birthdays quietly missing looks exactly like a book with no
 * birthdays in it, so only a test that starts at a stored vCard can tell the
 * two apart.
 *
 * Against real SQLite and the real `VCard` parser for the same reason: the
 * field has to come back off the row it was written to.
 */
class CardBirthdayWiringTest {
    private val book = "local:default/"

    private object NoSecret : SecretStore {
        override fun load(): String? = null
        override fun save(value: String) = Unit
        override fun clear() = Unit
    }

    /** [bday] exactly as a card carries it, or no `BDAY` line at all. */
    private fun ocrm(uid: String, name: String, bday: String?): Ocrm {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        val db = OcrmDatabase(driver)
        val store = SqlStore(db)
        val card = VCard.create(uid, name).write()
            .let { if (bday == null) it else it.replace("END:VCARD", "BDAY:$bday\r\nEND:VCARD") }
        store.upsertContact(StoredContact("$book$uid.vcf", book, null, card))
        return Ocrm(db, NoSecret, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), allowHttp = true)
    }

    @Test
    fun `a stored card hands its birthday to the people the feed is given`() {
        val ocrm = ocrm("ada", "Ada Lovelace", "1990-12-22")
        val ada = ocrm.people().single()
        assertEquals("ada", ada.uid)
        assertEquals(Triple(1990, 12, 22), ada.birthday)
        assertNotNull(ada.birthday)
    }

    @Test
    fun `a card with no birthday hands over none`() {
        assertNull(ocrm("ada", "Ada Lovelace", null).people().single().birthday)
    }

    @Test
    fun `a year-less birthday survives the round trip`() {
        // What a phone's address book writes when it was given a day and no
        // year, and the shape that has no year to put in the Triple.
        assertEquals(Triple(null, 12, 22), ocrm("ada", "Ada", "--12-22").people().single().birthday)
    }

    @Test
    fun `the daily notification reads the card and not only the rows`() {
        // Dated from the database's own idea of today, because that is the one
        // the notification uses: a fixed date would pass in December and start
        // failing in January.
        // The other day is counted from today too, or it is today once a year.
        val today = ocrm("ada", "Ada Lovelace", null).today()
        fun bornOn(d: CivilDate) = ocrm("ada", "Ada Lovelace", "1988-%02d-%02d".format(d.month, d.day))
        val ocrm = bornOn(today.plusDays(-1))
        val onTheirBirthday = bornOn(today)

        assertTrue(ocrm.dueToday().isEmpty())

        val due = onTheirBirthday.dueToday().single()
        assertEquals(Kind.DATE, due.kind)
        assertEquals("birthday", due.dateKind)
        assertEquals("ada", due.contact)
        assertEquals(Notify.cardBirthdayId("ada"), due.localId)
    }
}
