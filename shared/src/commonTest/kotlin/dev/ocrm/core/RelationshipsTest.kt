package dev.ocrm.core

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
}
