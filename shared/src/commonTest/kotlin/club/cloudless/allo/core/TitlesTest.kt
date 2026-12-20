package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * These are the rules that were only known to compile. #51 is the worked
 * example of what that costs: a relationship row showed the wrong thing for
 * months and nothing failed, because nothing was looking.
 */
class TitlesTest {
    private fun item(kind: Kind, vararg data: Pair<String, Any?>) =
        Item("i", null, kind, "b", "ana", jsonObj(*data), 0)

    private fun title(i: Item) = Titles.of(
        i,
        nameOf = { uid -> if (uid == "luis") "Luis Bravo" else null },
        slug = { "<$it>" },
        unknownEnd = "Alguien que no está en esta libreta",
        fallback = "(${i.kind.wire})",
    )

    @Test
    fun `each kind takes its name from its own field`() {
        assertEquals("Comida", title(item(Kind.ACTIVITY, "summary" to "Comida")))
        assertEquals("Alergias", title(item(Kind.NOTE, "title" to "Alergias")))
        assertEquals("Pagar", title(item(Kind.TASK, "title" to "Pagar")))
        assertEquals("Cumpleaños", title(item(Kind.DATE, "label" to "Cumpleaños")))
        assertEquals("Llamar", title(item(Kind.REMINDER, "label" to "Llamar")))
        assertEquals("Nube", title(item(Kind.PET, "name" to "Nube")))
        assertEquals("Bufanda", title(item(Kind.GIFT, "name" to "Bufanda")))
        assertEquals("La cena", title(item(Kind.DEBT, "reason" to "La cena")))
        assertEquals("Mudanza", title(item(Kind.LIFE_EVENT, "title" to "Mudanza")))
        assertEquals("Domingo", title(item(Kind.JOURNAL_ENTRY, "title" to "Domingo")))
    }

    @Test
    fun `a note with no title is called by its first line`() {
        // Somebody did write a title, just not in the title box.
        assertEquals("Al marisco", title(item(Kind.NOTE, "body" to "Al marisco\ny al polen")))
        assertEquals("Día tranquilo", title(item(Kind.JOURNAL_ENTRY, "body" to "Día tranquilo\ny poco más")))
    }

    @Test
    fun `a relationship is called by the person at the other end`() {
        assertEquals("Luis Bravo", title(item(Kind.RELATIONSHIP, "type" to "sibling", "other" to "luis")))
    }

    @Test
    fun `a relationship to a uid this phone cannot resolve says so, and does not fall back to the type`() {
        // This is #51 exactly. Showing "<sibling>" here makes the type read as
        // the subject of the row: it says she has a sibling without saying who,
        // while looking like it has answered.
        val row = item(Kind.RELATIONSHIP, "type" to "sibling", "other" to "se-fue")
        assertEquals("Alguien que no está en esta libreta", title(row))
    }

    @Test
    fun `a relationship with free text instead of a uid uses the text`() {
        assertEquals("Su hermana", title(item(Kind.RELATIONSHIP, "type" to "sibling", "other_name" to "Su hermana")))
    }

    @Test
    fun `a relationship with no other end at all is called by its type`() {
        // The server refuses this, so it only arrives on a broken row - and
        // there the type is all there is.
        assertEquals("<sibling>", title(item(Kind.RELATIONSHIP, "type" to "sibling")))
    }

    @Test
    fun `a row with an empty title falls back to its type, not to nothing`() {
        assertEquals("<meeting>", title(item(Kind.ACTIVITY, "summary" to "", "kind" to "meeting")))
        assertEquals("<birthday>", title(item(Kind.DATE, "label" to "", "kind" to "birthday")))
        assertEquals("<moved>", title(item(Kind.LIFE_EVENT, "type" to "moved")))
    }

    @Test
    fun `a nameless pet or gift is not called by the word written next to it`() {
        // Both show their type on the line underneath, on the sheet and in the
        // export, so borrowing it for the title says one word twice: "Gato"
        // over "Gato · siamés". The kind is the duller answer and the right
        // one.
        assertEquals("(pet)", title(item(Kind.PET, "name" to "", "species" to "cat")))
        assertEquals("(gift)", title(item(Kind.GIFT, "status" to "idea")))
    }

    @Test
    fun `a row with nothing at all is called by its kind`() {
        assertEquals("(task)", title(item(Kind.TASK)))
        assertEquals("(note)", title(item(Kind.NOTE)))
        assertEquals("(debt)", title(item(Kind.DEBT)))
    }

    @Test
    fun `a title made only of spaces counts as no title`() {
        assertEquals("<meeting>", title(item(Kind.ACTIVITY, "summary" to "   ", "kind" to "meeting")))
    }

    @Test
    fun `an event date shows what is known and not a day it does not have`() {
        // "They moved, month unknown, in 2011" is a normal thing to record, and
        // padding it to 1 January 2011 reads as a date somebody gave.
        assertEquals(Titles.EventDate.None, Titles.eventDate(null))
        assertEquals(Titles.EventDate.None, Titles.eventDate(jsonObj("month" to 5L)))
        assertEquals(Titles.EventDate.Year(2011), Titles.eventDate(jsonObj("year" to 2011L)))
        assertEquals(Titles.EventDate.MonthYear(5, 2011), Titles.eventDate(jsonObj("year" to 2011L, "month" to 5L)))
        assertEquals(
            Titles.EventDate.DayMonthYear(9, 5, 2011),
            Titles.eventDate(jsonObj("year" to 2011L, "month" to 5L, "day" to 9L)),
        )
    }
}
