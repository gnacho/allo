package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Backup
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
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
import kotlin.test.assertTrue

/**
 * A backup taken before the phone's book was moved into an account (#160).
 *
 * Measured before the fix, real SQLite. Cards were matched on `href`, and
 * moving a book is the operation that changes every one of them, so everybody
 * came back a second time under the old href:
 *
 * ```
 * plan         = new=[local:default/uid-ada.vcf] kept=0
 * table rows   = [local:default/uid-ada.vcf, /carddav/u/mine/uid-ada.vcf]
 * cards shown  = [/carddav/u/mine/uid-ada.vcf]
 * local counts = (1, 0)
 * ```
 *
 * The list of everybody shows one of the two, so the second card only turns up
 * when the book picker is switched to this phone, with none of her rows on it;
 * the sync screen went back to offering to move a book whose one card is
 * somebody already in the account; and deleting that person from the account
 * left her in the list with none of her rows - which from the outside reads as
 * *I deleted her, she is still there, and her note is gone.*
 */
class RestoreAfterMoveTest {
    private val account = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(account), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private fun card(book: String, uid: String, name: String) =
        store.upsertContact(StoredContact("$book$uid.vcf", book, null, VCard.create(uid, name).write()))

    /** What the backup button writes, with everything this phone has in it. */
    private fun backup(): String = Backup.write(
        Backup.Content(
            exportedAt = 0L,
            contacts = o.books().flatMap { store.contacts(it) },
            items = o.allItemsEverywhere(),
            pending = store.pendingOps(),
        ),
    )

    private fun hrefsInTable() = o.books().flatMap { b -> store.contacts(b).map { it.href } }.sorted()

    @Test
    fun `a backup from before the move does not bring everybody back twice`() {
        card(LocalBook.ID, "uid-ada", "Ada Lovelace")
        o.selectBook(LocalBook.ID)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota suya", "body" to ""))
        val file = backup()
        o.adoptLocal(account)

        val plan = o.restore(Backup.read(file)!!)

        assertEquals(emptyList(), plan.contacts.map { it.href }, "she is already here, under her new href")
        assertEquals(1, plan.contactsKept)
        assertEquals(listOf("${account}uid-ada.vcf"), hrefsInTable())
        assertEquals(1, o.contactListEverywhere().size)
    }

    @Test
    fun `so the phone does not offer to move a book that looks empty`() {
        card(LocalBook.ID, "uid-ada", "Ada Lovelace")
        o.selectBook(LocalBook.ID)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota suya", "body" to ""))
        val file = backup()
        o.adoptLocal(account)

        o.restore(Backup.read(file)!!)

        assertEquals(0L to 0L, o.localCounts(), "nothing written here any more, and nothing offered")
    }

    @Test
    fun `and deleting her afterwards takes her out of the list`() {
        card(LocalBook.ID, "uid-ada", "Ada Lovelace")
        o.selectBook(LocalBook.ID)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota suya", "body" to ""))
        val file = backup()
        o.adoptLocal(account)
        o.restore(Backup.read(file)!!)

        o.selectBook(account)
        o.deleteContact("${account}uid-ada.vcf")

        assertEquals(emptyList(), o.contactListEverywhere().map { it.uid }, "gone, rather than a ghost")
        assertEquals(emptyList(), o.allItemsEverywhere().map { it.kind })
    }

    @Test
    fun `somebody the file has and this phone does not is still restored`() {
        // The whole point of the feature: what is missing comes back. Measured
        // here so that matching by UID cannot quietly become "restore nothing".
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        card(account, "uid-bea", "Bea Solo")
        val file = backup()
        store.removeContact("${account}uid-bea.vcf")

        val plan = o.restore(Backup.read(file)!!)

        assertEquals(listOf("${account}uid-bea.vcf"), plan.contacts.map { it.href })
        assertTrue(o.contactListEverywhere().map { it.uid }.containsAll(listOf("uid-ada", "uid-bea")))
    }

    @Test
    fun `a card with no readable UID is still matched on its href alone`() {
        // Not a vCard this build can parse a UID out of, which is the one case
        // where href is all there is to go on. It must still not arrive twice.
        val href = "${account}odd.vcf"
        store.upsertContact(StoredContact(href, account, null, "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Sin UID\r\nEND:VCARD\r\n"))
        o.selectBook(account)
        val file = backup()

        val plan = o.restore(Backup.read(file)!!)

        assertEquals(emptyList(), plan.contacts.map { it.href })
        assertEquals(listOf(href), hrefsInTable())
    }

    @Test
    fun `two cards with no readable UID are not read as the same person`() {
        // "No UID" is not an identity. Treating a missing one as a value to
        // match on would hand back the wrong answer in the direction that
        // costs: a card the file has and this phone does not, not restored
        // because some other unreadable card happens to be here.
        val here = "${account}odd-here.vcf"
        val missing = "${account}odd-missing.vcf"
        store.upsertContact(StoredContact(here, account, null, "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Aqui sin UID\r\nEND:VCARD\r\n"))
        store.upsertContact(StoredContact(missing, account, null, "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Perdida sin UID\r\nEND:VCARD\r\n"))
        o.selectBook(account)
        val file = backup()
        store.removeContact(missing)

        val plan = o.restore(Backup.read(file)!!)

        assertEquals(listOf(missing), plan.contacts.map { it.href }, "the one that is missing comes back")
        assertEquals(listOf(here, missing).sorted(), hrefsInTable())
    }

    @Test
    fun `the same person carded in two books stays that way`() {
        // Legitimate and handled on purpose (#148): her card is in the account
        // and on the phone. A restore of a file holding both, onto a phone
        // holding both, changes nothing - which is what matters, since the
        // alternative to UID matching here was a second href for each of them.
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        val file = backup()

        val plan = o.restore(Backup.read(file)!!)

        assertEquals(emptyList(), plan.contacts.map { it.href })
        assertEquals(
            listOf("${LocalBook.ID}uid-ada.vcf", "${account}uid-ada.vcf").sorted(),
            hrefsInTable(),
            "both still here, neither duplicated",
        )
    }
}
