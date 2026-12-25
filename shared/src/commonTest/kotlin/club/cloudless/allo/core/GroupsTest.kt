package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Groups are the card's `CATEGORIES` (#337), which other clients write in more
 * than one shape. What matters most is the card nobody edits here: it has to
 * come back out exactly as it went in.
 */
class GroupsTest {
    private fun card(vararg lines: String): VCard =
        VCard.parse((listOf("BEGIN:VCARD", "VERSION:3.0", "UID:u", "FN:Quien Sea") + lines + "END:VCARD").joinToString("\r\n"))

    @Test
    fun `a card with no categories is in no group`() {
        assertEquals(emptyList(), Groups.of(card()))
    }

    @Test
    fun `a comma separated list is several groups, in the order written`() {
        assertEquals(listOf("Family", "Work", "Climbing"), Groups.of(card("CATEGORIES:Family,Work,Climbing")))
    }

    @Test
    fun `an escaped comma is part of the name`() {
        // `Friends\, old` is one group with a comma in it. Unescaping before
        // splitting made it two.
        assertEquals(listOf("Friends, old", "Work"), Groups.of(card("CATEGORIES:Friends\\, old,Work")))
    }

    @Test
    fun `a folded line is read whole`() {
        val text = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:u\r\nFN:X\r\nCATEGORIES:Family,Wo\r\n rk,Climbing\r\nEND:VCARD\r\n"
        assertEquals(listOf("Family", "Work", "Climbing"), Groups.of(VCard.parse(text)))
    }

    @Test
    fun `every categories line is read, not only the first`() {
        assertEquals(listOf("Family", "Work"), Groups.of(card("CATEGORIES:Family", "CATEGORIES:Work")))
    }

    @Test
    fun `a group and its parameters and item prefix are read alike`() {
        assertEquals(listOf("Family"), Groups.of(card("item1.CATEGORIES;CHARSET=UTF-8:Family")))
    }

    @Test
    fun `blank items and spaces around names are not groups`() {
        assertEquals(listOf("Family", "Work"), Groups.of(card("CATEGORIES: Family ,,Work,")))
        assertEquals(emptyList(), Groups.of(card("CATEGORIES:")))
    }

    @Test
    fun `two spellings of one group on a card are one, the first kept`() {
        assertEquals(listOf("Family"), Groups.of(card("CATEGORIES:Family,FAMILY", "CATEGORIES:family")))
    }

    @Test
    fun `capitals do not make a different group to filter by`() {
        assertTrue(Groups.has(card("CATEGORIES:family"), "Family"))
        assertTrue(Groups.has(card("CATEGORIES:FAMILIA"), "familia"))
        assertFalse(Groups.has(card("CATEGORIES:Work"), "Family"))
    }

    @Test
    fun `non ascii capitals are folded too`() {
        assertTrue(Groups.same("ÁNGELES", "ángeles"))
    }

    @Test
    fun `groups written here are read back, commas and all`() {
        val written = Groups.put(card(), listOf("Family", "Friends, old", "Work;Madrid"))
        assertEquals(listOf("Family", "Friends, old", "Work;Madrid"), Groups.of(VCard.parse(written.write())))
        assertTrue("CATEGORIES:Family,Friends\\, old,Work\\;Madrid\r\n" in written.write(), written.write())
    }

    @Test
    fun `the spelling somebody typed is kept`() {
        val written = Groups.put(card(), listOf("famIlia"))
        assertEquals(listOf("famIlia"), Groups.of(written))
    }

    @Test
    fun `putting the same groups leaves the card exactly as it was`() {
        // Two lines and odd spacing: rewriting them as one line would be a
        // change to a card nobody changed.
        val before = card("CATEGORIES:Family", "TEL:+34600111222", "CATEGORIES: Work")
        val text = before.write()
        val after = Groups.put(before, listOf("Family", "Work"))
        assertEquals(text, after.write())
    }

    @Test
    fun `everything else on the card survives a change of groups`() {
        val before = card(
            "TEL;TYPE=CELL:+34600111222",
            "item1.CATEGORIES;CHARSET=UTF-8:Family",
            "X-SOMETHING-ELSE:keep me\\, please",
            "NOTE:hola",
        )
        val lines = before.write().split("\r\n")
        val after = Groups.put(before, listOf("Family", "Work")).write().split("\r\n")
        // Same lines in the same places, only the groups one different, and
        // that one keeps its prefix and parameters.
        assertEquals(lines.size, after.size)
        for ((i, line) in lines.withIndex()) {
            if (line.contains("CATEGORIES")) assertEquals("item1.CATEGORIES;CHARSET=UTF-8:Family,Work", after[i])
            else assertEquals(line, after[i])
        }
    }

    @Test
    fun `several lines become one where the first was`() {
        val after = Groups.put(card("CATEGORIES:Family", "NOTE:x", "CATEGORIES:Work"), listOf("Work"))
        val text = after.write()
        assertEquals(1, Regex("CATEGORIES").findAll(text).count(), text)
        assertTrue(text.indexOf("CATEGORIES:Work") < text.indexOf("NOTE:x"), text)
    }

    @Test
    fun `no groups removes the line rather than writing an empty one`() {
        val after = Groups.put(card("CATEGORIES:Family"), emptyList())
        assertFalse("CATEGORIES" in after.write(), after.write())
        assertEquals(emptyList(), Groups.of(after))
    }

    @Test
    fun `a long list is folded and read back`() {
        val many = (1..20).map { "Grupo número $it" }
        val text = Groups.put(card(), many).write()
        assertTrue(text.split("\r\n").all { it.encodeToByteArray().size <= 75 }, text)
        assertEquals(many, Groups.of(VCard.parse(text)))
    }

    @Test
    fun `the groups of a book are each named once, in order`() {
        val cards = listOf(
            card("CATEGORIES:work,Family"),
            card("CATEGORIES:Work"),
            card(),
            card("CATEGORIES:climbing"),
        )
        assertEquals(listOf("climbing", "Family", "work"), Groups.inBook(cards))
    }
}
