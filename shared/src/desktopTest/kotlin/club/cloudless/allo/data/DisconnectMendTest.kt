package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LifeEvents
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

/**
 * Signing out mends the names its own rows are left holding (#154).
 *
 * Measured before the fix, real SQLite: her card in the account, his on the
 * phone only, and a note, a wedding, a diary entry and a relationship all
 * written in the phone's own book - which `disconnect` keeps on purpose.
 *
 * ```
 * after cards = [uid-bea]
 * orphans     = [NOTE, RELATIONSHIP]
 * events      = [[uid-ada, uid-bea]]
 * entries     = [[uid-ada]]
 * ```
 *
 * The note and the relationship are offered in the review. The event and the
 * entry are not, and should not be, but they were both still carrying a UID
 * that resolves to nobody and nothing would ever take it out: `mendRefs` runs
 * on a deletion made here and after a whole sync (#147), and after signing out
 * there is neither. Pair again and move this book into an account - the
 * documented way to merge the two - and the dead references go up with it.
 */
class DisconnectMendTest {
    private val account = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)

    private fun code() =
        ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(account), null))

    private fun phone() = Ocrm(
        db,
        Secret(code()),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private val o = phone()

    private fun card(book: String, uid: String, name: String) =
        store.upsertContact(StoredContact("$book$uid.vcf", book, "\"e\"", VCard.create(uid, name).write()))

    private fun guest(uid: String) = LifeEvents.Participant(uid, null, null)

    private fun wedding(vararg who: LifeEvents.Participant) = o.add(
        Kind.LIFE_EVENT, null,
        LifeEvents.input("married", 1835, 7, 8, "La boda", "", "", who.toList()),
    )

    private fun entry(vararg mentions: String) =
        o.add(Kind.JOURNAL_ENTRY, null, Journal.input(2026, 12, 22, "Un dia", "con ella", "good", mentions.toList()))

    private fun guests() =
        o.itemsOfKind(Kind.LIFE_EVENT).map { e -> LifeEvents.participantsOf(e.data).mapNotNull { it.contact } }

    private fun mentions() = o.itemsOfKind(Kind.JOURNAL_ENTRY).map { Journal.mentionsOf(it.data) }

    @Test
    fun `signing out takes the account's people out of the rows kept here`() {
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        o.selectBook(LocalBook.ID)
        wedding(guest("uid-ada"), guest("uid-bea"))
        entry("uid-ada")

        o.disconnect()

        assertEquals(listOf(listOf("uid-bea")), guests(), "the wedding happened, with one fewer name")
        assertEquals(listOf(emptyList()), mentions(), "and the day stays, as it does everywhere else")
    }

    @Test
    fun `and the rows that belong to nobody are still offered, not swept`() {
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        o.selectBook(LocalBook.ID)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "nota de ella", "body" to ""))
        o.add(Kind.RELATIONSHIP, "uid-bea", jsonObj("type" to "friend", "other" to "uid-ada"))
        wedding(guest("uid-ada"))

        o.disconnect()

        // The note belongs to her, the relationship points at her, and the
        // wedding has nobody left at it: three rows somebody wrote, offered by
        // name rather than deleted behind their back.
        assertEquals(
            listOf(Kind.LIFE_EVENT, Kind.NOTE, Kind.RELATIONSHIP),
            o.orphansEverywhere().map { it.kind }.sortedBy { it.wire },
        )
    }

    @Test
    fun `somebody still here keeps their place in what was written`() {
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        card(LocalBook.ID, "uid-cole", "Cole Solo")
        o.selectBook(LocalBook.ID)
        wedding(guest("uid-bea"), guest("uid-cole"))
        entry("uid-bea", "uid-cole")

        o.disconnect()

        assertEquals(listOf(listOf("uid-bea", "uid-cole")), guests())
        assertEquals(listOf(listOf("uid-bea", "uid-cole")), mentions())
        assertEquals(emptyList(), o.orphansEverywhere())
    }

    @Test
    fun `with no cards left at all, nothing is rewritten`() {
        // Same refusal as everywhere else: an address book that reads as empty
        // is the one input that must never be taken for "everybody is gone",
        // because this writes. Here it costs nothing - with no cards there is
        // no screen showing any of these people either.
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(LocalBook.ID)
        wedding(guest("uid-ada"))
        entry("uid-ada")

        o.disconnect()

        assertEquals(listOf(listOf("uid-ada")), guests())
        assertEquals(listOf(listOf("uid-ada")), mentions())
    }

    @Test
    fun `what signing out mends does not ride into the next account`() {
        // Why this matters rather than being invisible tidiness: pairing again
        // and moving this book into the account is the documented way to merge
        // the two, and it sends every row up.
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        o.selectBook(LocalBook.ID)
        wedding(guest("uid-ada"), guest("uid-bea"))
        entry("uid-ada", "uid-bea")

        o.disconnect()
        val again = phone()
        again.adoptLocal(account)

        assertEquals(
            listOf(listOf("uid-bea")),
            again.itemsOfKind(Kind.LIFE_EVENT).map { e -> LifeEvents.participantsOf(e.data).mapNotNull { it.contact } },
        )
        assertEquals(
            listOf(listOf("uid-bea")),
            again.itemsOfKind(Kind.JOURNAL_ENTRY).map { Journal.mentionsOf(it.data) },
        )
    }
}
