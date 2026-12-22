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
import kotlin.test.assertTrue

/**
 * The search box looking through what somebody wrote rather than through the
 * whole card (#190).
 *
 * Measured with SQL over a real database from a phone, five contacts, before
 * the fix:
 *
 *     'bcfa'     -> the one person whose generated UUID contains it   (by name: 0)
 *     'VERSION'  -> all five                                          (by name: 0)
 *     '3.0'      -> all five, VERSION:3.0 being in every card ever    (by name: 0)
 *
 * It surfaced as a CI flake on an unrelated branch, which is the shape worth
 * keeping: a test creating one Ada and one other person failed when that
 * person's freshly generated UUID happened to contain "ada".
 *
 * Real SQLite, because the whole question is what a LIKE over a column
 * matches.
 */
class SearchWhatSomebodyWroteTest {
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

    /** The UUID a real card arrives with, and the reason the flake existed. */
    private val martaUid = "28672f3b-62cd-427a-bcfa-563e17896432"

    private fun card(uid: String, name: String, extra: String = "") =
        VCard.create(uid, name).write().replace("END:VCARD", extra + "END:VCARD")

    private fun put(uid: String, name: String, extra: String = "") =
        store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", card(uid, name, extra)))

    init {
        put("uid-ada", "Ada Lovelace", "EMAIL:ada@example.com\r\nORG:Analytical Engines\r\n")
        put(martaUid, "Marta Offline", "ADR;TYPE=HOME:;;Calle Mayor 3;Teruel;;44001;Spain\r\n")
        put("uid-byron", "Lord Byron", "NOTE:Met at the Royal Society\r\nNICKNAME:Byro\r\n")
    }

    private fun found(query: String) = ocrm.contactList(query).map { it.name }

    @Test
    fun `what the format needs is not a search term`() {
        // The measured failure, exactly: every card ever written says
        // VERSION:3.0, so typing it used to return the whole book.
        assertTrue(found("3.0").isEmpty(), "VERSION:3.0 is in every card there is")
        assertTrue(found("VERSION").isEmpty())
        assertTrue(found("VCARD").isEmpty(), "BEGIN:VCARD, likewise")
    }

    @Test
    fun `an identifier nobody is ever shown finds nobody`() {
        assertTrue(found("bcfa").isEmpty(), "four characters of a UUID")
        assertTrue(found("427a").isEmpty())
        assertTrue(found(martaUid).isEmpty(), "and the whole of it")
    }

    @Test
    fun `the flake that reported this bug`() {
        // What CI generated that day: a card made on the phone, so its UID is
        // a fresh UUID, and this one happens to have "ada" inside it.
        // Searching for Ada then returned two people, and a `single()` on the
        // result threw IllegalArgumentException - once in a few hundred runs,
        // which is how often a UUID lands like this.
        val uid = "7f3ada91-4c2e-4a61-9b55-0e1d2c3f4a5b"
        assertTrue("ada" in uid, "the whole point of this one")
        put(uid, "Nando Ruiz")

        assertEquals(listOf("Ada Lovelace"), found("Ada"))
        assertEquals(listOf("Ada Lovelace"), found("ada"), "folded, as the box folds it")
    }

    @Test
    fun `what somebody wrote is still searched`() {
        // The clause being fixed was there for a reason, and the reason holds:
        // an email and a street address have to find somebody.
        assertEquals(listOf("Ada Lovelace"), found("ada@example.com"), "the email as pasted")
        assertEquals(listOf("Ada Lovelace"), found("example.com"), "the domain alone")
        assertEquals(listOf("Ada Lovelace"), found("Analytical"), "where they work")
        assertEquals(listOf("Marta Offline"), found("Calle Mayor"), "where they live")
        assertEquals(listOf("Marta Offline"), found("Teruel"))
        assertEquals(listOf("Lord Byron"), found("Royal Society"), "what was written about them")
        assertEquals(listOf("Lord Byron"), found("Byro"), "what they are called")
    }

    @Test
    fun `a property name is not a search term either`() {
        // Or EMAIL and CELL would be words that return the whole book, which
        // is the same bug wearing different clothes.
        assertTrue(found("EMAIL").isEmpty())
        assertTrue(found("NICKNAME").isEmpty())
        assertTrue(found("ADR").isEmpty())
    }

    @Test
    fun `a parameter is not a search term either`() {
        // TYPE=HOME is how the card files an address, not something somebody
        // typed about a person.
        assertTrue(found("HOME").isEmpty(), "TYPE=HOME on Marta's address")
    }

    @Test
    fun `bytes are not words`() {
        // A base64 photo is a few kilobytes that match almost any three
        // characters somebody types - and `PHOTO` is not the only property a
        // card can carry bytes in.
        put(
            "uid-foto", "Nina Nueva",
            "PHOTO;ENCODING=b;TYPE=JPEG:/9j/4AAQSkZJRgABAQEAYABgAAD2wBDAAo\r\n" +
                "X-SOMETHING;ENCODING=BASE64:QmxvYmJ5IG1jYmxvYmZhY2U=\r\n",
        )
        assertEquals(listOf("Nina Nueva"), found("Nina"), "she is findable by her name")
        assertTrue(found("4AAQSkZJRg").isEmpty(), "the photo's bytes")
        assertTrue(found("QmxvYmJ5").isEmpty(), "and bytes under a name nobody knows")
    }

    @Test
    fun `a phone search does not answer with an identifier that has digits in it`() {
        // The digits clause had the same problem, and worse: it takes the
        // separators out of both sides, so a UUID becomes one long number.
        // Eight consecutive digits of Marta's, which is enough to count as
        // somebody typing a phone number (six) rather than being left to the
        // plain text match.
        assertEquals("17896432", Phones.digitsTyped("17896432"), "a phone search, as far as the box knows")
        assertTrue("17896432" in martaUid, "and it is sitting inside her UID")
        assertTrue(found("17896432").isEmpty(), "which is not a phone number of anybody's")

        assertTrue(found("28672").isEmpty(), "five digits, left to the plain text match")
    }

    @Test
    fun `the cards written before the column existed are filled in`() {
        // What an update looks like: rows already in the database, written by
        // a version that had no column to put this in. Empty is a state no
        // card can reach by itself - every card has at least BEGIN and END.
        val href = "${book}old.vcf"
        val old = card("uid-old", "Grace Hopper", "EMAIL:grace@example.com\r\n")
        db.ocrmQueries.upsertContact(
            href = href, book = book, etag = "\"e\"", vcard = old,
            uid = "uid-old", name = "Grace Hopper", sort_key = "grace hopper", search_text = "",
            is_group = 0, dirty = 0, is_new = 0, deleted = 0, conflict = null, favorite = 0,
        )
        assertTrue(ocrm.contactList("grace@example.com").isEmpty(), "not searchable yet")

        assertEquals(1, store.fillSearchText(), "one row was waiting")

        assertEquals(listOf("Grace Hopper"), ocrm.contactList("grace@example.com").map { it.name })
        assertEquals(0, store.fillSearchText(), "and the next run finds nothing to do")
    }

    @Test
    fun `opening the app is what fills them in`() {
        // The test above calls the backfill by hand, which proves it works and
        // not that anything runs it. This is the update as somebody lives it:
        // rows already in the database, then the app starts.
        val href = "${book}old.vcf"
        db.ocrmQueries.upsertContact(
            href = href, book = book, etag = "\"e\"",
            vcard = card("uid-old", "Grace Hopper", "EMAIL:grace@example.com\r\n"),
            uid = "uid-old", name = "Grace Hopper", sort_key = "grace hopper", search_text = "",
            is_group = 0, dirty = 0, is_new = 0, deleted = 0, conflict = null, favorite = 0,
        )
        assertTrue(ocrm.contactList("grace@example.com").isEmpty(), "the running app knows nothing of it")

        val started = Ocrm(
            db,
            Secret(ConnectionCode.encode(connection)),
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            allowHttp = true,
        )

        assertEquals(listOf("Grace Hopper"), started.contactList("grace@example.com").map { it.name })
    }
}
