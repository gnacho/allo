package club.cloudless.allo.core

import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A backup is read by whatever version is installed on the day the phone was
 * lost, onto a phone that is not the one it came from. Both of those are the
 * reason these tests exist: the round trip is the easy half, and the rules
 * about what a restore may and may not do are the half that matters.
 */
class BackupTest {
    private fun card(uid: String, name: String = "Ana Ruiz") =
        "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:$uid\r\nFN:$name\r\nTEL:+34600123456\r\nEND:VCARD\r\n"

    private fun stored(href: String, uid: String, dirty: Boolean = false, favorite: Boolean = false) =
        StoredContact(href = href, book = "local:default/", etag = "\"e1\"", vcard = card(uid), dirty = dirty, favorite = favorite)

    // The server's name for the row is derived from this phone's rather than
    // shared by every row: `UNIQUE INDEX item_remote ON item(kind, remote_id)`
    // means two rows cannot hold the same one, and a fixture that gave them all
    // `"7"` was a database state the app cannot be in. Harmless until the
    // restore started matching on it (#296), when it turned three unrelated
    // rows into one.
    private fun row(id: String, uid: String?, at: Long, summary: String = "Una charla") =
        Item(id, "r-$id", Kind.ACTIVITY, "local:default/", uid, jsonObj("summary" to summary, "happened_at" to at), at)

    private fun content(
        contacts: List<StoredContact> = emptyList(),
        items: List<Item> = emptyList(),
        pending: List<PendingOp> = emptyList(),
    ) = Backup.Content(1_700_000_000, contacts, items, pending)

    @Test
    fun `a row the server named is one row, whatever this phone called it`() {
        // The phone a backup is restored onto has synced, so every row the
        // server sent was given a fresh `local_id` here - the file's name for
        // it is a name this database has never held. Measured before the fix,
        // on a device: the row here said `LO QUE ESCRIBI HOY`, the file's
        // older version said `Incoming call`, and the restore deleted the
        // first and put the second in its place, counted as added (#296).
        val fromServer = row("local-NEW", "ana-1", 500, "lo que escribi hoy").copy(remoteId = "7")
        val fromFile = row("local-OLD", "ana-1", 100, "lo del fichero").copy(remoteId = "7")
        val plan = Backup.plan(content(items = listOf(fromFile)), listOf(stored("/b/ana.vcf", "ana-1")), listOf(fromServer))
        assertEquals(emptyList(), plan.items, "nothing to write: it is here, in a newer version")
        assertEquals(1, plan.itemsKept)
        assertEquals(0, plan.itemsOverwritten)
    }

    @Test
    fun `the file's newer version is written onto the row that is here`() {
        // The rule itself does not change - the newer version wins - but it
        // has to land on the row rather than next to it: `INSERT OR REPLACE`
        // against `UNIQUE(kind, remote_id)` deletes the one here, with its
        // etag, anything marked about a refusal, and any queued upload
        // pointing at that `local_id`.
        val here = row("local-NEW", "ana-1", 100, "lo viejo").copy(remoteId = "7")
        val file = row("local-OLD", "ana-1", 500, "lo nuevo del fichero").copy(remoteId = "7")
        val plan = Backup.plan(content(items = listOf(file)), listOf(stored("/b/ana.vcf", "ana-1")), listOf(here))
        assertEquals(1, plan.items.size)
        assertEquals("local-NEW", plan.items.single().localId, "the name this phone already gave it")
        assertEquals("lo nuevo del fichero", plan.items.single().data.string("summary"))
        assertEquals(1, plan.itemsOverwritten, "said as replaced rather than counted as added")
        assertEquals(0, plan.itemsKept)
    }

    @Test
    fun `the same id under another kind is another row`() {
        // The index is unique on the pair, so the match has to be too.
        val here = row("local-NEW", "ana-1", 100).copy(kind = Kind.NOTE, remoteId = "7")
        val file = row("local-OLD", "ana-1", 100).copy(remoteId = "7")
        val plan = Backup.plan(content(items = listOf(file)), listOf(stored("/b/ana.vcf", "ana-1")), listOf(here))
        assertEquals(1, plan.items.size, "an activity is not the note that shares its number")
        assertEquals("local-OLD", plan.items.single().localId)
        assertEquals(0, plan.itemsOverwritten)
    }

    @Test
    fun `a row the server has never seen is matched as it always was`() {
        // No `remote_id` on either side: there is nothing else to match on,
        // and two rows with none are two rows.
        val here = row("local-NEW", "ana-1", 100).copy(remoteId = null)
        val file = row("local-OLD", "ana-1", 100).copy(remoteId = null)
        val plan = Backup.plan(content(items = listOf(file)), listOf(stored("/b/ana.vcf", "ana-1")), listOf(here))
        assertEquals(1, plan.items.size)
        assertEquals(0, plan.itemsOverwritten)
    }

    @Test
    fun `a favourite survives the file`() {
        // It is a column on the phone and nothing else: not in the vCard, never
        // sent, so the backup is the only way it reaches another phone - and it
        // used not to be in the file at all (#212).
        val text = Backup.write(content(contacts = listOf(stored("/b/ana.vcf", "ana-1", favorite = true))))
        assertContains(text, "favorite")
        assertEquals(true, Backup.read(text)?.contacts?.single()?.favorite)
    }

    @Test
    fun `a file written before this reads as not marked`() {
        // Files already on people's drives have no such key, and absent has to
        // read as not marked rather than as nothing at all.
        val text = Backup.write(content(contacts = listOf(stored("/b/ana.vcf", "ana-1", favorite = true))))
        val withoutKey = Regex(",?\\s*\"favorite\"\\s*:\\s*(true|false)").replace(text, "")
        assertFalse(withoutKey.contains("favorite"), withoutKey)
        assertEquals(false, Backup.read(withoutKey)?.contacts?.single()?.favorite)
    }

    @Test
    fun `somebody already here gets the mark the file has`() {
        // Their card is not rewritten - that would put an older address back -
        // so the plan carries the mark on its own.
        val file = content(contacts = listOf(stored("/b/ana.vcf", "ana-1", favorite = true)))
        val here = listOf(stored("/b/ana.vcf", "ana-1"))
        val plan = Backup.plan(file, here, emptyList())
        assertEquals(listOf("/b/ana.vcf"), plan.markFavorite)
        // And not as a card to write: the live one stays.
        assertTrue(plan.contacts.isEmpty())
        assertEquals(1, plan.contactsKept)
    }

    @Test
    fun `the mark is matched by uid when the href has changed`() {
        // Moving the phone's own book into an account changes every href, and a
        // backup from before that move is exactly when this is needed.
        val file = content(contacts = listOf(stored("/local/ana.vcf", "ana-1", favorite = true)))
        val here = listOf(StoredContact("/carddav/u/work/ana.vcf", "/carddav/u/work/", "\"e9\"", card("ana-1")))
        assertEquals(listOf("/carddav/u/work/ana.vcf"), Backup.plan(file, here, emptyList()).markFavorite)
    }

    @Test
    fun `a file that does not mark somebody never unmarks them`() {
        // The restore's one rule: it adds and it does not take away. A backup
        // from last month must not undo a star added since.
        val file = content(contacts = listOf(stored("/b/ana.vcf", "ana-1")))
        val here = listOf(stored("/b/ana.vcf", "ana-1", favorite = true))
        val plan = Backup.plan(file, here, emptyList())
        assertTrue(plan.markFavorite.isEmpty())
        assertTrue(plan.contacts.isEmpty())
    }

    @Test
    fun `a tombstone's mark is not resurrected either`() {
        // A deleted card is not put back at all, so there is nobody to mark.
        val file = content(
            contacts = listOf(
                StoredContact("/b/ana.vcf", "local:default/", "\"e1\"", card("ana-1"), deleted = true, favorite = true),
            ),
        )
        val plan = Backup.plan(file, emptyList(), emptyList())
        assertTrue(plan.contacts.isEmpty())
        assertTrue(plan.markFavorite.isEmpty())
    }

    @Test
    fun `a whole file goes out and comes back the same`() {
        val c = content(
            contacts = listOf(stored("/b/ana.vcf", "ana-1", dirty = true)),
            items = listOf(row("L1", "ana-1", 100)),
            pending = listOf(PendingOp.Update(0, "L1", Kind.ACTIVITY, jsonObj("summary" to "editada"))),
        )
        val back = Backup.read(Backup.write(c))!!
        assertEquals(c.contacts, back.contacts)
        assertEquals(c.items, back.items)
        assertEquals(c.pending, back.pending)
        assertEquals(c.exportedAt, back.exportedAt)
    }

    @Test
    fun `the sync bookkeeping survives, because a restore has to put a phone back as it was`() {
        val c = content(contacts = listOf(StoredContact("/b/x.vcf", "local:default/", "\"etag-7\"", card("x-1"), dirty = true, isNew = true, deleted = false, conflict = card("x-1", "Antigua"))))
        val back = Backup.read(Backup.write(c))!!.contacts.single()
        assertEquals("\"etag-7\"", back.etag)
        assertTrue(back.dirty && back.isNew)
        assertEquals(card("x-1", "Antigua"), back.conflict)
        // The server id of a row is the same promise on the other table: without
        // it a restore re-uploads everything the server already has.
        assertEquals("r-L1", Backup.read(Backup.write(content(items = listOf(row("L1", "ana-1", 1)))))!!.items.single().remoteId)
    }

    @Test
    fun `a refusal survives the file, because a row the server would not take is the plainest thing not uploaded yet`() {
        // The row is here, the server does not hold what it says, and nothing
        // is queued to say so - a refused row has no op left (#138). Without
        // these four a restored phone held a row with a remote id, no op and no
        // refusal, which every screen reads as up to date: the count on the
        // sync screen went to zero and the way back an edit offers disappeared
        // with the backup (#248).
        val refused = row("L1", "ana-1", 100).copy(
            rejectedAt = 1_700_000_500,
            rejectedStatus = 400,
            rejectedReason = """{"message":"body: too long for this server"}""",
            rejectedInput = jsonObj("summary" to "lo que el servidor no acepto"),
        )
        val back = Backup.read(Backup.write(content(items = listOf(refused))))!!.items.single()
        assertEquals(refused, back)
        assertTrue(back.rejected)
        assertEquals(400, back.rejectedStatus)
        assertEquals(jsonObj("summary" to "lo que el servidor no acepto"), back.rejectedInput)
    }

    @Test
    fun `a file written before refusals were saved reads as a row nobody refused`() {
        val old = """{"allo":1,"exported_at":1700000000,"contacts":[],
            "items":[{"local_id":"L1","remote_id":"7","kind":"activity","book":"local:default/","contact":"ana-1","updated_at":1,"data":{"summary":"Una charla"}}],
            "pending":[]}"""
        val back = Backup.read(old)!!.items.single()
        assertFalse(back.rejected)
        assertNull(back.rejectedStatus)
        assertNull(back.rejectedReason)
        assertNull(back.rejectedInput)
    }

    @Test
    fun `a reason with no date is a row with no refusal, not half of one`() {
        // The date is what every screen tests, so the other three are read only
        // when it is there. Half a refusal would show a reason on a row the
        // app does not consider refused.
        val odd = """{"allo":1,"exported_at":1700000000,"contacts":[],
            "items":[{"local_id":"L1","kind":"activity","book":"local:default/","contact":"ana-1","updated_at":1,"data":{},
                "rejected_status":400,"rejected_reason":"{\"message\":\"no\"}","rejected_input":{"summary":"x"}}],
            "pending":[]}"""
        val back = Backup.read(odd)!!.items.single()
        assertFalse(back.rejected)
        assertNull(back.rejectedStatus)
        assertNull(back.rejectedReason)
        assertNull(back.rejectedInput)
    }

    @Test
    fun `a refused row is not offered to the server again by restoring it`() {
        // A refusal of the content will be refused again for ever (#138), so
        // putting the row back must not queue it. The restore only re-queues
        // what the file carries, and a refused row carries nothing.
        val refused = row("L1", "ana-1", 100).copy(remoteId = null, rejectedAt = 1_700_000_500, rejectedStatus = 400)
        val plan = Backup.plan(content(items = listOf(refused)), emptyList(), emptyList())
        assertEquals(refused, plan.items.single())
        assertTrue(plan.pending.isEmpty())
    }

    @Test
    fun `a file written before the id was text still restores`() {
        // A backup is a file somebody keeps, and the app that reads it is
        // whichever one they have installed when they need it - which may be a
        // year later and several versions on. Files written before #61 name a
        // row with `server_id`, as a JSON number; dropping them would mean the
        // restore quietly treating every synced row as never sent, and then
        // uploading a second copy of all of it.
        val old = """{"allo":1,"exported_at":1700000000,
            "contacts":[],
            "items":[{"local_id":"L1","server_id":7,"kind":"activity","book":"local:default/","contact":"ana-1","updated_at":1,"data":{"summary":"Una charla"}}],
            "pending":[{"op":"delete","local_id":"L3","kind":"reminder","book":"local:default/","server_id":42}]}"""
        val back = Backup.read(old)!!
        assertEquals("7", back.items.single().remoteId)
        assertEquals("42", (back.pending.single() as PendingOp.Delete).remoteId)
    }

    @Test
    fun `every kind of queued operation keeps what it needs to be sent`() {
        val ops = listOf(
            PendingOp.Create(3, "L1", Kind.NOTE, "local:default/", "ana-1", jsonObj("body" to "hola")),
            PendingOp.Update(4, "L2", Kind.TASK, jsonObj("title" to "llamar")),
            PendingOp.Delete(5, "L3", Kind.REMINDER, "42", "local:default/"),
            PendingOp.Dismiss(6, "L4", Kind.REMINDER),
        )
        val back = Backup.read(Backup.write(content(pending = ops)))!!.pending
        assertEquals(4, back.size)
        assertEquals(PendingOp.Create(0, "L1", Kind.NOTE, "local:default/", "ana-1", jsonObj("body" to "hola")), back[0])
        assertEquals(PendingOp.Update(0, "L2", Kind.TASK, jsonObj("title" to "llamar")), back[1])
        assertEquals("42", (back[2] as PendingOp.Delete).remoteId)
        assertTrue(back[3] is PendingOp.Dismiss)
        // The ids are not in the file: a queue restored onto a phone with a
        // queue of its own would collide with it.
        assertTrue(back.all { it.opId == 0L }, "$back")
        assertTrue("\"op_id\"" !in Backup.write(content(pending = ops)))
    }

    @Test
    fun `a file that is not ours is refused rather than half read`() {
        // A mis-tap in a file picker must not restore an arbitrary JSON file
        // that happens to have the right-looking keys.
        assertNull(Backup.read("""{"contacts":[],"items":[]}"""))
        assertNull(Backup.read(""))
        assertNull(Backup.read("not json at all"))
        assertNull(Backup.read("[]"))
        // Written by a version that knows something this one does not.
        assertNull(Backup.read("""{"allo":99,"contacts":[]}"""))
    }

    @Test
    fun `a row this version cannot read is dropped, and the rest of the file still restores`() {
        val text = """{"allo":1,"exported_at":1,
            "contacts":[{"href":"/b/a.vcf","vcard":"BEGIN:VCARD\r\nUID:a-1\r\nEND:VCARD\r\n"},{"book":"x"},{"href":"/b/b.vcf"}],
            "items":[{"local_id":"L1","kind":"note","updated_at":5},{"local_id":"L2","kind":"telepathy"},{"kind":"note"}],
            "pending":[{"op":"create","local_id":"L1","kind":"note"},{"op":"telepathy","local_id":"L9","kind":"note"},{"op":"delete","local_id":"L8","kind":"note"}]}"""
        val c = Backup.read(text)!!
        // A card with no href or no vcard is not a card; a row with no id or a
        // kind this version does not have could not be shown, let alone synced.
        assertEquals(listOf("/b/a.vcf"), c.contacts.map { it.href })
        assertEquals(listOf("L1"), c.items.map { it.localId })
        // The delete has no server id, so it could not be sent.
        assertEquals(listOf("L1"), c.pending.map { it.localId })
    }

    @Test
    fun `restoring onto a phone used since adds and keeps, and deletes nothing`() {
        val here = listOf(stored("/b/ana.vcf", "ana-1"))
        val mine = listOf(row("L1", "ana-1", 100), row("L-new", "ana-1", 500, "escrita después del backup"))
        val file = content(
            contacts = listOf(stored("/b/ana.vcf", "ana-1"), stored("/b/luis.vcf", "luis-2")),
            items = listOf(row("L1", "ana-1", 100), row("L2", "ana-1", 50)),
        )
        val plan = Backup.plan(file, here, mine)
        assertEquals(listOf("/b/luis.vcf"), plan.contacts.map { it.href })
        assertEquals(1, plan.contactsKept)
        assertEquals(listOf("L2"), plan.items.map { it.localId })
        assertEquals(1, plan.itemsKept)
        // Nothing in the plan can remove L-new, which is not in the file at
        // all: the weeks between the backup and the restore are not wiped.
        assertTrue(plan.items.none { it.localId == "L-new" })
    }

    @Test
    fun `restoring the same file twice changes nothing the second time`() {
        val file = content(contacts = listOf(stored("/b/ana.vcf", "ana-1")), items = listOf(row("L1", "ana-1", 100)))
        val after = Backup.plan(file, emptyList(), emptyList())
        val again = Backup.plan(file, after.contacts, after.items)
        assertTrue(again.contacts.isEmpty() && again.items.isEmpty(), "$again")
        assertEquals(1, again.contactsKept)
        assertEquals(1, again.itemsKept)
    }

    @Test
    fun `a newer row here wins, and a newer row in the file is written`() {
        val here = listOf(stored("/b/ana.vcf", "ana-1"))
        val edited = listOf(row("L1", "ana-1", 900, "editada en el móvil"))
        // The backup is older than what is here: it must not undo the edit.
        assertTrue(Backup.plan(content(items = listOf(row("L1", "ana-1", 100))), here, edited).items.isEmpty())
        // And the other way round, which is the whole point of a backup.
        assertEquals(1, Backup.plan(content(items = listOf(row("L1", "ana-1", 1000))), here, edited).items.size)
    }

    @Test
    fun `a card already here is left exactly as it is`() {
        // The address book is the live copy and syncs on its own, so the
        // backup's idea of somebody's phone number is older by definition.
        val here = listOf(StoredContact("/b/ana.vcf", "local:default/", "\"nuevo\"", card("ana-1", "Ana Ruiz Gómez")))
        val plan = Backup.plan(content(contacts = listOf(stored("/b/ana.vcf", "ana-1"))), here, emptyList())
        assertTrue(plan.contacts.isEmpty())
        assertEquals(1, plan.contactsKept)
    }

    @Test
    fun `a card the phone had deleted is not put back`() {
        // A tombstone is the record that somebody asked for a deletion, not a
        // card to restore. Put back on a phone that was never told, it asks
        // the server for that deletion all over again - see the test below for
        // what that costs.
        val file = content(
            contacts = listOf(
                stored("/b/ana.vcf", "ana-1"),
                stored("/b/bea.vcf", "bea-1").copy(deleted = true),
            ),
        )
        val plan = Backup.plan(file, emptyList(), emptyList())
        assertEquals(listOf("/b/ana.vcf"), plan.contacts.map { it.href })
        assertEquals(0, plan.contactsKept, "it is not kept either: it was not put anywhere")
    }

    @Test
    fun `restoring a backup does not delete a contact from the server`() {
        // The whole point of the rule above, measured end to end the way it
        // was measured as a bug: the server still had bea, and the restore
        // took her off it (#104).
        val dav = FakeDav()
        val book = "/carddav/ana/contacts/"
        val anaEtag = dav.serverPut(book + "ana.vcf", card("ana-1"))
        val beaEtag = dav.serverPut(book + "bea.vcf", card("bea-1", "Bea"))
        val file = Backup.Content(
            exportedAt = 1,
            contacts = listOf(
                StoredContact(book + "ana.vcf", book, anaEtag, card("ana-1")),
                StoredContact(book + "bea.vcf", book, beaEtag, card("bea-1", "Bea"), deleted = true),
            ),
            items = emptyList(),
            pending = emptyList(),
        )

        // A phone with nothing on it, which is the only phone this reaches:
        // one that has synced already has the card, so the href matches and
        // the tombstone is ignored.
        val store = MemoryContacts()
        Backup.plan(file, emptyList(), emptyList()).contacts.forEach { store.upsertContact(it) }
        val report = runSync { ContactSync(dav, store).sync(book) }

        assertTrue(dav.cards.containsKey(book + "bea.vcf"), "the restore deleted her from the server")
        assertEquals(0, report.sent, "a restore sends nothing: it has nothing to say")
    }

    @Test
    fun `a card deleted in the file but alive here is left alone`() {
        // The other way round, and the card wins: this phone has it, which
        // means the server had it after the backup was written.
        val here = listOf(StoredContact("/b/bea.vcf", "local:default/", "\"nuevo\"", card("bea-1", "Bea")))
        val file = content(contacts = listOf(stored("/b/bea.vcf", "bea-1").copy(deleted = true)))
        val plan = Backup.plan(file, here, emptyList())
        assertTrue(plan.contacts.isEmpty())
    }

    @Test
    fun `a row remembers which version of it the server had`() {
        // Without it a restored phone reads back every row it just restored to
        // be told what it already has (#105).
        val c = content(items = listOf(row("L1", "ana-1", 100).copy(etag = "\"e-7\"")))
        assertEquals("\"e-7\"", Backup.read(Backup.write(c))!!.items.single().etag)

        // And a row restored at the version up there is not read again.
        val restored = Backup.plan(c, emptyList(), emptyList()).items.single()
        val present = listOf(FileRef("/b/ada/activity-L1.json", "\"e-7\"", collection = false))
        assertTrue(FileLayout.plan(present, listOf(restored.copy(remoteId = "ada/activity-L1.json"))).fetch.isEmpty())
    }

    @Test
    fun `a file written before versions were saved still restores`() {
        // Null means "no version known", and a row read again is the cost of
        // not knowing - never a wrong answer.
        val old = """{"allo":1,"items":[{"local_id":"L1","kind":"note","book":"/b/","data":{"body":"x"}}]}"""
        assertNull(Backup.read(old)!!.items.single().etag)
    }

    @Test
    fun `a delete is never queued again`() {
        // It would delete from the server a row that may be alive on this
        // phone - the one thing a restore must not do.
        val file = content(
            items = listOf(row("L1", "ana-1", 100)),
            pending = listOf(
                PendingOp.Delete(0, "L1", Kind.ACTIVITY, "42", "local:default/"),
                PendingOp.Update(0, "L1", Kind.ACTIVITY, jsonObj("summary" to "editada")),
            ),
        )
        val plan = Backup.plan(file, emptyList(), emptyList())
        assertEquals(1, plan.pending.size)
        assertTrue(plan.pending.single() is PendingOp.Update)
    }

    @Test
    fun `an upload is only queued for a row that will be in the database`() {
        // Queued for a row that was dropped or skipped, it would be sent with
        // nothing to send: the sync would read a row that is not there.
        val file = content(
            items = listOf(row("L1", "ana-1", 100)),
            pending = listOf(
                PendingOp.Create(0, "L1", Kind.ACTIVITY, "local:default/", "ana-1", jsonObj("summary" to "sin subir")),
                PendingOp.Create(0, "L-gone", Kind.ACTIVITY, "local:default/", "ana-1", jsonObj("summary" to "huérfana")),
            ),
        )
        assertEquals(listOf("L1"), Backup.plan(file.copy(items = file.items.map { it.copy(remoteId = null) }), emptyList(), emptyList()).pending.map { it.localId })
        // An upload for a row this phone already has is still queued: the row
        // is there to be sent.
        val mine = listOf(row("L1", "ana-1", 100).copy(remoteId = null))
        assertEquals(listOf("L1"), Backup.plan(content(pending = file.pending), emptyList(), mine).pending.map { it.localId })
    }

    @Test
    fun `an edit older than the row here is not queued over it`() {
        // The row here stays, so sending the file's edit would put the older
        // text on the server, and the next sync would bring it back.
        val file = content(
            items = listOf(row("L1", "ana-1", 100, "two")),
            pending = listOf(PendingOp.Update(0, "L1", Kind.ACTIVITY, jsonObj("summary" to "two"))),
        )
        val plan = Backup.plan(file, emptyList(), listOf(row("L1", "ana-1", 200, "three")))
        assertEquals(1, plan.itemsKept)
        assertEquals(emptyList(), plan.pending)
    }

    @Test
    fun `an unsent edit follows its row to the name it has here`() {
        // After a new pairing the same row has another `local_id`, and the edit
        // was dropped for naming the old one: on screen, and never sent.
        val file = content(
            items = listOf(row("L-old", "ana-1", 200, "edited").copy(remoteId = "7")),
            pending = listOf(PendingOp.Update(0, "L-old", Kind.ACTIVITY, jsonObj("summary" to "edited"))),
        )
        val plan = Backup.plan(file, emptyList(), listOf(row("L-new", "ana-1", 100).copy(remoteId = "7")))
        assertEquals(listOf("L-new"), plan.items.map { it.localId })
        assertEquals(listOf("L-new"), plan.pending.map { it.localId })
    }

    @Test
    fun `an upload already in the queue is not queued a second time`() {
        // Found by restoring the same file twice on a device: the second
        // restore queued the same create again, and two creates of one row
        // are two rows on the server.
        val file = content(
            items = listOf(row("L1", "ana-1", 100)),
            pending = listOf(PendingOp.Create(0, "L1", Kind.ACTIVITY, "local:default/", "ana-1", jsonObj("summary" to "sin subir"))),
        )
        val mine = listOf(row("L1", "ana-1", 100).copy(remoteId = null))
        val queued = listOf(PendingOp.Create(1, "L1", Kind.ACTIVITY, "local:default/", "ana-1", jsonObj("summary" to "sin subir")))
        assertTrue(Backup.plan(file, emptyList(), mine, queued).pending.isEmpty())
        // An operation of a different kind on the same row is still queued:
        // what must not be repeated is the same instruction, not the row.
        val dismiss = content(items = file.items, pending = listOf(PendingOp.Dismiss(0, "L1", Kind.REMINDER)))
        assertEquals(1, Backup.plan(dismiss, emptyList(), mine, queued).pending.size)
    }

    @Test
    fun `a row the server already has is not created again`() {
        // A backup restored onto a phone that has since synced: the create in
        // the file was carried out, and sending it again would duplicate the
        // row rather than restore it.
        val file = content(
            items = listOf(row("L1", "ana-1", 100)),
            pending = listOf(PendingOp.Create(0, "L1", Kind.ACTIVITY, "local:default/", "ana-1", jsonObj("summary" to "ya subida"))),
        )
        // row() carries a server id, so the restored row is already up there.
        assertTrue(Backup.plan(file, emptyList(), emptyList()).pending.isEmpty())
        // An update of a row the server has is exactly what should be sent.
        val update = content(items = file.items, pending = listOf(PendingOp.Update(0, "L1", Kind.ACTIVITY, jsonObj("summary" to "editada"))))
        assertEquals(1, Backup.plan(update, emptyList(), emptyList()).pending.size)
    }

    @Test
    fun `an entry whose person is on no card is counted, not dropped`() {
        val file = content(
            contacts = listOf(stored("/b/ana.vcf", "ana-1")),
            items = listOf(row("L1", "ana-1", 100), row("L2", "quien-sea", 100), row("L3", null, 100)),
        )
        val plan = Backup.plan(file, emptyList(), emptyList())
        // All three are restored - a row dropped from a restore is lost twice.
        assertEquals(listOf("L1", "L2", "L3"), plan.items.map { it.localId })
        // Only the one with a person nobody has: a book-scoped row has no
        // person by design and is not an orphan.
        assertEquals(1, plan.orphans)
    }

    @Test
    fun `two cards for one person that are now one href keep what each of them said`() {
        // The shape a book moved into an account leaves behind: the same uid in
        // the account book and in the phone's own (#160, #254). Restoring onto
        // a phone with neither book files both under `local:default/<uid>.vcf`,
        // and writing them one after the other kept only the last - measured on
        // a device, where a person came back without her number, her address,
        // her website or her nickname (#256).
        val rich = StoredContact(
            href = "local:default/uid-carla.vcf", book = "local:default/", etag = null,
            vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-carla\r\nFN:Carla Rica\r\nN:Rica;Carla;;;\r\n" +
                "EMAIL:carla@example.org\r\nTEL;TYPE=CELL:+34600999888\r\n" +
                "ADR;TYPE=HOME:;;Calle Rica 1;Teruel;;44001;Spain\r\nURL:https://carla.example.org\r\n" +
                "NICKNAME:La Rica\r\nEND:VCARD\r\n",
        )
        val stub = rich.copy(
            vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-carla\r\nFN:Carla\r\nN:Rica;Carla;;;\r\nEND:VCARD\r\n",
        )
        // The stub last, which is the order `booksWithRows()` gives: it is a
        // `UNION`, so the phone's own book sorts after any `/carddav/…` one.
        val plan = Backup.plan(content(contacts = listOf(rich, stub)), emptyList(), emptyList())
        val card = VCard.parse(plan.contacts.single().vcard)
        assertEquals(listOf("+34600999888"), card.phones)
        assertEquals(listOf("carla@example.org"), card.emails)
        assertEquals("La Rica", card.nickname)
        assertEquals(listOf("https://carla.example.org"), card.websites)
        assertEquals(1, card.addresses.size)
        // The type survives the fold, or a work number comes back as a mobile.
        assertEquals(listOf("cell"), card.all("TEL").single().types)
        // Of the fields a card may only hold one of, the fullest copy's answer
        // stands: it is the one least likely to be the emptier of the two.
        assertEquals("Carla Rica", card.formattedName)
        assertEquals(1, card.all("FN").size)
    }

    @Test
    fun `the fold adds and never replaces`() {
        // Each copy knows something the other does not, and both answers are
        // somebody's. Folding may not pick one card and drop the rest of what
        // the other said.
        val a = StoredContact(
            href = "local:default/uid-ada.vcf", book = "local:default/", etag = null,
            vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada Lovelace\r\nTEL;TYPE=WORK:+34900112233\r\n" +
                "EMAIL:ada@example.org\r\nX-SOMETHING:what another client wrote\r\nEND:VCARD\r\n",
        )
        val b = a.copy(
            vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada Lovelace\r\nTEL;TYPE=CELL:+34 600 111 222\r\n" +
                "EMAIL:ada@example.com\r\nBDAY:19881201\r\nEND:VCARD\r\n",
        )
        val card = VCard.parse(Backup.mergeCards(listOf(a, b)).vcard)
        assertEquals(setOf("+34900112233", "+34 600 111 222"), card.phones.toSet())
        assertEquals(setOf("ada@example.org", "ada@example.com"), card.emails.toSet())
        // A field this app has no screen for is still somebody's.
        assertEquals("what another client wrote", card.first("X-SOMETHING")?.value)
        assertEquals(Triple(1988, 12, 1), card.birthday)
    }

    @Test
    fun `the same number written two ways is one number`() {
        // The comparison the importer uses, or the fold is how a card ends up
        // with the same mobile three times (#202).
        val a = StoredContact(
            href = "local:default/uid-ada.vcf", book = "local:default/", etag = null,
            vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada\r\nTEL:+34600111222\r\nEND:VCARD\r\n",
        )
        val b = a.copy(vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada\r\nTEL:+34 600 111 222\r\nEND:VCARD\r\n")
        assertEquals(1, VCard.parse(Backup.mergeCards(listOf(a, b)).vcard).phones.size)
    }

    @Test
    fun `marked on either copy is marked`() {
        val a = stored("local:default/uid-ada.vcf", "uid-ada", favorite = false)
        val b = a.copy(favorite = true, vcard = card("uid-ada", "Ada Lovelace"))
        assertTrue(Backup.mergeCards(listOf(a, b)).favorite)
        assertTrue(Backup.mergeCards(listOf(b, a)).favorite)
    }

    @Test
    fun `cards under different hrefs are left as the two rows they are`() {
        // The narrow rule: only what would collide is folded. Two rows this
        // phone can hold side by side are two rows, exactly as the phone the
        // backup came from held them - collapsing them would be the restore
        // deleting one, which is the thing it promises never to do.
        val file = content(
            contacts = listOf(
                StoredContact("/carddav/u/work/ada.vcf", "/carddav/u/work/", null, card("uid-ada")),
                StoredContact("local:default/uid-ada.vcf", "local:default/", null, card("uid-ada")),
            )
        )
        assertEquals(2, Backup.plan(file, emptyList(), emptyList()).contacts.size)
    }

    @Test
    fun `the count is people, not cards`() {
        // It said "added 13 people" over a phone holding 10 (#256). Two rows
        // for one person are two rows and one person, and the sentence on the
        // screen is about people.
        val file = content(
            contacts = listOf(
                StoredContact("/carddav/u/work/ada.vcf", "/carddav/u/work/", null, card("uid-ada")),
                StoredContact("local:default/uid-ada.vcf", "local:default/", null, card("uid-ada", "Ada L")),
                StoredContact("local:default/uid-byron.vcf", "local:default/", null, card("uid-byron")),
            )
        )
        val plan = Backup.plan(file, emptyList(), emptyList())
        assertEquals(3, plan.contacts.size)
        assertEquals(2, plan.people)
    }

    @Test
    fun `the file is named by its date, so a folder of them sorts`() {
        assertEquals("allo-backup-2026-01-05.json", Backup.fileName(CivilDate(2026, 1, 5)))
        assertEquals("allo-backup-2026-12-20.json", Backup.fileName(CivilDate(2026, 12, 20)))
    }
}
