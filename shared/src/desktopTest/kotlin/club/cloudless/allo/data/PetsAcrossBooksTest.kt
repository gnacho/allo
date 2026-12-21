package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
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
 * What the pets screen can see (#136).
 *
 * It is the only screen that lists pets, and a pet belongs to a person rather
 * than to an address book - `Kind.PET` is not `bookScoped`, unlike the diary.
 * Measured before the fix, with a pet filed with each of two people in two
 * books:
 *
 * ```
 * books()                                   = [local:default/, /carddav/u/mine/]
 * screen with local:default/ open  -> pets  = [Perro de Bea]
 * screen with /carddav/u/mine/ open -> pets = [Gato de Ada]
 * every pet on the phone                    = [Perro de Bea, Gato de Ada]
 * ```
 *
 * Two pets, and the screen never showed more than one.
 */
class PetsAcrossBooksTest {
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

    private fun card(book: String, uid: String, name: String) {
        store.upsertContact(
            StoredContact(
                "$book$uid.vcf",
                book,
                if (LocalBook.isLocal(book)) null else "\"e1\"",
                VCard.create(uid, name).write(),
                dirty = LocalBook.isLocal(book),
                isNew = LocalBook.isLocal(book),
            ),
        )
    }

    /** What the screen reads, after the fix and in one place. */
    private fun onScreen(): List<Pair<String?, String?>> {
        val people = o.contactListEverywhere().associateBy { it.uid }
        return o.itemsOfKindEverywhere(Kind.PET)
            .sortedBy { it.data.string("name")?.lowercase() }
            .map { it.data.string("name") to people[it.contact]?.name }
    }

    /** A pet with each of two people, in two books, as they get written. */
    private fun oneEach() {
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-bea", "Bea Solo")
        o.selectBook(account)
        o.add(Kind.PET, "uid-ada", jsonObj("name" to "Gato de Ada", "species" to "cat"))
        o.selectBook(LocalBook.ID)
        o.add(Kind.PET, "uid-bea", jsonObj("name" to "Perro de Bea", "species" to "dog"))
    }

    @Test
    fun `every pet is there, whichever book is open`() {
        oneEach()

        assertEquals(listOf("Gato de Ada", "Perro de Bea"), onScreen().map { it.first })
        o.selectBook(account)
        assertEquals(listOf("Gato de Ada", "Perro de Bea"), onScreen().map { it.first }, "same list, other book open")
    }

    @Test
    fun `each one still has their person's name next to it`() {
        oneEach()

        assertEquals(
            listOf("Gato de Ada" to "Ada Lovelace", "Perro de Bea" to "Bea Solo"),
            onScreen(),
        )
    }

    @Test
    fun `the empty state is about the phone, not about the open book`() {
        // The measured dead end: pets written on people in the account, the
        // phone sitting on its own book, and a screen saying `No pets` with a
        // hint about adding them from a person's card.
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        o.add(Kind.PET, "uid-ada", jsonObj("name" to "Gato de Ada", "species" to "cat"))
        o.selectBook(LocalBook.ID)

        assertTrue(onScreen().isNotEmpty(), "the phone has a pet, so the screen is not empty")
    }

    @Test
    fun `a pet is listed once, not once per book`() {
        oneEach()

        assertEquals(2, onScreen().size)
        assertEquals(onScreen().size, onScreen().distinct().size)
    }

    @Test
    fun `somebody in two books does not double their pets`() {
        // The same uid in the account and in the phone's book - a restored
        // backup, or a card uploaded from another device.
        card(account, "uid-ada", "Ada Lovelace")
        card(LocalBook.ID, "uid-ada", "Ada local")
        o.selectBook(account)
        o.add(Kind.PET, "uid-ada", jsonObj("name" to "Gato de Ada", "species" to "cat"))

        assertEquals(listOf("Gato de Ada"), onScreen().map { it.first })
        assertEquals(1, onScreen().size, "one pet, one row, even with two cards of her")
    }

    @Test
    fun `a pet whose person is gone stays off the screen`() {
        // The orphan rule is untouched: `itemsOfKindEverywhere` filters by the
        // uids any card holds, anywhere.
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        o.add(Kind.PET, "uid-ada", jsonObj("name" to "Gato de Ada", "species" to "cat"))
        store.removeContact("${account}uid-ada.vcf")
        card(account, "uid-zoe", "Zoe Keeper")

        assertEquals(emptyList(), onScreen().map { it.first }, "her card is gone, so her cat is nobody's")
    }

    @Test
    fun `the diary is not widened by this`() {
        // `JOURNAL_ENTRY` is bookScoped on purpose: an entry belongs to the
        // book it was written in, and this change must not leak into it.
        card(account, "uid-ada", "Ada Lovelace")
        o.selectBook(account)
        o.add(Kind.JOURNAL_ENTRY, null, jsonObj("title" to "Un dia en la cuenta", "mentions" to listOf("uid-ada")))
        o.selectBook(LocalBook.ID)

        assertEquals(emptyList(), o.itemsOfKind(Kind.JOURNAL_ENTRY), "the phone's book has no entries of its own")
    }

    @Test
    fun `a phone with no account reads exactly what it read before`() {
        o.useWithoutAccount()
        val bea = VCard.parse(o.newContact("Bea Solo").vcard).uid!!
        o.add(Kind.PET, bea, jsonObj("name" to "Perro de Bea", "species" to "dog"))

        assertEquals(listOf("Perro de Bea" to "Bea Solo"), onScreen())
        assertEquals(o.itemsOfKind(Kind.PET).size, onScreen().size, "one book, so both readings agree")
    }
}
