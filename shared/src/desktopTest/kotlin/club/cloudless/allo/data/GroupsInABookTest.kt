package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Groups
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
import kotlin.test.assertTrue

/**
 * Groups as the database sees them (#337): one book's words, found by the
 * search, carried into the archive, and never a reason to send a card that
 * did not change.
 */
class GroupsInABookTest {
    private val work = "/carddav/u/work/"
    private val home = "/carddav/u/home/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(work, home), null)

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

    /** As another client writes it: two lines, one with an item prefix. */
    private val adaCard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada Lovelace\r\n" +
        "CATEGORIES:Clients\r\nitem1.CATEGORIES:family\r\nX-OTHER:keep\\, me\r\nEND:VCARD\r\n"

    private fun put(book: String, uid: String, name: String, extra: String = "") = store.upsertContact(
        StoredContact("$book$uid.vcf", book, "\"e\"", VCard.create(uid, name).write().replace("END:VCARD", extra + "END:VCARD")),
    )

    init {
        store.upsertContact(StoredContact("${work}uid-ada.vcf", work, "\"e\"", adaCard))
        put(work, "uid-bob", "Bob Babbage", "CATEGORIES:Family,Climbing\r\n")
        put(home, "uid-mum", "Mum", "CATEGORIES:Home\\, close\r\n")
    }

    @Test
    fun `the groups offered are the ones of that book only`() {
        assertEquals(listOf("Clients", "Climbing", "family"), ocrm.groupsIn(work))
        assertEquals(listOf("Home, close"), ocrm.groupsIn(home))
    }

    @Test
    fun `the search finds somebody by a group`() {
        ocrm.selectBook(work)
        assertEquals(setOf("Ada Lovelace", "Bob Babbage"), ocrm.contactList("family").map { it.name }.toSet())
        assertEquals(listOf("Bob Babbage"), ocrm.contactList("climb").map { it.name })
    }

    @Test
    fun `saving the groups somebody is already in leaves the card unsent and untouched`() {
        val href = "${work}uid-ada.vcf"
        ocrm.setGroups(href, listOf("Clients", "family"))
        val after = store.contact(href)!!
        assertEquals(adaCard, after.vcard, "a card nobody changed came back rewritten")
        assertFalse(after.dirty, "a card nobody changed is about to be sent")
    }

    @Test
    fun `a new group is written onto the card, the rest of it kept`() {
        val href = "${work}uid-ada.vcf"
        ocrm.setGroups(href, listOf("Clients", "family", "Chess"))
        val after = store.contact(href)!!
        assertTrue(after.dirty)
        val card = VCard.parse(after.vcard)
        assertEquals(listOf("Clients", "family", "Chess"), Groups.of(card))
        assertTrue("X-OTHER:keep\\, me" in after.vcard, after.vcard)
    }

    @Test
    fun `the archive carries the groups`() {
        val (people, _) = ocrm.everything()
        assertEquals(listOf("Family", "Climbing"), people.single { it.uid == "uid-bob" }.groups)
        assertEquals(listOf("Clients", "family"), people.single { it.uid == "uid-ada" }.groups)
    }
}
