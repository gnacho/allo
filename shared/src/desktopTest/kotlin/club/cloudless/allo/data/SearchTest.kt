package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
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
 * Finding somebody by typing part of their name.
 *
 * Against real SQLite, because what went wrong in #76 was in the query: `LIKE`
 * folds case for ASCII and nothing else, so `jose` found nobody in an address
 * book whose names are mostly accented. A fake store would have agreed with
 * whatever Kotlin said and proved nothing about the column the search reads.
 */
class SearchTest {
    private val book = "local:default/"

    private fun ocrm(): Ocrm {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OcrmDatabase.Schema.create(driver)
        val db = OcrmDatabase(driver)
        val store = SqlStore(db)
        for ((uid, name) in people) {
            store.upsertContact(StoredContact(book + uid + ".vcf", book, null, card(uid, name)))
        }
        // No account: searching is a local question, and this is the shape the
        // app is in for somebody who has never connected it to anything.
        return Ocrm(db, NoSecret, HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), allowHttp = true)
    }

    private object NoSecret : SecretStore {
        override fun load(): String? = null
        override fun save(value: String) = Unit
        override fun clear() = Unit
    }

    private val people = listOf(
        "jose" to "José Pérez",
        "ana" to "Ana Ruiz",
        "tomas" to "Tomás Muñoz",
        "alvaro" to "Álvaro Gil",
    )

    private fun card(uid: String, name: String) = VCard.create(uid, name).write()
        .replace("END:VCARD", "TEL;TYPE=CELL:+34 600 ${uid.length}00 111\r\nEND:VCARD")

    private fun found(query: String) = ocrm().contactList(query).map { it.name }

    @Test
    fun `a name typed without its accent finds the person`() {
        assertEquals(listOf("José Pérez"), found("jose"))
        assertEquals(listOf("José Pérez"), found("perez"))
        assertEquals(listOf("Tomás Muñoz"), found("munoz"))
        assertEquals(listOf("Tomás Muñoz"), found("tomas"))
        assertEquals(listOf("Álvaro Gil"), found("alvaro"))
    }

    @Test
    fun `a name typed with its accent still finds the person`() {
        // The half that already worked, and the half a careless fix breaks:
        // searching only the folded column fails for exactly this.
        assertEquals(listOf("José Pérez"), found("José"))
        assertEquals(listOf("José Pérez"), found("josé"))
        assertEquals(listOf("Tomás Muñoz"), found("Muñoz"))
    }

    @Test
    fun `shouting finds the person too`() {
        // This is the case that needs the typed query folded as well as the
        // stored one, and the only one that does: `LIKE` folds case for ASCII,
        // so É and é are two different letters to it, and the folded column is
        // all lower case. Caps lock, or a keyboard that capitalises, is not an
        // unusual way for a search box to be filled in.
        assertEquals(listOf("José Pérez"), found("JOSÉ"))
        assertEquals(listOf("Tomás Muñoz"), found("MUÑOZ"))
        assertEquals(listOf("Álvaro Gil"), found("ÁLVARO"))
    }

    @Test
    fun `searching for somebody who is not there finds nobody`() {
        assertEquals(emptyList(), found("zzz"))
        assertEquals(emptyList(), found("josee"))
    }

    @Test
    fun `an empty search is everybody, in sorted order`() {
        // Folded sorting, which is the other thing `sort_key` is for: Álvaro
        // belongs next to Ana, not after Tomás.
        assertEquals(listOf("Álvaro Gil", "Ana Ruiz", "José Pérez", "Tomás Muñoz"), found(""))
    }

    @Test
    fun `the vcard is still searched, which is what finds a phone number`() {
        // Numbers and addresses have no accents to fold, and dropping the raw
        // match while fixing the folded one would take this with it.
        assertEquals(listOf("José Pérez"), found("600 400 111"))
    }

    @Test
    fun `a wildcard typed into the box is a character, not a wildcard`() {
        // `%` matches everything in LIKE, so escaping it is what stops the box
        // from answering "everybody" to somebody who typed a percent sign.
        assertEquals(emptyList(), found("%"))
        assertEquals(emptyList(), found("_"))
    }
}
