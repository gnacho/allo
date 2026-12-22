package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Phones
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Finding somebody by their phone number, written the way somebody searching
 * writes it rather than the way the card happens to punctuate it (#184).
 *
 * The three numbers here are the three ways address books write them, which
 * is not a hypothetical: these cards arrive from a server and from other
 * people's exports, so the person searching has no idea which one they are
 * about to be tested on.
 *
 * Measured before the fix, over this same data: `+34 600 111 222` was found by
 * `600 111 222` and by nothing else, while `+34600333444` was found by
 * `600333444` and by nothing else. The box promises "Search people, phones,
 * emails…" and the rule it followed was "type it character for character".
 */
class PhoneSearchTest {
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
        for ((uid, name, tel, email) in listOf(
            listOf("ada", "Ada Lovelace", "+34 600 111 222", "ada@example.com"),
            listOf("bea", "Bea Mir", "+34600333444", "Bea.Mir@Example.COM"),
            listOf("cyd", "Cyd Roca", "600-555-666", "cyd@example.com"),
        )) {
            val card = VCard.create(uid, name).write()
                .replace("END:VCARD", "TEL;TYPE=CELL:$tel\r\nEMAIL:$email\r\nEND:VCARD")
            store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", card))
        }
    }

    private fun found(query: String) = ocrm.contactList(query).map { it.name }

    @Test
    fun `a number written with spaces is found without them`() {
        assertEquals(listOf("Ada Lovelace"), found("600 111 222"), "as stored")
        assertEquals(listOf("Ada Lovelace"), found("600111222"), "the way a number is dictated")
        assertEquals(listOf("Ada Lovelace"), found("+34600111222"), "the way it is pasted")
        assertEquals(listOf("Ada Lovelace"), found("+34 600 111 222"), "the whole thing")
    }

    @Test
    fun `a number written without spaces is found with them`() {
        assertEquals(listOf("Bea Mir"), found("600333444"), "as stored")
        assertEquals(listOf("Bea Mir"), found("600 333 444"), "the way it is read out loud")
        assertEquals(listOf("Bea Mir"), found("+34 600 333 444"))
    }

    @Test
    fun `a number written with dashes is found without them`() {
        assertEquals(listOf("Cyd Roca"), found("600-555-666"), "as stored")
        assertEquals(listOf("Cyd Roca"), found("600555666"))
        assertEquals(listOf("Cyd Roca"), found("600 555 666"))
    }

    @Test
    fun `the two ways of writing a country code are the same country code`() {
        // 00 and + are the same prefix, and the card keeps whichever one it
        // was given, so neither side can be the one that decides.
        assertEquals(listOf("Ada Lovelace"), found("0034600111222"))
        assertEquals(listOf("Ada Lovelace"), found("0034 600 111 222"))
        assertEquals(listOf("Bea Mir"), found("0034600333444"))
    }

    @Test
    fun `a search with letters in it is still a search for text`() {
        // The digits are an extra way to match, not a replacement: an email or
        // a street is text and has to keep being matched as text.
        assertEquals(listOf("Ada Lovelace"), found("ada@example.com"))
        assertEquals(listOf("Bea Mir"), found("Bea.Mir@Example.COM"), "LIKE folds case")
        assertEquals(listOf("Ada Lovelace", "Bea Mir", "Cyd Roca"), found("@example.com"))
        assertEquals(listOf("Ada Lovelace"), found("Lovelace"))
    }

    @Test
    fun `nobody has that number`() {
        assertEquals(emptyList(), found("600999999"))
        assertEquals(emptyList(), found("+34 600 999 999"))
    }

    @Test
    fun `a few digits are left to the plain text match, as before`() {
        // Short numbers carry no separators, so there is nothing to fold, and
        // folding them anyway would match halves of UIDs and timestamps. The
        // behaviour below is the one that was already there.
        assertEquals("", Phones.digitsTyped("555"), "too short to be worth folding")
        assertEquals(listOf("Cyd Roca"), found("555"), "and found by the text match regardless")
    }

    @Test
    fun `what counts as somebody typing a number`() {
        assertEquals("600111222", Phones.digitsTyped("600 111 222"))
        assertEquals("34600111222", Phones.digitsTyped("+34-600-111-222"))
        assertEquals("34600111222", Phones.digitsTyped("0034600111222"), "the same prefix")
        assertEquals("600111222", Phones.digitsTyped("  600111222  "), "pasted with its whitespace")
        assertEquals("600111222", Phones.digitsTyped("(600) 111.222"), "brackets and dots are decoration")
        assertEquals("", Phones.digitsTyped("ada@example.com"), "a letter means it is text")
        assertEquals("", Phones.digitsTyped("c3po600111"), "and a letter anywhere means it")
        assertEquals("", Phones.digitsTyped(""), "nothing typed")
        assertEquals("", Phones.digitsTyped("   "))
    }
}
