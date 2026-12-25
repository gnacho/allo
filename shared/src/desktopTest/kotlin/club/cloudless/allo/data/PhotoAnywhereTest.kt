package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

/**
 * The photo on somebody's circle comes from whichever book has it (#336).
 *
 * The circles are drawn on screens about the phone as well as inside the
 * open book, so the lookup is by UID across books, the same as the name a
 * notification shows.
 */
class PhotoAnywhereTest {
    private val account = "/carddav/u/work/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(
        db,
        Secret(ConnectionCode.encode(connection)),
        HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
        allowHttp = true,
    )

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

    private fun card(book: String, uid: String, photo: String? = null, deleted: Boolean = false) {
        val c = VCard.create(uid, uid)
        if (photo != null) c.addProperty(VCard.Property(null, "PHOTO", listOf("ENCODING" to "b", "TYPE" to "JPEG"), photo))
        store.upsertContact(
            StoredContact("$book$uid.vcf", book, if (LocalBook.isLocal(book)) null else "\"e1\"", c.write(), deleted = deleted),
        )
    }

    @Test
    fun `the photo is found in the book that has it`() {
        card(LocalBook.ID, "ada")
        card(account, "ada", Base64.encode(jpeg))
        assertContentEquals(jpeg, o.photoAnywhere("ada"))
    }

    @Test
    fun `nobody with no photo has one`() {
        card(LocalBook.ID, "ada")
        assertNull(o.photoAnywhere("ada"))
        assertNull(o.photoAnywhere("nobody"))
    }

    @Test
    fun `a broken photo on one card does not hide the good one on the other`() {
        card(LocalBook.ID, "ada", "not*base64")
        card(account, "ada", Base64.encode(jpeg))
        assertContentEquals(jpeg, o.photoAnywhere("ada"))
    }

    @Test
    fun `a card on its way out shows no photo`() {
        card(account, "ada", Base64.encode(jpeg), deleted = true)
        assertNull(o.photoAnywhere("ada"))
    }
}
