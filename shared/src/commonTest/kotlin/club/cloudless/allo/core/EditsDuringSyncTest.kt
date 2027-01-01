package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What somebody changes while a request is out is newer than its answer.
 *
 * Each fake below runs the change after the server has taken the request and
 * before the phone hears back, through the same calls the screens make.
 */
class CardsChangedDuringSyncTest {
    private val book = "/carddav/ana/contacts/"
    private val href = book + "a.vcf"
    private val store = MemoryContacts()
    private val server = FakeDav()
    private var duringPut: (() -> Unit)? = null
    private var duringGet: (() -> Unit)? = null
    private val dav = object : DavRemote by server {
        override suspend fun put(href: String, vcard: String, ifMatch: String?, create: Boolean): String? =
            server.put(href, vcard, ifMatch, create).also { duringPut?.also { duringPut = null }?.invoke() }

        override suspend fun multiget(book: String, hrefs: List<String>): List<DavCard> =
            server.multiget(book, hrefs).also { duringGet?.also { duringGet = null }?.invoke() }
    }
    private val sync = ContactSync(dav, store)
    private val contacts = Contacts(store) { "new" }

    private fun phone(number: String) = contacts.edit(href) { it.set("TEL", number) }
    private fun phones(vcard: String) = VCard.parse(vcard).phones

    private fun synced() {
        server.serverPut(href, VCard.create("a", "Ana").write())
        runSync { sync.sync(book) }
    }

    @Test
    fun `an edit made while the card is being sent is sent next`() {
        synced()
        phone("111")
        duringPut = { phone("222") }

        runSync { sync.sync(book) }
        assertTrue(store.contact(href)!!.dirty, "still to be sent")
        runSync { sync.sync(book) }

        assertEquals(listOf("222"), phones(store.contact(href)!!.vcard))
        assertEquals(listOf("222"), phones(server.cards.getValue(href).vcard))
        assertNull(store.contact(href)!!.conflict, "nobody else touched it")
    }

    @Test
    fun `an edit made while a new card is being sent does not send it as new again`() {
        val made = contacts.create(book, "Eva")
        duringPut = { contacts.edit(made.href) { it.set("TEL", "222") } }

        repeat(2) { runSync { sync.sync(book) } }

        assertEquals(1, server.cards.size)
        assertEquals(listOf("222"), phones(server.cards.getValue(made.href).vcard))
    }

    @Test
    fun `a card deleted while it is being sent stays deleted`() {
        synced()
        phone("111")
        duringPut = { contacts.delete(href) }

        repeat(2) { runSync { sync.sync(book) } }

        assertNull(store.contact(href))
        assertTrue(server.cards.isEmpty())
    }

    @Test
    fun `an edit made while the server's card is being read is not overwritten`() {
        synced()
        server.serverPut(href, VCard.create("a", "Ana B").write())
        duringGet = { phone("333") }

        repeat(2) { runSync { sync.sync(book) } }

        val conflict = assertNotNull(store.contact(href)!!.conflict, "both sides changed, so somebody picks")
        assertEquals(listOf("333"), phones(conflict))
    }
}

class RowsChangedDuringSyncTest {
    private val store = MemoryStore()
    private val server = FakePrm()
    private var ids = 0
    private var clock = 1_000L
    private val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
    private var during: (() -> Unit)? = null
    private val remote = object : PrmRemote by server {
        override suspend fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj) =
            server.create(kind, book, contact, input).also { during?.also { during = null }?.invoke() }

        override suspend fun update(kind: Kind, id: String, input: JsonValue.Obj) =
            server.update(kind, id, input).also { during?.also { during = null }?.invoke() }
    }
    private val sync = PrmSync(remote, store, { "R${++ids}" }, { clock++ })

    private fun note(text: String) = crm.create(Kind.NOTE, "b1", "u1", jsonObj("body" to text))
    private fun onServer() = server.rows.values.map { it.data.string("body") }

    @Test
    fun `an edit made while a new note is being sent arrives and does not make a second note`() {
        val made = note("one")
        during = { crm.update(made.localId, jsonObj("body" to "two")) }

        repeat(2) { runSync { sync.sync("b1") } }

        assertEquals("two", store.item(made.localId)!!.data.string("body"))
        assertEquals(listOf<String?>("two"), onServer())
        assertTrue(store.ops.isEmpty())
    }

    @Test
    fun `an edit made while an earlier edit is being sent arrives`() {
        val made = note("one")
        runSync { sync.sync("b1") }
        crm.update(made.localId, jsonObj("body" to "two"))
        during = { crm.update(made.localId, jsonObj("body" to "three")) }

        repeat(2) { runSync { sync.sync("b1") } }

        assertEquals("three", store.item(made.localId)!!.data.string("body"))
        assertEquals(listOf<String?>("three"), onServer())
    }

    @Test
    fun `a note deleted while it is being sent for the first time does not come back`() {
        val made = note("one")
        during = { crm.delete(made.localId) }

        repeat(2) { runSync { sync.sync("b1") } }

        assertTrue(store.items.isEmpty())
        assertTrue(server.rows.isEmpty())
    }
}

class FilesChangedDuringSyncTest {
    private val server = FakeFiles()
    private val store = MemoryStore()
    private var ids = 0
    private var clock = 1_000L
    private val base = "/remote.php/dav/files/ana/"
    private val book = "/carddav/ana/contacts/"
    private val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
    private val sync = FileSync(server, store, base) { clock++ }

    private fun textOnServer(localId: String): String? {
        val path = base + FileLayout.bookDir(book) + "/" + FileLayout.path(store.item(localId)!!)
        return Json.parseObject(server.body(path)!!).string("body")
    }

    private fun editWhileWriting(localId: String, text: String) {
        server.onWrite = { server.onWrite = null; crm.update(localId, jsonObj("body" to text)) }
    }

    @Test
    fun `an edit made while a new note is being written is written next`() {
        val made = crm.create(Kind.NOTE, book, "ada", jsonObj("body" to "one"))
        editWhileWriting(made.localId, "two")

        repeat(2) { runSync { sync.sync(book) } }

        assertEquals("two", store.item(made.localId)!!.data.string("body"))
        assertEquals("two", textOnServer(made.localId))
    }

    @Test
    fun `an edit made while an earlier edit is being written is written next`() {
        val made = crm.create(Kind.NOTE, book, "ada", jsonObj("body" to "one"))
        runSync { sync.sync(book) }
        crm.update(made.localId, jsonObj("body" to "two"))
        editWhileWriting(made.localId, "three")

        repeat(2) { runSync { sync.sync(book) } }

        assertEquals("three", store.item(made.localId)!!.data.string("body"))
        assertEquals("three", textOnServer(made.localId))
    }
}
