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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Restoring a backup written while paired to a different account (#130).
 *
 * The bug this is about was not a lost row: everything was written, and the
 * screen said how much. It went into the old account's book, which is in no
 * picker and which no screen reads, so the counts were a promise about people
 * nobody could go and look at - while the daily notification, which read the
 * table rather than the books, carried on announcing their birthdays.
 */
class RestoreFromAnotherAccountTest {
    private val theirs = "/carddav/u/theirs/"
    private val mine = "/carddav/u/mine/"

    private class Secret(private var value: String?) : SecretStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
        override fun clear() { value = null }
    }

    private class Phone(vararg books: String) {
        val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
        val store = SqlStore(db)
        val o = Ocrm(
            db,
            // A backup only ever carries the books the phone that wrote it
            // had: Ocrm.backup reads books(), so a file with a stranger's book
            // in it comes from a phone that was paired to it.
            Secret(books.takeIf { it.isNotEmpty() }?.let { ConnectionCode.encode(Connection("http://server.test", "ada", "t0ken", it.toList(), null)) }),
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            allowHttp = true,
        )
    }

    /** A phone paired to `theirs`, with one person, her birthday today and a task. */
    private fun theirBackup(name: String = "Ada Lovelace", uid: String = "uid-ada"): Backup.Content {
        val them = Phone(theirs)
        them.store.upsertContact(StoredContact("$theirs$uid.vcf", theirs, "\"etag-from-their-server\"", VCard.create(uid, name).write()))
        them.o.selectBook(theirs)
        val today = them.o.today()
        them.o.add(Kind.DATE, uid, jsonObj("label" to "Cumple", "kind" to "birthday", "month" to today.month.toLong(), "day" to today.day.toLong()))
        them.o.add(Kind.TASK, uid, jsonObj("title" to "Algo pendiente"))
        // As if their phone had synced: the file carries server ids and etags
        // from an account this phone is not talking to, which is the half of
        // the bookkeeping a restore must not keep.
        them.o.allItemsEverywhere().forEach {
            them.store.upsertItem(it.copy(remoteId = "theirs/${it.kind.wire}-${it.localId}.json", etag = "\"etag-from-their-server\""))
        }
        return Backup.read(Backup.write(them.o.backup()))!!
    }

    @Test
    fun `the people in it can be seen`() {
        val me = Phone(mine)

        me.o.restore(theirBackup())

        assertEquals(listOf("Ada Lovelace"), me.o.contactListEverywhere("").map { it.name })
        assertEquals(listOf("Ada Lovelace"), me.o.peopleEverywhere().map { it.name })
        assertEquals(1, me.o.itemsOfKindEverywhere(Kind.DATE).size, "her birthday is on a screen")
        assertEquals(1, me.o.itemsOfKindEverywhere(Kind.TASK).size, "and so is the task")
    }

    @Test
    fun `they land in the phone's own book, which is the one always on offer`() {
        val me = Phone(mine)

        me.o.restore(theirBackup())

        assertEquals(listOf(LocalBook.ID), me.store.contacts(LocalBook.ID).map { it.book })
        assertEquals(emptyList(), me.store.contacts(theirs), "nothing left in the book that is not ours")
        assertTrue(LocalBook.ID in me.o.visibleBooks(), "and the picker offers it: ${me.o.visibleBooks()}")
    }

    @Test
    fun `the restore says where they went`() {
        val me = Phone(mine)

        val plan = me.o.restore(theirBackup())

        assertEquals(1, plan.contacts.size)
        assertEquals(1, plan.movedHere, "one person moved, and the screen has to say so")
    }

    @Test
    fun `a backup of this phone's own account says nothing of the sort`() {
        // The ordinary restore: same account, same book, nothing moved and no
        // sentence about it.
        val mineToo = Phone(mine)
        mineToo.store.upsertContact(StoredContact("${mine}ada.vcf", mine, "\"e\"", VCard.create("uid-ada", "Ada Lovelace").write()))
        mineToo.o.selectBook(mine)
        mineToo.o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "Una nota"))
        val file = Backup.read(Backup.write(mineToo.o.backup()))!!

        val me = Phone(mine)
        val plan = me.o.restore(file)

        assertEquals(0, plan.movedHere)
        assertEquals(listOf(mine), me.store.contacts(mine).map { it.book }, "left where the file filed them")
        assertEquals(
            listOf(mine),
            me.o.allItemsEverywhere().map { it.book }.distinct(),
            "and so are their rows: a restore of one's own account moves nothing",
        )
    }

    @Test
    fun `the other account's bookkeeping does not come with them`() {
        // An etag and a server id from a server this phone is not talking to
        // would have the first sync ask about paths that are not ours.
        val me = Phone(mine)

        me.o.restore(theirBackup())

        val card = me.store.contacts(LocalBook.ID).single()
        assertNull(card.etag, "no etag from their server")
        assertTrue(card.href.startsWith(LocalBook.ID), "keyed like every local card: ${card.href}")
        assertTrue(me.o.allItemsEverywhere().all { it.remoteId == null }, "no server ids either")
    }

    @Test
    fun `nothing is queued to be sent to anybody`() {
        val me = Phone(mine)

        me.o.restore(theirBackup())

        assertEquals(emptyList(), me.store.pendingOps(), "uploads addressed to their server are not ours to send")
    }

    @Test
    fun `somebody already here under their own name is kept, not added twice`() {
        // The move happens before the plan for this reason: matching is on
        // href, and a card rehomed afterwards would arrive as a second Ada.
        val me = Phone(mine)
        me.o.useWithoutAccount()
        me.store.upsertContact(StoredContact("${LocalBook.ID}uid-ada.vcf", LocalBook.ID, null, VCard.create("uid-ada", "Ada Lovelace").write(), dirty = true, isNew = true))

        val plan = me.o.restore(theirBackup())

        assertEquals(emptyList(), plan.contacts, "she was already here")
        assertEquals(1, plan.contactsKept)
        assertEquals(1, me.o.contactListEverywhere("").size, "and there is still one of her")
    }

    @Test
    fun `the notification and the screens now agree`() {
        // The two halves of the bug, together: what is announced is what can
        // be opened.
        val me = Phone(mine)

        me.o.restore(theirBackup())

        assertEquals(listOf("Cumple"), me.o.dueToday().map { it.label })
        assertEquals(
            me.o.dueToday().isNotEmpty(),
            me.o.itemsOfKindEverywhere(Kind.DATE).isNotEmpty(),
            "a notification about a row no screen holds is the bug this fixes",
        )
        assertNotNull(me.o.contact(me.store.contacts(LocalBook.ID).single().href), "and her card opens")
    }

    @Test
    fun `a dead book left by anything else is announced, because it can be opened`() {
        // The rule this guards has not changed - what is announced is what can
        // be opened - but which way it points did, and it was measured rather
        // than assumed.
        //
        // It read the other way until #226: rows under a book outside
        // `books()` were announced by nothing, because no screen held them
        // either. #219 widened the screens, so with this same phone and this
        // same row:
        //
        //     contactListEverywhere  = [Zoe Keeper]
        //     itemsOfKindEverywhere  = [her birthday]
        //     personAnywhere(uid-zoe)= true
        //     dueToday               = []          <- before #226
        //
        // Which is the same disagreement #172 was about, pointing the other
        // way: a row every screen holds and the notification does not mention.
        // So the invariant is asserted here, rather than one of its two
        // answers.
        val me = Phone(mine)
        me.store.upsertContact(StoredContact("${theirs}zoe.vcf", theirs, null, VCard.create("uid-zoe", "Zoe Keeper").write()))
        me.o.selectBook(theirs)
        val today = me.o.today()
        me.o.add(Kind.DATE, "uid-zoe", jsonObj("label" to "Cumple", "kind" to "birthday", "month" to today.month.toLong(), "day" to today.day.toLong()))

        assertEquals(listOf("Cumple"), me.o.dueToday().map { it.label }, "her birthday is today and her sheet opens")
        assertEquals(
            me.o.dueToday().isNotEmpty(),
            me.o.itemsOfKindEverywhere(Kind.DATE).isNotEmpty(),
            "announced and openable are the same set, whichever way round they are",
        )
        assertNotNull(me.o.personAnywhere("uid-zoe"), "and the person the notification names is reachable")
    }

    @Test
    fun `a file holding both books moves only the half that has nowhere to go`() {
        // The ordinary shape of a backup: a phone with an account also has its
        // own book, so most files are mixed. The phone's own book exists on
        // every phone, so those rows are already home - and moving them too
        // would be rewriting keys and dropping etags for no reason.
        val them = Phone(theirs)
        them.o.selectBook(LocalBook.ID)
        them.o.newContact("Marta Offline")
        val marta = them.o.contactList().single()
        them.o.add(Kind.NOTE, marta.uid, jsonObj("title" to "Escrita en el telefono"))
        them.store.upsertContact(StoredContact("${theirs}ada.vcf", theirs, "\"e\"", VCard.create("uid-ada", "Ada Lovelace").write()))
        them.o.selectBook(theirs)
        them.o.add(Kind.NOTE, "uid-ada", jsonObj("title" to "Escrita en la cuenta"))
        val file = Backup.read(Backup.write(them.o.backup()))!!

        val me = Phone(mine)
        val plan = me.o.restore(file)

        assertEquals(1, plan.movedHere, "only Ada had nowhere to go")
        assertEquals(
            listOf("Ada Lovelace", "Marta Offline"),
            me.o.contactListEverywhere("").map { it.name }.sorted(),
            "and both are on screen",
        )
        assertEquals(
            listOf(LocalBook.ID),
            me.o.allItemsEverywhere().map { it.book }.distinct(),
            "both notes readable, in the one book this phone always has",
        )
        assertEquals(
            marta.href,
            me.store.contacts(LocalBook.ID).single { VCard.parse(it.vcard).formattedName == "Marta Offline" }.href,
            "the one that was already home kept its key",
        )
    }

    @Test
    fun `rows that do have a home keep it, and keep their place on the server`() {
        // A file that holds this phone's own account and a book it does not
        // have - somebody who changed account and backed up afterwards. The
        // half that belongs here must come back as it was: moving it would
        // rewrite its book and drop the server id, which is how a row that the
        // server already has becomes a second copy on the next sync.
        val them = Phone(mine, theirs)
        them.store.upsertContact(StoredContact("${mine}bea.vcf", mine, "\"e\"", VCard.create("uid-bea", "Bea Mine").write()))
        them.o.selectBook(mine)
        them.o.add(Kind.NOTE, "uid-bea", jsonObj("title" to "De mi cuenta"))
        them.o.allItemsEverywhere().forEach { them.store.upsertItem(it.copy(remoteId = "mine/note-${it.localId}.json", etag = "\"e9\"")) }
        them.store.upsertContact(StoredContact("${theirs}ada.vcf", theirs, "\"e\"", VCard.create("uid-ada", "Ada Lovelace").write()))
        val file = Backup.read(Backup.write(them.o.backup()))!!

        val me = Phone(mine)
        me.o.restore(file)

        val bea = me.o.allItemsEverywhere().single { it.data.string("title") == "De mi cuenta" }
        assertEquals(mine, bea.book, "it belongs to this phone's account and stays there")
        assertEquals("mine/note-${bea.localId}.json", bea.remoteId, "and the server still knows it by this")
    }

    @Test
    fun `a file with nothing to move is handed back untouched`() {
        val content = theirBackup()

        val same = Backup.ontoThisPhone(content, setOf(theirs, LocalBook.ID))

        assertEquals(0, same.people)
        assertEquals(content, same.content)
    }
}
