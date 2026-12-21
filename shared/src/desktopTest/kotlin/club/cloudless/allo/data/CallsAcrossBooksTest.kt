package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Calls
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Recognising a call on a phone with more than one address book (#123).
 *
 * A ringing phone has no open book. Measured before the fix, real SQLite, two
 * books and one card carrying a number, with the phone's own book open:
 *
 * ```
 * cardsForCalls         = []
 * match(+34600111222)   = null
 * itemsOf(uid-ada)      = 0
 * nameAnywhere(uid-ada) = 'Ada Lovelace'   ← the same app, the same file
 * ```
 */
class CallsAcrossBooksTest {
    private val account = "/carddav/u/work/"
    private val other = "/carddav/u/shared/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account, other), null)
    private val number = "+34600111222"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(db, Secret(ConnectionCode.encode(connection)), HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), allowHttp = true)

    private fun card(book: String, uid: String, name: String, tel: String? = null, href: String = "$book$uid.vcf") {
        val c = VCard.create(uid, name)
        if (tel != null) c.set("TEL", tel)
        store.upsertContact(StoredContact(href, book, if (LocalBook.isLocal(book)) null else "\"e1\"", c.write()))
    }

    /** The measured situation: own book open, the caller in the account. */
    private fun callerInTheAccount() {
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        card(account, "uid-ada", "Ada Lovelace", tel = number)
        o.selectBook(account)
        o.add(Kind.ACTIVITY, "uid-ada", jsonObj("summary" to "Hablamos el martes"))
        o.selectBook(LocalBook.ID)
    }

    @Test
    fun `a call from another book is recognised`() {
        callerInTheAccount()

        assertEquals("uid-ada", Calls.match(number, o.cardsForCalls()))
    }

    @Test
    fun `what is known about the caller comes from every book`() {
        // Even with the match fixed, three scoped answers would have left the
        // brief empty, and an empty brief is not shown at all.
        callerInTheAccount()

        val known = assertNotNull(o.knownAnywhere("uid-ada"))

        assertEquals("Ada Lovelace", known.person.name)
        assertEquals(listOf("Hablamos el martes"), known.items.mapNotNull { it.data.string("summary") })
        assertTrue(o.itemsOf("uid-ada").isEmpty(), "their sheet is still a sheet inside a book")
    }

    @Test
    fun `the name the app can already print and the person it can find agree`() {
        // The contradiction this issue is about: `nameAnywhere` answered
        // across books while everything else answered inside one, so the
        // notification could have named somebody the app had just decided it
        // did not know.
        callerInTheAccount()

        assertEquals(o.nameAnywhere("uid-ada"), o.personAnywhere("uid-ada")?.name)
    }

    @Test
    fun `a recorded call is filed in the caller's book`() {
        callerInTheAccount()
        val who = assertNotNull(o.personAnywhere("uid-ada"))

        o.addAbout(who, Kind.ACTIVITY, jsonObj("summary" to "Llamada entrante"), openTheirBook = false)

        assertEquals(
            listOf("Hablamos el martes", "Llamada entrante"),
            o.itemsOfAnywhere("uid-ada").mapNotNull { it.data.string("summary") }.sorted(),
        )
        assertEquals(listOf(account, account), o.itemsOfAnywhere("uid-ada").map { it.book }, "a row in another book would be an orphan")
    }

    @Test
    fun `recording a call does not move the app to another book`() {
        // A receiver runs with nobody watching. Moving the app because a phone
        // rang is a change found later with no idea what caused it - and it
        // would be remembered, since #119.
        callerInTheAccount()
        val who = assertNotNull(o.personAnywhere("uid-ada"))

        o.addAbout(who, Kind.ACTIVITY, jsonObj("summary" to "Llamada entrante"), openTheirBook = false)

        assertEquals(LocalBook.ID, o.book.value)
        assertEquals(LocalBook.ID, store.lastOpenedBook(), "nor is it written down as a choice")
    }

    @Test
    fun `filing from a screen does open their book, as before`() {
        // The default is unchanged: #121 navigates to the person afterwards.
        callerInTheAccount()
        val who = assertNotNull(o.personAnywhere("uid-ada"))

        o.addAbout(who, Kind.ACTIVITY, jsonObj("summary" to "Desde la pantalla"))

        assertEquals(account, o.book.value)
    }

    @Test
    fun `an unknown number is still unknown`() {
        // Widening the search must not turn "nobody" into somebody.
        callerInTheAccount()

        assertNull(Calls.match("+34999000111", o.cardsForCalls()))
        assertNull(o.knownAnywhere("uid-nobody"))
    }

    @Test
    fun `somebody in two books is one card, the open one`() {
        o.useWithoutAccount()
        card(LocalBook.ID, "uid-ada", "Ada Lovelace", tel = number, href = LocalBook.ID + "mine.vcf")
        card(account, "uid-ada", "Ada Lovelace", tel = number, href = account + "theirs.vcf")

        assertEquals(1, o.cardsForCalls().count { it.uid == "uid-ada" }, "two cards with one number is a match answered twice")
        assertEquals(LocalBook.ID, o.personAnywhere("uid-ada")?.book)
    }

    @Test
    fun `a deleted card does not take calls`() {
        callerInTheAccount()
        o.selectBook(account)
        o.deleteContact(account + "uid-ada.vcf")
        o.selectBook(LocalBook.ID)

        assertNull(Calls.match(number, o.cardsForCalls()))
        assertNull(o.personAnywhere("uid-ada"))
    }

    @Test
    fun `a phone with no account behaves exactly as it did`() {
        o.useWithoutAccount()
        card(LocalBook.ID, "uid-marta", "Marta Offline", tel = number)

        assertEquals("uid-marta", Calls.match(number, o.cardsForCalls()))
        assertEquals(LocalBook.ID, o.personAnywhere("uid-marta")?.book)
    }
}
