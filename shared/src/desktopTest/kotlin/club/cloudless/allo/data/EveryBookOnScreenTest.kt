package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Feed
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
 * What the screens that answer "what do I have to do" can see (#127).
 *
 * `dueToday()` has always read every book, and says why in its own comment.
 * The home screen and the upcoming list read one. Measured before the fix,
 * real SQLite, a task due yesterday on somebody in the account with the phone
 * sitting on its own book:
 *
 * ```
 * notification dueToday = [Mandarle el libro]   ← the phone buzzes
 * home screen           = []
 * upcoming screen       = []
 * ```
 *
 * And the sheet the notification leads to opened with her name and none of her
 * rows: `contact(href)` reads by href and so loads from any book, while
 * `itemsOf(uid)` reads the open one.
 */
class EveryBookOnScreenTest {
    private val account = "/carddav/u/work/"
    private val connection = Connection("http://server.test", "ada", "t0ken", listOf(account), null)

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)
    private val o = Ocrm(db, Secret(ConnectionCode.encode(connection)), HttpClient(MockEngine { respond("", HttpStatusCode.OK) }), allowHttp = true)

    private val hersHref = account + "ada.vcf"

    private fun card(book: String, uid: String, name: String, href: String = "$book$uid.vcf", birthday: String? = null) {
        val c = VCard.create(uid, name)
        if (birthday != null) c.set("BDAY", birthday)
        store.upsertContact(StoredContact(href, book, if (LocalBook.isLocal(book)) null else "\"e1\"", c.write()))
    }

    /** The measured situation: phone on its own book, her work overdue. */
    private fun overdueInTheAccount(): Long {
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        card(account, "uid-ada", "Ada Lovelace", href = hersHref)
        o.selectBook(account)
        val yesterday = o.nowSeconds() - 86_400
        o.add(Kind.TASK, "uid-ada", jsonObj("title" to "Mandarle el libro", "due_at" to yesterday))
        o.add(Kind.NOTE, "uid-ada", jsonObj("body" to "Hablamos del articulo"))
        o.selectBook(LocalBook.ID)
        return yesterday
    }

    @Test
    fun `the home screen sees what the notification announced`() {
        overdueInTheAccount()

        val announced = o.dueToday().map { it.localId }
        assertTrue(announced.isNotEmpty(), "nothing was announced, so the test proves nothing")

        val onScreen = o.allItemsEverywhere().map { it.localId }
        for (id in announced) assertTrue(id in onScreen, "announced and then not shown: $id")
    }

    @Test
    fun `what is coming is read from every book`() {
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        card(account, "uid-ada", "Ada Lovelace", href = hersHref)
        o.selectBook(account)
        val today = o.today()
        o.add(Kind.DATE, "uid-ada", jsonObj("kind" to "birthday", "month" to today.month.toLong(), "day" to today.day.toLong()))
        o.selectBook(LocalBook.ID)

        val items = Feed.UPCOMING_KINDS.flatMap { o.itemsOfKindEverywhere(it) }

        assertEquals(1, items.size, "her date is in the account and the phone is on its own book")
        assertTrue(Feed.reminders(items, o.peopleEverywhere(), today).isNotEmpty())
    }

    @Test
    fun `opening her sheet opens her book`() {
        overdueInTheAccount()

        o.showBookOf(hersHref)

        assertEquals(account, o.book.value)
        assertEquals(listOf(Kind.NOTE, Kind.TASK).sortedBy { it.wire }, o.itemsOf("uid-ada").map { it.kind }.sortedBy { it.wire })
    }

    @Test
    fun `her book is remembered, so coming back lands where she is`() {
        // Not a preference set behind somebody's back: it is the same choice
        // #119 writes down, and a sheet opened from a notification is where the
        // app was last asked to be.
        overdueInTheAccount()

        o.showBookOf(hersHref)

        assertEquals(account, store.lastOpenedBook())
    }

    @Test
    fun `looking at somebody in the open book moves nothing`() {
        overdueInTheAccount()
        val marta = o.contactList().single { it.name == "Marta Offline" }

        o.showBookOf(marta.href)

        assertEquals(LocalBook.ID, o.book.value)
    }

    @Test
    fun `a row about somebody in another book is not an orphan`() {
        // With one book's UIDs it was: hidden from every screen by
        // `Orphans.owned` and offered for deletion by `orphans()`, while the
        // person it belongs to sat in the next book along.
        o.useWithoutAccount()
        val marta = o.newContact("Marta Offline")
        val martaUid = VCard.parse(marta.vcard).uid!!
        card(account, "uid-ada", "Ada Lovelace", href = hersHref)
        o.selectBook(account)
        o.add(Kind.NOTE, martaUid, jsonObj("body" to "Written from the account about somebody in the phone's book"))

        assertEquals(1, o.orphans().size, "this is what it used to offer to delete")
        assertEquals(emptyList<String>(), o.orphansEverywhere().map { it.localId })
        assertTrue(o.allItemsEverywhere().any { it.contact == martaUid }, "and it was hidden from every screen")
    }

    @Test
    fun `what the review offers is what removing takes`() {
        // #150: the notice counts every book and the removal read the open
        // one, so one tap tidied part of what it had just listed.
        o.useWithoutAccount()
        val marta = o.newContact("Marta Offline")
        card(account, "uid-ada", "Ada Lovelace", href = hersHref)
        o.selectBook(account)
        o.add(Kind.NOTE, "uid-nobody", jsonObj("body" to "en la cuenta"))
        o.selectBook(LocalBook.ID)
        o.add(Kind.NOTE, "uid-nadie", jsonObj("body" to "en el libro del movil"))
        // Her card stays, or an address book with nobody in it is refused
        // outright and there is no orphan to find at all.
        assertTrue(o.contactList().any { it.href == marta.href })

        assertEquals(
            listOf("en el libro del movil", "en la cuenta"),
            o.orphansEverywhere().mapNotNull { it.data.string("body") }.sorted(),
            "what the notice counts",
        )

        o.removeOrphans()

        assertEquals(0, o.orphansEverywhere().size, "and the notice does not come back")
        assertEquals(
            emptyList<String>(),
            o.books().flatMap { store.items(it) }.mapNotNull { it.data.string("body") },
            "from the database, not just from the list",
        )
    }

    @Test
    fun `a row whose person really is gone is still an orphan`() {
        overdueInTheAccount()
        o.selectBook(account)
        o.deleteContact(hersHref)
        card(account, "uid-ada", "Ada Lovelace", href = account + "readded.vcf")
        o.selectBook(LocalBook.ID)

        // Her card was deleted with her rows, so make one that points nowhere.
        o.selectBook(account)
        o.add(Kind.NOTE, "uid-nobody", jsonObj("body" to "about somebody who is not here"))
        o.selectBook(LocalBook.ID)

        assertEquals(
            listOf("about somebody who is not here"),
            o.orphansEverywhere().map { it.data.string("body") },
        )
        assertTrue(o.allItemsEverywhere().none { it.contact == "uid-nobody" }, "an orphan still reaches no screen")
    }

    @Test
    fun `somebody in two books is one person, not two`() {
        // Two entries announce one birthday twice and count one person as two.
        o.useWithoutAccount()
        card(LocalBook.ID, "uid-ada", "Ada Lovelace", href = LocalBook.ID + "mine.vcf", birthday = "1815-12-10")
        card(account, "uid-ada", "Ada Lovelace", href = hersHref, birthday = "1815-12-10")

        assertEquals(1, o.peopleEverywhere().count { it.uid == "uid-ada" })
    }

    @Test
    fun `starred and recently seen people come from every book, the open copy first`() {
        o.useWithoutAccount()
        card(LocalBook.ID, "uid-ada", "Ada Lovelace", href = LocalBook.ID + "mine.vcf")
        card(account, "uid-ada", "Ada Lovelace", href = hersHref)
        o.setFavorite(LocalBook.ID + "mine.vcf", true)
        o.setFavorite(hersHref, true)
        o.viewed(hersHref)
        o.viewed(LocalBook.ID + "mine.vcf")

        assertEquals(listOf(LocalBook.ID + "mine.vcf"), o.favoritesEverywhere().map { it.href })
        assertEquals(listOf(LocalBook.ID + "mine.vcf"), o.recentsEverywhere().map { it.href })

        o.selectBook(account)
        assertEquals(listOf(hersHref), o.favoritesEverywhere().map { it.href }, "the copy in the open book")
    }

    @Test
    fun `a phone with no account reads exactly what it read before`() {
        o.useWithoutAccount()
        o.newContact("Marta Offline")
        val marta = o.contactList().single()
        o.add(Kind.TASK, marta.uid, jsonObj("title" to "Comprar pan", "due_at" to o.nowSeconds() - 86_400))

        assertEquals(o.allItems().map { it.localId }, o.allItemsEverywhere().map { it.localId })
        assertEquals(o.orphans(), o.orphansEverywhere())
        assertEquals(o.favorites(), o.favoritesEverywhere())
    }
}
