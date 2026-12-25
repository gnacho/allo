package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Finding two cards for one person and working out what merging them means
 * (#338), without a database: which pairs are offered, what the surviving
 * card holds, and what each row turns into. Writing it is tested against real
 * SQLite in `MergeDuplicatesTest`.
 */
class DuplicatesTest {
    private fun card(uid: String, name: String, build: VCard.() -> Unit = {}) =
        Duplicates.Candidate("/b/$uid.vcf", uid, name, VCard.create(uid, name).also(build))

    private var n = 0
    private fun item(kind: Kind, contact: String?, vararg f: Pair<String, Any?>) =
        Item("L${++n}", "$n", kind, "/b/", contact, jsonObj(*f), 0)

    // --- Finding -------------------------------------------------------------

    @Test
    fun `the same number written two ways is offered`() {
        val pairs = Duplicates.find(
            listOf(
                card("uid-ada", "Ada Lovelace") { add("TEL", "+34 600 111 222") },
                card("uid-ada2", "Ada L.") { add("TEL", "600111222") },
            ),
        )
        val p = pairs.single()
        assertEquals(setOf("uid-ada", "uid-ada2"), setOf(p.a.uid, p.b.uid))
        assertIs<Duplicates.Shared.Phone>(p.shared.single())
    }

    @Test
    fun `the same email in another case is offered`() {
        val p = Duplicates.find(
            listOf(
                card("uid-ada", "Ada") { add("EMAIL", "Ada@Example.org") },
                card("uid-ada2", "Ada L.") { add("EMAIL", "ada@example.org") },
            ),
        ).single()
        assertIs<Duplicates.Shared.Email>(p.shared.single())
    }

    @Test
    fun `the same name alone is not a duplicate`() {
        // Homonyms are normal (#116): two Marías are two people until they
        // share something that says otherwise.
        assertTrue(Duplicates.find(listOf(card("uid-1", "María García"), card("uid-2", "María García"))).isEmpty())
    }

    @Test
    fun `a short number only matches itself`() {
        val pairs = Duplicates.find(
            listOf(
                card("uid-1", "Taxi") { add("TEL", "112") },
                card("uid-2", "Somebody") { add("TEL", "+34 600 900 112") },
            ),
        )
        assertTrue(pairs.isEmpty(), "a number ending in 112 is not the emergency line")
    }

    @Test
    fun `two cards under one uid are already one person`() {
        val a = card("uid-ada", "Ada") { add("TEL", "600111222") }
        val b = Duplicates.Candidate("/other/uid-ada.vcf", "uid-ada", "Ada", a.card)
        assertTrue(Duplicates.find(listOf(a, b)).isEmpty())
    }

    @Test
    fun `three cards sharing a number are three pairs, each offered once`() {
        val pairs = Duplicates.find(
            listOf(
                card("uid-1", "A") { add("TEL", "600111222"); add("EMAIL", "a@x.org") },
                card("uid-2", "B") { add("TEL", "+34600111222"); add("EMAIL", "A@x.org") },
                card("uid-3", "C") { add("TEL", "0034 600 111 222") },
            ),
        )
        assertEquals(3, pairs.size)
        val ab = pairs.single { setOf(it.a.uid, it.b.uid) == setOf("uid-1", "uid-2") }
        assertEquals(2, ab.shared.size, "a number and an email, each said once")
    }

    // --- The card ------------------------------------------------------------

    @Test
    fun `the survivor gains what only the loser had and nothing twice`() {
        val keep = VCard.create("uid-ada", "Ada Lovelace").add("TEL", "+34 600 111 222").add("EMAIL", "ada@example.org")
        val lose = VCard.create("uid-ada2", "Ada L.")
            .add("TEL", "600111222")
            .add("TEL", "+34 976 000 000", listOf("TYPE" to "WORK"))
            .add("EMAIL", "ADA@example.org")
            .add("EMAIL", "ada@work.example")
            .addStructured("ADR", listOf("", "", "Plaza del Torico 7", "Teruel", "", "44001", ""))
            .add("URL", "https://ada.example")
        val merged = Duplicates.mergeCards(keep, lose)
        assertEquals(listOf("+34 600 111 222", "+34 976 000 000"), merged.phones)
        assertEquals(listOf("ada@example.org", "ada@work.example"), merged.emails)
        assertEquals(1, merged.addresses.size)
        assertEquals(listOf("https://ada.example"), merged.websites)
        assertEquals("uid-ada", merged.uid, "the survivor keeps its own uid")
        assertEquals("Ada Lovelace", merged.formattedName, "and its own name")
        assertEquals(listOf("WORK"), merged.all("TEL")[1].param("TYPE"), "a number keeps its type")
    }

    @Test
    fun `what a card can say once is the survivor's, or the loser's where the survivor has none`() {
        val keep = VCard.create("uid-ada", "Ada").also { Cadence.put(it, Cadence.WEEKLY) }
        val lose = VCard.create("uid-ada2", "Ada L.").set("BDAY", "18151210").also { Cadence.put(it, Cadence.MONTHLY) }
        val merged = Duplicates.mergeCards(keep, lose)
        assertEquals(Triple(1815, 12, 10), merged.birthday)
        assertEquals(1, merged.all(Cadence.PROPERTY).size, "two rhythms would be two promises")
        assertEquals(Cadence.WEEKLY, Cadence.of(merged))
    }

    @Test
    fun `a rhythm only the loser had comes across`() {
        val keep = VCard.create("uid-ada", "Ada")
        val lose = VCard.create("uid-ada2", "Ada L.").also { Cadence.put(it, Cadence.MONTHLY) }
        assertEquals(Cadence.MONTHLY, Cadence.of(Duplicates.mergeCards(keep, lose)))
    }

    @Test
    fun `two different notes are both kept`() {
        val keep = VCard.create("uid-ada", "Ada").set("NOTE", "Met at the conference")
        val lose = VCard.create("uid-ada2", "Ada L.").set("NOTE", "Likes chess, hates phone calls")
        val merged = Duplicates.mergeCards(keep, lose)
        assertEquals("Met at the conference\n\nLikes chess, hates phone calls", merged.note)
        assertEquals(1, merged.all("NOTE").size)
    }

    @Test
    fun `the same note is not said twice`() {
        val keep = VCard.create("uid-ada", "Ada").set("NOTE", "Chess")
        val lose = VCard.create("uid-ada2", "Ada L.").set("NOTE", "Chess")
        assertEquals("Chess", Duplicates.mergeCards(keep, lose).note)
    }

    @Test
    fun `fields this app does not understand survive from both cards`() {
        val keep = VCard.parse(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada\r\nX-SOMETHING:mine\r\nX-PHONETIC-FIRST-NAME:Ada\r\nEND:VCARD\r\n",
        )
        val lose = VCard.parse(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada2\r\nFN:Ada L.\r\nX-SOMETHING:theirs\r\nX-PHONETIC-FIRST-NAME:Ada\r\nIMPP:xmpp:ada@jabber.example\r\nEND:VCARD\r\n",
        )
        val merged = Duplicates.mergeCards(keep, lose)
        assertEquals(listOf("mine", "theirs"), merged.all("X-SOMETHING").map { it.value })
        assertEquals(1, merged.all("X-PHONETIC-FIRST-NAME").size, "the same value is not written twice")
        assertEquals("xmpp:ada@jabber.example", merged.first("IMPP")?.value)
    }

    @Test
    fun `a labelled number keeps its own label under a group name the survivor does not use`() {
        val keep = VCard.parse(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada\r\nitem1.EMAIL:ada@example.org\r\nitem1.X-ABLabel:school\r\nEND:VCARD\r\n",
        )
        val lose = VCard.parse(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada2\r\nFN:Ada L.\r\nitem1.TEL:+34 976 000 000\r\nitem1.X-ABLabel:studio\r\n" +
                "item2.EMAIL:ada@example.org\r\nitem2.X-ABLabel:other\r\nEND:VCARD\r\n",
        )
        val merged = Duplicates.mergeCards(keep, lose)
        val tel = merged.first("TEL")!!
        assertEquals("item2", tel.group, "item1 is the survivor's email label")
        assertEquals("studio", merged.properties.single { it.group == "item2" && it.name.equals("X-ABLabel", true) }.value)
        assertEquals(1, merged.emails.size, "a group whose value is already there is left out, label and all")
        assertEquals(2, merged.all("X-ABLabel").size)
    }

    @Test
    fun `the cards passed in are left alone`() {
        val keep = VCard.create("uid-ada", "Ada")
        val lose = VCard.create("uid-ada2", "Ada L.").add("TEL", "600111222")
        val before = keep.write()
        Duplicates.mergeCards(keep, lose)
        assertEquals(before, keep.write())
    }

    // --- The rows ------------------------------------------------------------

    @Test
    fun `every kind filed under the loser moves to the survivor`() {
        val kinds = listOf(Kind.NOTE, Kind.DATE, Kind.REMINDER, Kind.TASK, Kind.GIFT, Kind.DEBT, Kind.PET)
        val rows = kinds.map { item(it, "uid-lose", "contact" to "uid-lose", "body" to it.wire) }
        val plan = Duplicates.plan(rows, keep = "uid-keep", lose = "uid-lose")
        assertEquals(kinds, plan.map { it.first.kind })
        for ((_, rewrite) in plan) {
            val move = assertIs<Duplicates.Rewrite.Move>(rewrite)
            assertEquals("uid-keep", move.contact)
            assertEquals("uid-keep", move.data.string("contact"))
        }
    }

    @Test
    fun `rows about nobody involved are left out`() {
        val rows = listOf(item(Kind.NOTE, "uid-other"), item(Kind.NOTE, "uid-keep"), item(Kind.TASK, null))
        assertTrue(Duplicates.plan(rows, "uid-keep", "uid-lose").isEmpty())
    }

    @Test
    fun `a relationship between the two is dropped`() {
        val rel = item(Kind.RELATIONSHIP, "uid-lose", "other" to "uid-keep", "type" to "sibling")
        val back = item(Kind.RELATIONSHIP, "uid-keep", "other" to "uid-lose", "type" to "sibling")
        val plan = Duplicates.plan(listOf(rel, back), "uid-keep", "uid-lose")
        assertEquals(listOf(Duplicates.Rewrite.Drop, Duplicates.Rewrite.Drop), plan.map { it.second })
    }

    @Test
    fun `a relationship pointing at the loser points at the survivor`() {
        val rel = item(Kind.RELATIONSHIP, "uid-bea", "contact" to "uid-bea", "other" to "uid-lose", "type" to "friend")
        val move = assertIs<Duplicates.Rewrite.Move>(Duplicates.plan(listOf(rel), "uid-keep", "uid-lose").single().second)
        assertEquals("uid-bea", move.contact, "still Bea's")
        assertEquals("uid-keep", move.data.string("other"))
    }

    @Test
    fun `a relationship filed under the loser is filed under the survivor`() {
        val rel = item(Kind.RELATIONSHIP, "uid-lose", "contact" to "uid-lose", "other" to "uid-bea", "type" to "friend")
        val move = assertIs<Duplicates.Rewrite.Move>(Duplicates.plan(listOf(rel), "uid-keep", "uid-lose").single().second)
        assertEquals("uid-keep", move.contact)
        assertEquals("uid-bea", move.data.string("other"))
    }

    @Test
    fun `the same relationship from both cards is said once`() {
        val mine = item(Kind.RELATIONSHIP, "uid-keep", "other" to "uid-bea", "type" to "friend")
        val theirs = item(Kind.RELATIONSHIP, "uid-lose", "other" to "uid-bea", "type" to "friend")
        val plan = Duplicates.plan(listOf(theirs, mine), "uid-keep", "uid-lose")
        assertEquals(Duplicates.Rewrite.Drop, plan.single().second)
    }

    @Test
    fun `the same relationship with a note of its own is kept`() {
        val mine = item(Kind.RELATIONSHIP, "uid-keep", "other" to "uid-bea", "type" to "friend")
        val theirs = item(Kind.RELATIONSHIP, "uid-lose", "other" to "uid-bea", "type" to "friend", "note" to "since school")
        val plan = Duplicates.plan(listOf(mine, theirs), "uid-keep", "uid-lose")
        assertIs<Duplicates.Rewrite.Move>(plan.single().second)
    }

    @Test
    fun `an activity the loser owned is the survivor's, with the guests kept`() {
        val act = item(Kind.ACTIVITY, "uid-lose", "contact" to "uid-lose", "participants" to listOf("uid-lose", "uid-bea", "uid-keep"))
        val move = assertIs<Duplicates.Rewrite.Move>(Duplicates.plan(listOf(act), "uid-keep", "uid-lose").single().second)
        assertEquals("uid-keep", move.contact)
        assertEquals(listOf("uid-keep", "uid-bea"), Participants.of(move.data, move.contact).toList())
        assertEquals(listOf("uid-keep", "uid-bea"), move.data.array("participants")!!.map { (it as JsonValue.Str).value })
    }

    @Test
    fun `an older activity with no participant field does not gain one`() {
        val act = item(Kind.ACTIVITY, "uid-lose", "contact" to "uid-lose", "summary" to "lunch")
        val move = assertIs<Duplicates.Rewrite.Move>(Duplicates.plan(listOf(act), "uid-keep", "uid-lose").single().second)
        assertNull(move.data["participants"])
    }

    @Test
    fun `an activity with the loser as a guest is edited, not moved`() {
        val act = item(Kind.ACTIVITY, "uid-bea", "participants" to listOf("uid-bea", "uid-lose"))
        val patch = assertIs<Duplicates.Rewrite.Patch>(Duplicates.plan(listOf(act), "uid-keep", "uid-lose").single().second)
        assertEquals(jsonObj("participants" to listOf("uid-bea", "uid-keep")), patch.input)
    }

    @Test
    fun `an activity with both as guests names the survivor once`() {
        val act = item(Kind.ACTIVITY, "uid-bea", "participants" to listOf("uid-bea", "uid-keep", "uid-lose"))
        val patch = assertIs<Duplicates.Rewrite.Patch>(Duplicates.plan(listOf(act), "uid-keep", "uid-lose").single().second)
        assertEquals(jsonObj("participants" to listOf("uid-bea", "uid-keep")), patch.input)
    }

    @Test
    fun `a life event names the survivor where it named the loser, role and all`() {
        val ev = item(
            Kind.LIFE_EVENT, null,
            "participants" to listOf(jsonObj("contact" to "uid-lose", "role" to "bride", "x" to "kept"), jsonObj("name" to "Uncle Bob")),
        )
        val patch = assertIs<Duplicates.Rewrite.Patch>(Duplicates.plan(listOf(ev), "uid-keep", "uid-lose").single().second)
        val people = LifeEvents.participantsOf(patch.input)
        assertEquals(listOf("uid-keep", null), people.map { it.contact })
        assertEquals("bride", people[0].role)
        assertEquals("kept", (patch.input.array("participants")!![0] as JsonValue.Obj).string("x"))
    }

    @Test
    fun `a life event with both on it keeps the survivor's entry`() {
        val ev = item(
            Kind.LIFE_EVENT, null,
            "participants" to listOf(jsonObj("contact" to "uid-keep"), jsonObj("contact" to "uid-lose", "role" to "guest")),
        )
        val patch = assertIs<Duplicates.Rewrite.Patch>(Duplicates.plan(listOf(ev), "uid-keep", "uid-lose").single().second)
        assertEquals(listOf("uid-keep"), LifeEvents.participantsOf(patch.input).map { it.contact })
    }

    @Test
    fun `a journal entry mentions the survivor once`() {
        val entry = item(Kind.JOURNAL_ENTRY, null, "mentions" to listOf("uid-lose", "uid-bea", "uid-keep"))
        val patch = assertIs<Duplicates.Rewrite.Patch>(Duplicates.plan(listOf(entry), "uid-keep", "uid-lose").single().second)
        assertEquals(jsonObj("mentions" to listOf("uid-keep", "uid-bea")), patch.input)
    }

    @Test
    fun `a card cannot be merged into itself`() {
        assertFailsWith<IllegalArgumentException> { Duplicates.plan(emptyList(), "uid-a", "uid-a") }
    }
}
