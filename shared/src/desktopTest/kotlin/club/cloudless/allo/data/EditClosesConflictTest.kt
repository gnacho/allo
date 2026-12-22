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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Editing a card closes an open conflict, so nothing offers to undo it (#158).
 *
 * Measured before the fix, real SQLite. The sheet shows the server's version
 * and says *"Your edit of the phone is saved."* She adds a phone number and
 * presses **Use mine**, which reads like "put my version back":
 *
 * ```
 * edited while conflicted    = [..., TEL:+34 699 999 999]
 * after keepMine on the edit = [..., TEL:+34 600 111 222]
 * ```
 *
 * The number she had just typed was gone and the old one was back, silently:
 * `keepMine` restores the version stored when the conflict happened, which by
 * then is older than what is on screen, and `edit` never touched `conflict`.
 */
class EditClosesConflictTest {
    private val book = "/carddav/u/mine/"
    private val href = "${book}ada.vcf"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", listOf(book), null))),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    /** Hers, with the number she added here before the server disagreed. */
    private val mine = VCard.create("uid-ada", "Ada Lovelace")
        .set("EMAIL", "ada@old.test")
        .set("TEL", "+34 600 111 222")
        .write()

    /** The server's, which won the write and is what the sheet shows. */
    private val server = VCard.create("uid-ada", "Ada Lovelace")
        .set("EMAIL", "ada@new.test")
        .write()

    private fun conflicted() =
        store.upsertContact(StoredContact(href, book, "\"e2\"", server, conflict = mine))

    private fun tel(): String = VCard.parse(store.contact(href)!!.vcard).first("TEL")?.value ?: "no number"

    private fun email(): String = VCard.parse(store.contact(href)!!.vcard).first("EMAIL")?.value ?: "no email"

    @Test
    fun `editing a conflicted card keeps the edit and closes the conflict`() {
        conflicted()

        o.editContact(href) { it.set("TEL", "+34 699 999 999") }

        assertEquals("+34 699 999 999", tel(), "the number she just typed")
        assertNull(store.contact(href)?.conflict, "and nothing left offering to put the old one back")
        assertTrue(store.contact(href)!!.dirty, "still going up on the next sync")
    }

    @Test
    fun `so pressing Use mine afterwards cannot take it back`() {
        conflicted()
        o.editContact(href) { it.set("TEL", "+34 699 999 999") }

        o.keepMine(href)

        assertEquals("+34 699 999 999", tel())
    }

    @Test
    fun `renaming counts as editing, and so does the how-often setting`() {
        conflicted()
        o.editContact(href) { it.rename("Ada Byron") }
        assertNull(store.contact(href)?.conflict)

        conflicted()
        o.editContact(href) { it.set("X-ALLO-CADENCE", "90") }
        assertNull(store.contact(href)?.conflict)
    }

    @Test
    fun `and so does what the importer writes into an existing card`() {
        // Import a few hundred people, one of them in conflict: a later
        // "Use mine" used to take back what was written into that card.
        conflicted()

        o.editContact(href) { it.set("TEL", "+34 611 000 000") }
        o.keepMine(href)

        assertEquals("+34 611 000 000", tel())
    }

    @Test
    fun `choosing without editing still works, both ways`() {
        conflicted()
        o.keepMine(href)
        assertEquals("+34 600 111 222", tel(), "her version goes back")
        assertEquals("ada@old.test", email())
        assertTrue(store.contact(href)!!.dirty, "and is sent over the server's")

        conflicted()
        o.keepServer(href)
        assertEquals("ada@new.test", email(), "the server's stays")
        assertNull(store.contact(href)?.conflict)
        assertFalse(store.contact(href)!!.dirty, "with nothing to send")
    }

    @Test
    fun `editing a card with no conflict is unchanged`() {
        store.upsertContact(StoredContact(href, book, "\"e2\"", server))

        o.editContact(href) { it.set("TEL", "+34 699 999 999") }

        assertEquals("+34 699 999 999", tel())
        assertNull(store.contact(href)?.conflict)
        assertTrue(store.contact(href)!!.dirty)
    }
}
