package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Cadence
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
import kotlin.test.assertNull

/**
 * What the readable export is given about each person (#162).
 *
 * Measured before the fix, real SQLite: a card holding `BDAY:1815-12-10` and
 * `X-ALLO-CADENCE:weekly` was handed over as
 * `[[+34 600 111 222], [ada@test], null, la nota de su ficha]` - the birthday
 * the app puts on Upcoming and the rhythm somebody picked by hand were in no
 * exported file, while the JSON backup carried both because it keeps the whole
 * card.
 */
class ExportCarriesCardFactsTest {
    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(null),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun put(uid: String, name: String, build: (VCard) -> VCard = { it }) {
        val card = build(VCard.create(uid, name))
        store.upsertContact(StoredContact("${LocalBook.ID}$uid.vcf", LocalBook.ID, null, card.write()))
    }

    @Test
    fun `the birthday and the rhythm on a card reach the export`() {
        put("uid-ada", "Ada Lovelace") { Cadence.put(it.set("BDAY", "1815-12-10"), Cadence.WEEKLY) }

        val (people, _) = o.everything()

        assertEquals(Triple(1815, 12, 10), people.single().birthday)
        assertEquals(Cadence.WEEKLY, people.single().cadence)
    }

    @Test
    fun `a card with a day and no year keeps the day`() {
        // `BDAY:--0229` is what a card says when the year is not known. Read
        // wrong it becomes no birthday at all, which is how it used to look in
        // the file either way.
        put("uid-bea", "Bea Solo") { it.set("BDAY", "--0229") }

        assertEquals(Triple(null, 2, 29), o.everything().first.single().birthday)
    }

    @Test
    fun `a card with neither says so, rather than guessing`() {
        put("uid-cris", "Cris Diaz")

        val p = o.everything().first.single()

        assertNull(p.birthday)
        assertNull(p.cadence)
    }

    @Test
    fun `the address, website and nickname on a card reach the export too`() {
        // Fields no screen in this app shows, carried because the file is an
        // archive (#164).
        // Written as text rather than with `add`, because `add` escapes the
        // whole value - right for a note, wrong for the seven components of an
        // `ADR` - and a card with an address always arrives as text anyway: no
        // screen in this app writes one.
        store.upsertContact(
            StoredContact(
                "${LocalBook.ID}uid-ada.vcf", LocalBook.ID, null,
                "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada Lovelace\r\n" +
                    "ADR;TYPE=home:;;Calle Mayor 1;Madrid;;28001;ES\r\nURL:https://ada.test\r\nNICKNAME:Addy\r\nEND:VCARD\r\n",
            ),
        )

        val p = o.everything().first.single()

        assertEquals(listOf("Calle Mayor 1, Madrid, 28001, ES"), p.addresses)
        assertEquals(listOf("https://ada.test"), p.websites)
        assertEquals("Addy", p.nickname)
    }

    @Test
    fun `a card this build cannot parse still exports its name`() {
        // The one place a card arrives unreadable: the export is also the file
        // somebody falls back on, so a broken card must not take the whole
        // person out of it.
        store.upsertContact(
            StoredContact("${LocalBook.ID}odd.vcf", LocalBook.ID, null, "esto no es una vCard"),
        )

        val p = o.everything().first.single()

        assertNull(p.birthday)
        assertNull(p.cadence)
    }
}
