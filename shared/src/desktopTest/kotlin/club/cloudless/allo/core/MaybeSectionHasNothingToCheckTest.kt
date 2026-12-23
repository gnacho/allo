package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The maybe section only ever offers a card with nothing to check a name
 * against (#278).
 *
 * `import_section_maybe_hint` is the sentence somebody reads while deciding
 * whether two people are the same person, and the filter it describes used to
 * be about phones and emails while the sentence said numbers and addresses.
 * Measured before this, one card called `Carmen Ruiz` holding
 * `Calle Mayor 3, Madrid` and somebody from the phone of the same name living
 * in `Gran Via 1, Sevilla`:
 *
 *     name only                -> maybe
 *     name + ADR               -> maybe      <- with an address sitting there
 *     name + EMAIL             -> new
 *     name + TEL               -> new
 *     two empty, same name     -> new
 *
 * Nothing is written without a tap, which is not the point: the one sentence
 * somebody has while deciding was false in exactly the case where a glance at
 * the card would have answered it.
 */
class MaybeSectionHasNothingToCheckTest {
    private fun card(vararg lines: String) =
        "BEGIN:VCARD\r\nVERSION:3.0\r\n" + lines.joinToString("\r\n") + "\r\nEND:VCARD\r\n"

    private fun known(uid: String, vararg lines: String) =
        Import.Known(uid, VCard.parse(card("UID:$uid", *lines)))

    /** Somebody from the phone's address book, living somewhere else. */
    private fun fromPhone(name: String = "Carmen Ruiz") = Import.Person(
        id = "phone-1",
        name = name,
        addresses = listOf(Import.Address(listOf("", "", "Gran Via 1", "Sevilla", "", "41001", "ES"))),
    )

    private fun offer(vararg lines: String) =
        Import.plan(fromPhone(), listOf(known("a", "FN:Carmen Ruiz", *lines)))

    @Test
    fun `a guess is not one of the people importing everything includes`() {
        // Measured on a device before this: a card in the app with nothing on
        // it but the name `Diego Perez`, the same name with a number in the
        // phone, and one tap on **All** turned `Import 1` into `Import 2`
        // with both boxes ticked (#290). The list opens without the guesses
        // and the button used to tick them, which is the one write on this
        // screen that cannot fail safely - a stranger's number onto somebody
        // else's card, with nothing to undo it with.
        val guess = offer()
        assertTrue(guess.uncertain, "the scenario is a guess")
        assertFalse(guess.offeredByDefault, "and a guess waits to be agreed with")
    }

    @Test
    fun `everybody else is included, and somebody with nothing to add is not`() {
        val stranger = Import.plan(fromPhone(), emptyList())
        assertTrue(stranger.isNew)
        assertTrue(stranger.offeredByDefault, "nobody has to tap to copy somebody new")

        val evidence = Import.plan(
            Import.Person(
                id = "phone-1",
                name = "Carmen Ruiz",
                phones = listOf(Import.Entry("+34600111222")),
                note = "la vecina",
            ),
            listOf(known("a", "FN:Carmen Ruiz", "TEL:+34600111222")),
        )
        assertFalse(evidence.uncertain, "the number on the card is evidence, not a guess")
        assertTrue(evidence.offeredByDefault, "and there is a note to add")

        val nothing = Import.plan(
            Import.Person(id = "phone-1", name = "Carmen Ruiz", phones = listOf(Import.Entry("+34600111222"))),
            listOf(known("a", "FN:Carmen Ruiz", "TEL:+34600111222")),
        )
        assertTrue(nothing.isNoop, "already has everything the phone knows")
        assertFalse(nothing.offeredByDefault, "importing them would do nothing at all")
    }

    @Test
    fun `a card with only a name is offered as a maybe`() {
        val p = offer()
        assertEquals("a", p.match)
        assertTrue(p.uncertain, "a card with nothing in it is the case this is for")
    }

    @Test
    fun `a card with an address is not offered by name`() {
        val p = offer("ADR;TYPE=home:;;Calle Mayor 3;Madrid;;28013;ES")
        assertNull(p.match, "an address is something to check a name against")
    }

    @Test
    fun `a card with an address that happens to match is still not offered by name`() {
        // The same street as the phone's copy. A stronger match than the name
        // alone, and the sentence does not claim to find it: comparing
        // addresses as evidence *for* a match is its own change (#278). What
        // must not happen is proposing it as "nothing to check against".
        val p = Import.plan(
            fromPhone(),
            listOf(known("a", "FN:Carmen Ruiz", "ADR;TYPE=home:;;Gran Via 1;Sevilla;;41001;ES")),
        )
        assertNull(p.match)
    }

    @Test
    fun `a card with an email is not offered by name`() {
        assertNull(offer("EMAIL:carmen@example.org").match)
    }

    @Test
    fun `a card with a number is not offered by name`() {
        assertNull(offer("TEL:+34600111222").match)
    }

    @Test
    fun `a note, a birthday and a website are not things to check a name against`() {
        // None of them says who somebody is, so a card holding only these is
        // still a card with nothing to compare. Deliberate, and the sentence
        // does not have to list them because it is about what can be checked.
        for (line in listOf("NOTE:la vecina", "BDAY:1980-04-02", "URL:https://carmen.example")) {
            val p = offer(line)
            assertEquals("a", p.match, "$line should still be a maybe")
            assertTrue(p.uncertain, "$line should still be a maybe")
        }
    }

    @Test
    fun `two empty cards with the same name are nobody's match`() {
        val p = Import.plan(
            fromPhone(),
            listOf(known("a", "FN:Carmen Ruiz"), known("b", "FN:Carmen Ruiz")),
        )
        assertNull(p.match, "which of the two is the ambiguity this cannot resolve quietly")
    }

    @Test
    fun `a match on a number is still certain, not a maybe`() {
        val p = Import.plan(
            Import.Person(id = "phone-1", name = "Carmen Ruiz", phones = listOf(Import.Entry("+34600111222"))),
            listOf(known("a", "FN:Carmen Ruiz", "TEL:+34600111222")),
        )
        assertEquals("a", p.match)
        assertFalse(p.uncertain, "evidence, not a guess")
    }

    @Test
    fun `an address on the card does not stop a match the evidence makes`() {
        // The filter is only about the guess by name. Somebody whose number is
        // on the card is matched whatever else the card holds.
        val p = Import.plan(
            Import.Person(id = "phone-1", name = "Carmen Ruiz", phones = listOf(Import.Entry("+34600111222"))),
            listOf(known("a", "FN:Carmen Ruiz", "TEL:+34600111222", "ADR;TYPE=home:;;Calle Mayor 3;Madrid;;28013;ES")),
        )
        assertEquals("a", p.match)
        assertFalse(p.uncertain)
    }
}
