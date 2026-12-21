package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The catalogue is a copy of the server's, so what is tested here is the two
 * things a copy can get wrong on its own: an entry whose inverse is not an
 * entry, and an inverse that does not come back.
 *
 * Those are the server's own invariants, asserted by its own tests, and a
 * one-way inverse is what makes a relationship vanish from one of its ends.
 * Drift against a newer server shows up differently - the server refuses an
 * unknown slug, so a type it dropped turns into a rejected row rather than a
 * silently wrong one.
 */
class RelationshipsTest {
    @Test
    fun `every inverse is itself a type`() {
        for (t in Relationships.catalogue) {
            assertTrue(Relationships.type(t.inverse) != null, "${t.slug} inverts to ${t.inverse}, which is not in the catalogue")
        }
    }

    @Test
    fun `inverting twice gives the original`() {
        for (t in Relationships.catalogue) {
            assertEquals(t.slug, Relationships.inverseOf(Relationships.inverseOf(t.slug)), "${t.slug} does not come back")
        }
    }

    @Test
    fun `an inverse keeps the group`() {
        // A parent and a child belong to the same half of a family tree; a
        // pair split across groups would sort into two different sections of
        // the picker depending on which end you look from.
        for (t in Relationships.catalogue) {
            assertEquals(t.group, Relationships.type(t.inverse)?.group, "${t.slug} and ${t.inverse} are in different groups")
        }
    }

    @Test
    fun `the catalogue is in the server's order`() {
        val order = Relationships.groups.withIndex().associate { (i, g) -> g to i }
        val sorted = Relationships.catalogue.sortedWith(compareBy({ order.getValue(it.group) }, { it.slug }))
        assertEquals(sorted, Relationships.catalogue, "the picker would not read like the server's answer")
    }

    @Test
    fun `every group has types and every type a known group`() {
        for (t in Relationships.catalogue) {
            assertTrue(t.group in Relationships.groups, "${t.slug} is in group ${t.group}, which has no label")
        }
        for (g in Relationships.groups) {
            assertTrue(Relationships.catalogue.any { it.group == g }, "group $g is empty and would render as a heading with nothing under it")
        }
    }

    @Test
    fun `an unknown slug inverts to itself`() {
        // A row from a newer server: showing "second_cousin" as it came beats
        // dropping the relationship.
        assertEquals("second_cousin", Relationships.inverseOf("second_cousin"))
        assertNull(Relationships.type("second_cousin"))
    }

    // --- The rules the server would apply, applied before queueing ---------

    private fun check(
        type: String = "friend",
        other: String? = "uid-b",
        otherName: String? = null,
        contact: String = "uid-a",
        existing: List<Relationships.Existing> = emptyList(),
    ) = Relationships.check(type, other, otherName, contact, existing)

    @Test
    fun `a contact and a type is enough`() {
        assertNull(check())
        assertNull(check(other = null, otherName = "Grandma Rose", type = "grandparent"))
    }

    @Test
    fun `a type outside the catalogue is refused here`() {
        // The server answers 400 for this, and a rejected create is deleted
        // rather than kept, so asking first is the difference between a typo
        // and lost typing.
        assertEquals(Relationships.Problem.UNKNOWN_TYPE, check(type = "stepfather"))
        assertEquals(Relationships.Problem.UNKNOWN_TYPE, check(type = ""))
    }

    @Test
    fun `a relationship needs the other end`() {
        assertEquals(Relationships.Problem.NO_OTHER_END, check(other = null, otherName = null))
        assertEquals(Relationships.Problem.NO_OTHER_END, check(other = "  ", otherName = " "))
    }

    @Test
    fun `either a contact or a name, not both`() {
        assertEquals(Relationships.Problem.BOTH_ENDS, check(other = "uid-b", otherName = "Grandma Rose"))
    }

    @Test
    fun `nobody is their own sibling`() {
        assertEquals(Relationships.Problem.SELF, check(other = "uid-a"))
    }

    @Test
    fun `the same pair and type twice is one relationship`() {
        val had = listOf(Relationships.Existing("uid-b", "friend"))
        assertEquals(Relationships.Problem.DUPLICATE, check(existing = had))
        // A different type between the same two people is a different row -
        // the server's unique index is on the pair *and* the type.
        assertNull(check(type = "colleague", existing = had))
        // And the same type towards somebody else is fine.
        assertNull(check(other = "uid-c", existing = had))
    }

    @Test
    fun `two people with the same written name are two people`() {
        // `other_contact` is null for both, so the server's index does not see
        // a collision, and neither should this.
        val had = listOf(Relationships.Existing(null, "friend"))
        assertNull(check(other = null, otherName = "Alex", existing = had))
    }

    @Test
    fun `the input leaves out the end it does not use`() {
        val toContact = Relationships.input("parent", "uid-b", null, "  ")
        assertEquals("uid-b", toContact.string("other"))
        assertNull(toContact.string("other_name"))
        assertNull(toContact.string("note"))
        // Absent, not null: the keys are gone from the body, which is what the
        // web app sends and what needs no agreement about nulls on the way in.
        assertEquals(setOf("type", "other"), toContact.fields.keys)

        val toName = Relationships.input("grandparent", null, " Grandma Rose ", "mother's side")
        assertNull(toName.string("other"))
        assertEquals("Grandma Rose", toName.string("other_name"))
        assertEquals("mother's side", toName.string("note"))
        assertEquals("grandparent", toName.string("type"))
    }

    private fun row(contact: String, data: JsonValue.Obj) =
        Item("local-1", "901", Kind.RELATIONSHIP, "/b/", contact, data, 0L)

    @Test
    fun `a flipped row is the same row read from the other end`() {
        val stored = row("uid-byron", jsonObj("id" to 901, "other" to "uid-ada", "type" to "parent", "note" to "on the boat"))
        val seen = Relationships.flip(stored)

        assertEquals("uid-ada", seen.contact)
        assertEquals("uid-byron", seen.data.string("other"))
        // Byron's parent is Ada; from Ada's end the same row says child.
        assertEquals("child", seen.data.string("type"))
        assertTrue(Relationships.isFlipped(seen.data))
        // One server row for the pair, so an edit or a delete from either end
        // has to land on the same one.
        assertEquals(stored.localId, seen.localId)
        assertEquals(stored.remoteId, seen.remoteId)
        // Everything the row carries that is not about direction is untouched.
        assertEquals("on the boat", seen.data.string("note"))
        assertEquals(901L, seen.data.long("id"))
    }

    @Test
    fun `flipping twice is the row as stored`() {
        val stored = row("uid-byron", jsonObj("other" to "uid-ada", "type" to "uncle_aunt"))
        val back = Relationships.flip(Relationships.flip(stored))
        assertEquals(stored.contact, back.contact)
        assertEquals(stored.data.string("other"), back.data.string("other"))
        assertEquals(stored.data.string("type"), back.data.string("type"))
        assertEquals(false, back.data.bool("reverse"))
    }

    @Test
    fun `a free text end is dropped when the row is flipped`() {
        // There is no sheet to read the row from, so the flipped half cannot
        // exist; this only guards against carrying the name over as the other
        // end's, which would name the wrong person.
        val stored = row("uid-ada", jsonObj("other_name" to "Grandma Rose", "type" to "grandparent"))
        val seen = Relationships.flip(stored)
        assertNull(seen.data.string("other_name"))
        assertNull(seen.contact)
    }

    @Test
    fun `an edit carries the type and the note and nothing else`() {
        // The server's PUT writes those two columns, so anything else in the
        // body is a change this phone would make and the server would not.
        val plain = Relationships.edit("sibling", " shared a house ", flipped = false)
        assertEquals(setOf("type", "note"), plain.fields.keys)
        assertEquals("sibling", plain.string("type"))
        assertEquals("shared a house", plain.string("note"))

        // Empty, not absent: a key left out of a merge keeps the old note.
        assertEquals("", Relationships.edit("sibling", "   ", flipped = false).string("note"))
    }

    @Test
    fun `a relationship whose contact is gone is still about a person`() {
        // The row Ada's sheet holds about Lord Byron: the name is not stored,
        // it is resolved from the UID when the row is read.
        val row = jsonObj("type" to "sibling", "other" to "uid-byron")
        val book = { uid: String -> if (uid == "uid-byron") "Lord Byron" else null }

        assertEquals(Relationships.OtherEnd.Named("Lord Byron"), Relationships.otherEnd(row, book))

        // Delete Byron and the lookup answers nothing. What must not happen is
        // the row quietly becoming a row about nobody: it is still Ada's
        // sibling, and the screen has to be able to say so.
        assertEquals(Relationships.OtherEnd.Unnamed, Relationships.otherEnd(row) { null })
    }

    @Test
    fun `somebody with no contact sheet is named by their free text`() {
        val free = jsonObj("type" to "friend", "other_name" to "Grandma")
        assertEquals(Relationships.OtherEnd.Named("Grandma"), Relationships.otherEnd(free) { null })

        // Trimmed, and blank is the same as absent: a name made of spaces is
        // not a name, and showing it is showing an empty row.
        val padded = jsonObj("type" to "friend", "other_name" to "  Grandma  ")
        assertEquals(Relationships.OtherEnd.Named("Grandma"), Relationships.otherEnd(padded) { null })
        val blank = jsonObj("type" to "friend", "other_name" to "   ")
        assertEquals(Relationships.OtherEnd.Missing, Relationships.otherEnd(blank) { null })

        // Neither end: the server refuses this, so it only arrives from a
        // broken row, and there is nothing to say about who it is about.
        assertEquals(Relationships.OtherEnd.Missing, Relationships.otherEnd(jsonObj("type" to "friend")) { null })
    }

    @Test
    fun `a name is preferred to a UID that resolves to nobody`() {
        // The server refuses a row carrying both ends, so this is defensive:
        // if one ever arrives, the name says more than "cannot be named".
        val both = jsonObj("type" to "friend", "other" to "uid-ghost", "other_name" to "Grandma")
        assertEquals(Relationships.OtherEnd.Named("Grandma"), Relationships.otherEnd(both) { null })

        // A resolving UID still wins, since that is the live name rather than a
        // copy taken whenever the row was written.
        assertEquals(
            Relationships.OtherEnd.Named("Ada"),
            Relationships.otherEnd(both) { "Ada" },
        )

        // A lookup that answers with blanks is a lookup that answered nothing.
        val uidOnly = jsonObj("type" to "sibling", "other" to "uid-byron")
        assertEquals(Relationships.OtherEnd.Unnamed, Relationships.otherEnd(uidOnly) { "  " })
    }

    @Test
    fun `an edit of a flipped row is written in the stored direction`() {
        // On screen it says Ada's child; the row lives on Byron's sheet, where
        // the same fact is Byron's parent.
        assertEquals("parent", Relationships.edit("child", "", flipped = true).string("type"))
        // Symmetric types read the same either way, which is the catalogue's
        // job and not a special case here.
        assertEquals("sibling", Relationships.edit("sibling", "", flipped = true).string("type"))
    }
}
