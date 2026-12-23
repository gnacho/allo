package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Kind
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
 * What the restore says about rows whose person is gone (#282).
 *
 * The dialog counts them so that somebody knows where they went, and the home
 * screen offers them for review. Those were two different counts of the same
 * rows. Measured on a device before the fix: a person deleted on this phone, a
 * backup taken before that restored, and
 *
 *     dialog      = "Added 0 people and 2 entries. 6 were already here..."
 *     home screen = "2 things belong to somebody who is gone"
 *
 * `plan` asked every card including tombstones, so the tombstone answered for
 * the person it is the absence of. The orphan screen asks only the living.
 *
 * The three cases below are the three ways the two answers came apart: a card
 * deleted here, a phone with nothing alive in it, and a relationship whose far
 * end is gone. All three are now one question asked of [club.cloudless.allo.core.Orphans].
 */
class RestoreOntoADeletedCardTest {
    private val work = "/carddav/u/work/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private fun phone(): Pair<OcrmDatabase, Ocrm> {
        val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        return db to Ocrm(
            db,
            Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(work), null))),
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            allowHttp = true,
        )
    }

    private fun card(store: SqlStore, uid: String, name: String) =
        store.upsertContact(StoredContact("$work$uid.vcf", work, "etag-of-$uid", VCard.create(uid, name).write()))

    @Test
    fun `a card deleted here is not somebody the rows it owns can belong to`() {
        val (db, o) = phone()
        val store = SqlStore(db)
        card(store, "uid-ada", "Ada Lovelace")
        card(store, "uid-bob", "Bob Vivo")
        o.selectBook(work)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota", "body" to ""))
        val file = o.backup()
        o.deleteContact("${work}uid-ada.vcf")

        val plan = o.restore(file)

        assertEquals(1, o.orphansEverywhere().size, "la escena exige que la pantalla de inicio la cuente")
        assertEquals(1, plan.orphans, "el dialogo del restore cuenta lo mismo que la pantalla a la que manda")
    }

    @Test
    fun `a card simply missing from the file is counted the same way`() {
        // The control: nothing was deleted here, the file just has a row and
        // not the person it is about. This one was always counted, which is
        // why the case above went unnoticed.
        val (db, o) = phone()
        val store = SqlStore(db)
        card(store, "uid-ada", "Ada Lovelace")
        card(store, "uid-bob", "Bob Vivo")
        o.selectBook(work)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota", "body" to ""))
        val file = o.backup()

        val (db2, other) = phone()
        card(SqlStore(db2), "uid-bob", "Bob Vivo")
        val plan = other.restore(file.copy(contacts = file.contacts.filterNot { "uid-ada" in it.vcard }))

        assertEquals(1, other.orphansEverywhere().size)
        assertEquals(1, plan.orphans)
    }

    @Test
    fun `a phone with nobody alive in it is told about nothing`() {
        // `Orphans.isOrphan` answers no to everything when nothing is alive,
        // so that a failed read of the address book cannot cascade into
        // offering to delete everything written. The dialog used to announce
        // rows as "listed under entries without a person" onto a screen that
        // would list none of them.
        val (db, o) = phone()
        val store = SqlStore(db)
        card(store, "uid-ada", "Ada Lovelace")
        o.selectBook(work)
        o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "una nota", "body" to ""))
        val file = o.backup()

        val (_, empty) = phone()
        val plan = empty.restore(file.copy(contacts = emptyList()))

        assertEquals(0, empty.orphansEverywhere().size, "la escena exige que la pantalla no ofrezca nada")
        assertEquals(0, plan.orphans, "y el dialogo no nombra lo que la pantalla no va a listar")
    }

    @Test
    fun `a relationship whose far end is gone is counted too`() {
        // The count was `contact !in uids` and nothing else, so a row that is
        // an orphan for the other reason - #146, the person at the far end -
        // was never part of it.
        val (db, o) = phone()
        val store = SqlStore(db)
        card(store, "uid-ada", "Ada Lovelace")
        card(store, "uid-bob", "Bob Vivo")
        o.selectBook(work)
        o.add(Kind.RELATIONSHIP, "uid-ada", jsonObj("type" to "colleague", "other" to "uid-bob"))
        val file = o.backup()

        // Bob is left out of the file as well: it carries both cards, so
        // restoring it whole puts the far end back and nothing is gone.
        val (db2, other) = phone()
        card(SqlStore(db2), "uid-ada", "Ada Lovelace")
        val plan = other.restore(file.copy(contacts = file.contacts.filterNot { "uid-bob" in it.vcard }))

        assertTrue(other.orphansEverywhere().isNotEmpty(), "la escena exige que la pantalla la cuente")
        assertEquals(other.orphansEverywhere().size, plan.orphans)
    }
}
