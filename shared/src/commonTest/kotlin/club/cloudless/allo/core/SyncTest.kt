package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BOOK = "/carddav/ana/contacts/"

class PrmSyncTest {
    private val store = MemoryStore()
    private val server = FakePrm()
    private var ids = 0
    private var clock = 1000L
    private val crm = Crm(store, { "L${++ids}" }, { clock++ }, Zone.UTC)
    private val sync = PrmSync(server, store, { "L${++ids}" }, { clock++ })

    @Test
    fun aBookScopedKindIsNotFiledUnderTheSheetItWasWrittenFrom() {
        // A life event is written from somebody's sheet and belongs to the
        // book: the people in it are a list inside the row. Keeping the sheet
        // in the `contact` column as well showed the row twice there - once by
        // the column, once by the list - and sent a contact the API has no
        // field for.
        val event = crm.create(Kind.LIFE_EVENT, BOOK, "uid-1", LifeEvents.input(
            "married", 2010, 6, 5, "", "", "", listOf(LifeEvents.Participant("uid-1", null, null)),
        ))
        assertNull(event.contact)
        assertNull(event.data.string("contact"))
        assertEquals("uid-1", LifeEvents.participantsOf(event.data).single().contact)
        assertNull((store.ops.single() as PendingOp.Create).contact)

        // A kind that does belong to a sheet still keeps it.
        val note = crm.create(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to "x"))
        assertEquals("uid-1", note.contact)
    }

    @Test
    fun offlineWritesAreSentLaterAndCompacted() {
        server.offline = true
        val note = crm.create(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to "first"))
        crm.update(note.localId, jsonObj("body" to "second"))
        crm.update(note.localId, jsonObj("body" to "third"))
        val gone = crm.create(Kind.TASK, BOOK, "uid-1", jsonObj("title" to "x"))
        crm.delete(gone.localId)

        // One create, nothing for the task that never reached the server.
        assertEquals(1, store.ops.size)
        assertEquals(true, runSync { sync.sync(BOOK) }.offline)
        assertEquals(1, store.ops.size)

        server.offline = false
        val r = runSync { sync.sync(BOOK) }
        assertEquals(listOf("create note"), server.calls.filter { !it.startsWith("changes") })
        assertEquals(1, r.sent)
        assertEquals("third", server.rows.values.single().data.string("body"))
        val local = store.items.values.single()
        assertNotNull(local.remoteId)
        assertEquals(note.localId, local.localId)
        assertTrue(store.ops.isEmpty())
    }

    @Test
    fun anAnswerThatIsNotTheRowDoesNotReplaceIt() {
        // The case this came from: a server answering the change feed to every
        // request turned a stored relationship into
        // `{"changes":[],"next":0,"more":false}`. The row kept its id and lost
        // everything that made it a relationship, the queued op was taken away
        // as done, and no copy of it was left anywhere on the phone.
        val id = server.serverWrite(Kind.NOTE, BOOK, "uid-1", jsonObj("title" to "Ada", "body" to "the one copy"))
        runSync { sync.sync(BOOK) }
        val note = store.itemByRemoteId(Kind.NOTE, "$id")!!

        crm.update(note.localId, jsonObj("title" to "Ada", "body" to "edited on the phone"))
        server.answerWith = jsonObj("changes" to JsonValue.Arr(emptyList()), "next" to 0, "more" to false)
        assertFailsWith<UnreadableException> { runSync { sync.sync(BOOK) } }

        // The edit is still the row, and still queued to be sent again.
        val after = store.item(note.localId)!!
        assertEquals("edited on the phone", after.data.string("body"))
        assertEquals("$id", after.remoteId)
        assertEquals(1, store.ops.size)

        // And once the answer is the row again, the edit lands.
        server.answerWith = null
        val r = runSync { sync.sync(BOOK) }
        assertEquals(1, r.sent)
        assertTrue(store.ops.isEmpty())
        assertEquals("edited on the phone", server.rows.getValue(id).data.string("body"))
    }

    @Test
    fun aCreateWhoseAnswerIsNotTheRowIsSentAgain() {
        // A create is not idempotent, and sending it again is still the right
        // bet: an answer that did not come from the module describes a write
        // that did not happen. The alternative is what it used to do - keep
        // whatever came back as the row and drop the op - which loses the only
        // copy of something somebody just typed.
        val note = crm.create(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to "just written"))
        server.answerWith = jsonObj("error" to "maintenance")
        assertFailsWith<UnreadableException> { runSync { sync.sync(BOOK) } }
        assertEquals("just written", store.item(note.localId)!!.data.string("body"))
        assertNull(store.item(note.localId)!!.remoteId)
        assertEquals(1, store.ops.size)

        server.answerWith = null
        assertEquals(1, runSync { sync.sync(BOOK) }.sent)
        assertNotNull(store.item(note.localId)!!.remoteId)
    }

    @Test
    fun anAnswerForAnotherRowIsNotTheRowEither() {
        // A misrouted request can answer with a perfectly good row that is not
        // the one written to, which would quietly copy one record over another.
        val id = server.serverWrite(Kind.NOTE, BOOK, "uid-1", jsonObj("body" to "mine"))
        val other = server.serverWrite(Kind.NOTE, BOOK, "uid-2", jsonObj("body" to "somebody else's"))
        runSync { sync.sync(BOOK) }
        val note = store.itemByRemoteId(Kind.NOTE, "$id")!!

        crm.update(note.localId, jsonObj("body" to "mine, edited"))
        server.answerWith = server.rows.getValue(other).data
        assertFailsWith<UnreadableException> { runSync { sync.sync(BOOK) } }
        assertEquals("mine, edited", store.item(note.localId)!!.data.string("body"))
        assertEquals(1, store.ops.size)
    }

    @Test
    fun pullsChangesFromTheWebAndKeepsUnknownFields() {
        val id = server.serverWrite(Kind.PET, BOOK, "uid-2", jsonObj("name" to "Luna", "species" to "cat", "future_field" to 3))
        runSync { sync.sync(BOOK) }
        val pet = store.itemByRemoteId(Kind.PET, "$id")!!
        assertEquals("uid-2", pet.contact)
        assertEquals(3L, pet.data.long("future_field"))

        server.serverEdit(id, "name", "Luna II")
        val before = store.cursor(BOOK)
        runSync { sync.sync(BOOK) }
        assertEquals("Luna II", store.itemByRemoteId(Kind.PET, "$id")!!.data.string("name"))
        assertTrue(store.cursor(BOOK) > before)

        server.serverDelete(id)
        runSync { sync.sync(BOOK) }
        assertNull(store.itemByRemoteId(Kind.PET, "$id"))
    }

    @Test
    fun queuedEditBeatsAServerEditAndQueuedDeleteIsNotUndone() {
        val a = server.serverWrite(Kind.NOTE, BOOK, "u", jsonObj("body" to "a", "title" to "kept"))
        val b = server.serverWrite(Kind.NOTE, BOOK, "u", jsonObj("body" to "b"))
        runSync { sync.sync(BOOK) }
        val localA = store.itemByRemoteId(Kind.NOTE, "$a")!!
        val localB = store.itemByRemoteId(Kind.NOTE, "$b")!!

        server.offline = true
        crm.update(localA.localId, jsonObj("body" to "a from phone"))
        crm.delete(localB.localId)
        server.offline = false
        server.serverEdit(a, "body", "a from web")
        server.serverEdit(b, "body", "b from web")

        runSync { sync.sync(BOOK) }
        assertEquals("a from phone", server.rows.getValue(a).data.string("body"))
        assertEquals("a from phone", store.itemByRemoteId(Kind.NOTE, "$a")!!.data.string("body"))
        // The whole row went up, so the fields the phone did not touch survive.
        assertEquals("u", server.rows.getValue(a).data.string("contact"))
        assertEquals("kept", server.rows.getValue(a).data.string("title"))
        assertNull(server.rows[b])
        assertNull(store.itemByRemoteId(Kind.NOTE, "$b"))
    }

    @Test
    fun anUnsentEditSurvivesADeleteMadeElsewhere() {
        val id = server.serverWrite(Kind.TASK, BOOK, "u", jsonObj("title" to "t"))
        runSync { sync.sync(BOOK) }
        val local = store.itemByRemoteId(Kind.TASK, "$id")!!
        crm.update(local.localId, jsonObj("title" to "edited"))
        server.serverDelete(id)
        val r = runSync { sync.sync(BOOK) }
        // The update hit a 404. The row used to go with it, which threw away
        // an edit nobody had seen yet; now it is offered again as a create,
        // the way the file transport has always done it (#142).
        val row = store.item(local.localId)
        assertNotNull(row)
        assertEquals("edited", row.data.string("title"))
        assertEquals(null, row.remoteId)
        assertEquals(listOf<String>("Create"), store.ops.map { it::class.simpleName })
        // Not a refusal: the server never said no to anything it was sent.
        assertEquals(0, r.rejected.size)
        assertEquals(false, row.rejected)
    }

    @Test
    fun aDeleteOfARowTheServerHasAlreadyDeletedIsJustDone() {
        // The other side of the same 404, which must not start reviving rows:
        // a delete queued here against a row the server has already deleted
        // has got what it wanted.
        val id = server.serverWrite(Kind.TASK, BOOK, "u", jsonObj("title" to "t"))
        runSync { sync.sync(BOOK) }
        val local = store.itemByRemoteId(Kind.TASK, "$id")!!
        crm.delete(local.localId)
        server.serverDelete(id)

        runSync { sync.sync(BOOK) }

        assertNull(store.item(local.localId), "still deleted")
        assertTrue(store.ops.isEmpty())
    }

    @Test
    fun rejectedCreateIsDroppedAndReported() {
        server.reject = { _, input -> if (input.string("title") == "bad") 400 else null }
        val bad = crm.create(Kind.TASK, BOOK, "u", jsonObj("title" to "bad"))
        crm.create(Kind.TASK, BOOK, "u", jsonObj("title" to "good"))
        val r = runSync { sync.sync(BOOK) }
        assertEquals(1, r.rejected.size)
        assertEquals(400, r.rejected.single().status)
        // Both rows are still here: the good one on the server, the refused
        // one marked and waiting for somebody to change it (#138).
        assertTrue(store.item(bad.localId)!!.rejected)
        assertEquals(listOf("bad", "good"), store.items.values.mapNotNull { it.data.string("title") }.sorted())
    }

    @Test
    fun dismissAdvancesOfflineThenTakesTheServersRow() {
        val id = server.serverWrite(Kind.REMINDER, BOOK, "u", jsonObj("frequency" to "yearly", "recur_every" to 1, "month" to 12, "day" to 19, "year" to null))
        runSync { sync.sync(BOOK) }
        val r = store.itemByRemoteId(Kind.REMINDER, "$id")!!
        server.offline = true
        val dismissed = crm.dismissReminder(r.localId, CivilDate(2026, 12, 19))
        assertEquals(CivilDate(2027, 12, 19).toEpochDay() * 86_400, dismissed.data.long("next_at"))
        server.offline = false
        runSync { sync.sync(BOOK) }
        assertTrue("dismiss $id" in server.calls)
        assertEquals(1L, store.itemByRemoteId(Kind.REMINDER, "$id")!!.data.long("last_fired_at"))
    }

    @Test
    fun pagesUntilDoneAndIgnoresOtherBooksAndUnknownKinds() {
        repeat(1200) { server.serverWrite(Kind.NOTE, BOOK, "u", jsonObj("body" to "n$it")) }
        server.serverWrite(Kind.NOTE, "/carddav/ana/other/", "u", jsonObj("body" to "elsewhere"))
        val r = runSync { sync.sync(BOOK) }
        assertEquals(1200, store.items.size)
        assertEquals(1200, r.received)
        assertEquals(3, server.calls.count { it.startsWith("changes") })

        val page = ChangePage.parse("""{"changes":[{"seq":9,"kind":"hologram","op":"upsert","id":1,"item":{}}],"next":9,"more":false}""")
        assertEquals("hologram", page.changes.single().kind)
        assertNull(Kind.fromWire("hologram"))
    }
}

class ContactSyncTest {
    private val store = MemoryContacts()
    private val dav = FakeDav()
    private val sync = ContactSync(dav, store)
    private var n = 0
    private val contacts = Contacts(store) { "new${++n}" }

    private fun card(uid: String, name: String) = VCard.create(uid, name).write()

    @Test
    fun firstSyncThenIncremental() {
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana"))
        dav.serverPut(BOOK + "b.vcf", card("b", "Bea"))
        dav.serverPut("/carddav/ana/other/c.vcf", card("c", "Carla"))
        assertEquals(2, runSync { sync.sync(BOOK) }.received)

        dav.serverPut(BOOK + "a.vcf", card("a", "Ana María"))
        dav.serverDelete(BOOK + "b.vcf")
        val r = runSync { sync.sync(BOOK) }
        assertEquals(1, r.received)
        assertEquals(1, r.removed)
        assertEquals("Ana María", VCard.parse(store.contact(BOOK + "a.vcf")!!.vcard).formattedName)
        assertNull(store.contact(BOOK + "b.vcf"))
    }

    @Test
    fun phoneCreatesEditsAndDeletes() {
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana"))
        runSync { sync.sync(BOOK) }
        dav.offline = true
        val created = contacts.create(BOOK, "Nuevo Contacto")
        contacts.edit(BOOK + "a.vcf") { it.set("TEL", "+34 1") }
        assertEquals(true, runSync { sync.sync(BOOK) }.offline)
        dav.offline = false
        val r = runSync { sync.sync(BOOK) }
        assertEquals(2, r.sent)
        assertEquals("Nuevo Contacto", VCard.parse(dav.cards.getValue(created.href).vcard).formattedName)
        assertEquals(listOf("+34 1"), VCard.parse(dav.cards.getValue(BOOK + "a.vcf").vcard).phones)
        assertTrue(store.contacts(BOOK).none { it.dirty || it.isNew })

        contacts.delete(created.href)
        runSync { sync.sync(BOOK) }
        assertNull(dav.cards[created.href])
        assertNull(store.contact(created.href))
    }

    @Test
    fun concurrentEditKeepsBothVersions() {
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana"))
        runSync { sync.sync(BOOK) }
        contacts.edit(BOOK + "a.vcf") { it.set("FN", "Ana (phone)") }
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana (web)"))

        val r = runSync { sync.sync(BOOK) }
        assertEquals(1, r.conflicts)
        val c = store.contact(BOOK + "a.vcf")!!
        assertEquals("Ana (web)", VCard.parse(c.vcard).formattedName)
        assertEquals("Ana (phone)", VCard.parse(c.conflict!!).formattedName)
        assertEquals("Ana (web)", VCard.parse(dav.cards.getValue(BOOK + "a.vcf").vcard).formattedName)

        contacts.keepMine(BOOK + "a.vcf")
        runSync { sync.sync(BOOK) }
        assertEquals("Ana (phone)", VCard.parse(dav.cards.getValue(BOOK + "a.vcf").vcard).formattedName)
        assertNull(store.contact(BOOK + "a.vcf")!!.conflict)
    }

    /**
     * The version waiting to be chosen is not overwritten by whatever the
     * server does next, including a full listing - the path that rebuilds a
     * card from scratch and would otherwise drop it.
     *
     * Verified by reading the code during #158 and then found to have no test
     * of its own: removing the `conflict` the listing carries over broke
     * nothing.
     */
    @Test
    fun aPendingVersionSurvivesWhateverTheServerDoesNext() {
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana"))
        runSync { sync.sync(BOOK) }
        contacts.edit(BOOK + "a.vcf") { it.set("FN", "Ana (phone)") }
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana (web)"))
        assertEquals(1, runSync { sync.sync(BOOK) }.conflicts)

        // Changed again on the server, and this time the phone has to list the
        // whole book because its token is gone.
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana (web, again)"))
        dav.forgetTokensBefore = 99
        runSync { sync.sync(BOOK) }

        val c = store.contact(BOOK + "a.vcf")!!
        assertEquals("Ana (web, again)", VCard.parse(c.vcard).formattedName, "the newest from the server")
        assertEquals("Ana (phone)", VCard.parse(c.conflict!!).formattedName, "and hers, still waiting")
    }

    @Test
    fun expiredTokenFallsBackToAFullListing() {
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana"))
        dav.serverPut(BOOK + "b.vcf", card("b", "Bea"))
        runSync { sync.sync(BOOK) }
        dav.serverDelete(BOOK + "b.vcf")
        dav.serverPut(BOOK + "c.vcf", card("c", "Carla"))
        dav.forgetTokensBefore = 99
        val r = runSync { sync.sync(BOOK) }
        assertEquals(setOf(BOOK + "a.vcf", BOOK + "c.vcf"), store.contacts(BOOK).map { it.href }.toSet())
        assertEquals(1, r.removed)
    }

    @Test
    fun deleteOfACardChangedElsewhereKeepsTheCard() {
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana"))
        runSync { sync.sync(BOOK) }
        contacts.delete(BOOK + "a.vcf")
        dav.serverPut(BOOK + "a.vcf", card("a", "Ana edited on web"))
        runSync { sync.sync(BOOK) }
        assertEquals("Ana edited on web", VCard.parse(store.contact(BOOK + "a.vcf")!!.vcard).formattedName)
        assertNotNull(dav.cards[BOOK + "a.vcf"])
    }
}

class CrmLocalRulesTest {
    private val store = MemoryStore()
    private var ids = 0
    // 2026-12-19 10:00 UTC
    private val now = CivilDate(2026, 12, 19).toEpochDay() * 86_400 + 36_000
    private val crm = Crm(store, { "L${++ids}" }, { now }, Zone.UTC)

    @Test
    fun aNewReminderKnowsWhenItIsDueOffline() {
        val r = crm.create(Kind.REMINDER, BOOK, "u", jsonObj("label" to "Cumple", "frequency" to "yearly", "recur_every" to 1, "year" to null, "month" to 1, "day" to 2))
        assertEquals(CivilDate(2027, 1, 2), Feed.nextAt(r))
        val moved = crm.update(r.localId, jsonObj("month" to 12, "day" to 25))
        assertEquals(CivilDate(2026, 12, 25), Feed.nextAt(moved))
    }

    @Test
    fun aNewReminderIsDatedFromTheDayWhereThePhoneIs() {
        // Half past eleven at night in UTC on the 19th, which is already the
        // 20th in Madrid. A reminder for the 20th of December is due today on
        // that phone and not next year, which is what counting from the UTC day
        // used to answer.
        val lateNight = CivilDate(2026, 12, 19).toEpochDay() * 86_400 + 23 * 3600 + 1800
        val reminder = jsonObj("label" to "Cumple", "frequency" to "yearly", "recur_every" to 1, "year" to null, "month" to 12, "day" to 20)

        val inMadrid = Crm(MemoryStore(), { "M${++ids}" }, { lateNight }, Zone { 3600 })
        assertEquals(CivilDate(2026, 12, 20), Feed.nextAt(inMadrid.create(Kind.REMINDER, BOOK, "u", reminder)))

        // The same instant on a phone in Bogota, where it is still the 19th:
        // the 20th is tomorrow there too, so the answer is the same day for a
        // different reason. What must not happen is either of them answering
        // 2027.
        val inBogota = Crm(MemoryStore(), { "B${++ids}" }, { lateNight }, Zone { -5 * 3600 })
        assertEquals(CivilDate(2026, 12, 20), Feed.nextAt(inBogota.create(Kind.REMINDER, BOOK, "u", reminder)))

        // And a day that has passed where the phone is rolls to next year.
        val past = jsonObj("label" to "Cumple", "frequency" to "yearly", "recur_every" to 1, "year" to null, "month" to 12, "day" to 19)
        assertEquals(CivilDate(2027, 12, 19), Feed.nextAt(inMadrid.create(Kind.REMINDER, BOOK, "u", past)))
        assertEquals(CivilDate(2026, 12, 19), Feed.nextAt(inBogota.create(Kind.REMINDER, BOOK, "u", past)))
    }

    @Test
    fun editingADoneTaskKeepsItDone() {
        val t = crm.create(Kind.TASK, BOOK, "u", jsonObj("title" to "Llamar", "completed" to false))
        assertNull(t.data.long("completed_at"))
        val done = crm.update(t.localId, jsonObj("completed" to true))
        assertEquals(now, done.data.long("completed_at"))
        // Now a row as it would come from the server: completed_at, no `completed`.
        store.upsertItem(done.copy(remoteId = "5", data = JsonValue.Obj(done.data.fields - "completed")))
        store.ops.clear()
        crm.update(t.localId, jsonObj("title" to "Llamar a Ana"))
        val sent = (store.ops.single() as PendingOp.Update).input
        assertEquals(true, sent.bool("completed"))
    }
}
