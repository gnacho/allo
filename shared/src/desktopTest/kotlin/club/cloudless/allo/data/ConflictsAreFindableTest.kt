package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A conflict is findable from every book, and stays findable (#272).
 *
 * `contact_conflict_hint` says *"You're seeing the server's version. Your edit
 * of the phone is saved."* It was saved in `contact.conflict`, which nothing
 * listed. Measured before this, real SQLite and the real `syncNow`, with the
 * conflict stored by a real `412` on the `PUT`:
 *
 * ```
 * right after the conflict   count=1  icon in the list=yes  reachable=yes
 * one more sync, nothing new count=0  icon=yes              reachable=yes
 * looking at the other book  count=0  in no list at all     reachable=NO
 * ```
 *
 * The count came out of the run's report, which is in memory and starts the
 * next run at zero - #138's bug one table over - and the icon is drawn by the
 * open book's own list, so a card in another book carried it nowhere.
 */
class ConflictsAreFindableTest {
    private val work = "/carddav/u/work/"
    private val home = "/carddav/u/home/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private lateinit var store: SqlStore
    private lateinit var o: Ocrm

    /** The cards the server holds, by href. */
    private val onServer = mutableMapOf<String, String>()

    /** Refuse the next write of this href with a 412, as a changed card does. */
    private var clash: String? = null

    private fun ocrm() {
        val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        store = SqlStore(db)
        o = Ocrm(
            db,
            Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(work, home), null))),
            HttpClient(
                MockEngine { request ->
                    val path = request.url.encodedPath
                    val m = request.method.value
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    val xml = headersOf("Content-Type", "application/xml")
                    when {
                        // No relationship module here: this is about cards.
                        "prm/api" in path -> respond(
                            """{"message":"Not Found"}""",
                            HttpStatusCode.NotFound,
                            headersOf("Content-Type", "application/json"),
                        )
                        m == "PUT" ->
                            if (path == clash) {
                                respond("", HttpStatusCode.PreconditionFailed)
                            } else {
                                onServer[path] = body
                                respond("", HttpStatusCode.Created, headersOf("ETag", "\"e-${onServer.size}\""))
                            }
                        m == "REPORT" && "addressbook-multiget" in body -> {
                            val hrefs = Regex("<[a-z]*:?href>([^<]+)</").findAll(body).map { it.groupValues[1] }.toList()
                            respond(multistatus(hrefs.filter { it in onServer }), HttpStatusCode.MultiStatus, xml)
                        }
                        m == "REPORT" -> respond(
                            multistatus(onServer.keys.filter { it.startsWith(path) }),
                            HttpStatusCode.MultiStatus,
                            xml,
                        )
                        else -> respond(multistatus(emptyList()), HttpStatusCode.MultiStatus, xml)
                    }
                },
            ),
            allowHttp = true,
        )
    }

    private fun multistatus(hrefs: List<String>) = buildString {
        append("""<?xml version="1.0"?><d:multistatus xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">""")
        for (href in hrefs) {
            append("<d:response><d:href>$href</d:href><d:propstat><d:prop>")
            append("""<d:getetag>"srv-${onServer[href]?.length}"</d:getetag>""")
            append("<card:address-data>${onServer[href].orEmpty().replace("\r\n", "\n")}</card:address-data>")
            append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>")
        }
        append("<d:sync-token>t-1</d:sync-token></d:multistatus>")
    }

    /**
     * Somebody in [book] whose edit loses to a newer version on the server,
     * the way it happens: the `PUT` comes back `412`, the phone reads what is
     * up there and keeps what was typed in `conflict`.
     */
    private suspend fun conflicted(book: String, name: String): String {
        o.selectBook(book)
        o.newContact(name)
        o.syncNow()
        val href = store.contacts(book).first { VCard.parse(it.vcard).first("FN")?.value == name }.href

        o.editContact(href) { it.set("TEL", "+34 600 111 222") }
        onServer[href] = VCard.parse(onServer[href]!!).set("EMAIL", "ada@web.test").write()
        clash = href
        o.syncNow()
        clash = null

        assertNotNull(store.contact(href)?.conflict, "the conflict is stored for real")
        return href
    }

    @Test
    fun `the card whose edit lost is in the list`() = runTest {
        ocrm()
        val href = conflicted(home, "Ada Lovelace")

        val rows = o.conflictedCards()

        assertEquals(listOf(href), rows.map { it.href })
        assertTrue(rows.single().conflict, "and it is marked as one")
        assertEquals(home, rows.single().book, "named by the book it is in")
    }

    @Test
    fun `and it is there whichever book is being looked at`() = runTest {
        ocrm()
        val href = conflicted(home, "Ada Lovelace")

        // This was the bug: with the other book open the card was in no list,
        // carried no icon anywhere, and was counted nowhere.
        o.selectBook(work)
        o.newContact("Grace Hopper")
        o.syncNow()

        assertEquals(listOf(href), o.conflictedCards().map { it.href }, "still findable from here")
        assertTrue(
            o.contactList().none { it.conflict },
            "which the open book's own list cannot say, because the card is not in it",
        )
    }

    @Test
    fun `and it is still there a sync later, with nothing new in it`() = runTest {
        ocrm()
        val href = conflicted(home, "Ada Lovelace")

        val again = o.syncNow()

        assertEquals(0, again.conflicts, "the run's report saw none, which is what it is for")
        assertEquals(
            listOf(href),
            o.conflictedCards().map { it.href },
            "and the edit is still sitting there, which is what the screen counts",
        )
    }

    @Test
    fun `choosing a version takes it off the list`() = runTest {
        ocrm()
        val href = conflicted(home, "Ada Lovelace")

        o.keepServer(href)

        assertEquals(emptyList(), o.conflictedCards().map { it.href })
    }

    @Test
    fun `and so does editing the card, which is choosing too`() = runTest {
        ocrm()
        val href = conflicted(home, "Ada Lovelace")

        o.editContact(href) { it.set("TEL", "+34 699 999 999") }

        assertEquals(emptyList(), o.conflictedCards().map { it.href }, "the edit closed it (#158)")
    }

    @Test
    fun `a conflict in each book is one row each`() = runTest {
        ocrm()
        val one = conflicted(home, "Ada Lovelace")
        val two = conflicted(work, "Grace Hopper")

        assertEquals(setOf(one, two), o.conflictedCards().map { it.href }.toSet())
    }

    @Test
    fun `a card nobody is in two minds about is not on the list`() = runTest {
        ocrm()
        o.selectBook(home)
        o.newContact("Ada Lovelace")
        o.syncNow()

        assertEquals(emptyList(), o.conflictedCards().map { it.href })
    }

    @Test
    fun `a deleted card is not offered either, because there is nothing to choose`() = runTest {
        ocrm()
        val href = conflicted(home, "Ada Lovelace")

        store.upsertContact(store.contact(href)!!.copy(deleted = true))

        assertEquals(emptyList(), o.conflictedCards().map { it.href })
    }

    @Test
    fun `a group whose edit lost is on the list, unlike the lists of people`() = runTest {
        ocrm()
        // `visibleContacts` leaves groups out, on purpose: they are not people.
        // An edit of one that lost still has nowhere else to be seen.
        val href = home + "the-team.vcf"
        store.upsertContact(
            StoredContact(
                href = href,
                book = home,
                etag = "\"e1\"",
                vcard = VCard.create("the-team", "The team").set("X-ADDRESSBOOKSERVER-KIND", "group").write(),
                conflict = VCard.create("the-team", "The team").write(),
            ),
        )

        assertEquals(listOf(href), o.conflictedCards().map { it.href })
    }
}
