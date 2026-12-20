package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The catalogue is a copy of the server's, so what is tested is what a copy
 * gets wrong on its own: a group that is not a group, a slug listed twice, and
 * rules that drift from the ones that refuse the row.
 */
class LifeEventsTest {
    private val someone = listOf(LifeEvents.Participant("uid-a", null, null))

    @Test
    fun `every type belongs to a group that is offered`() {
        for (t in LifeEvents.catalogue) {
            assertTrue(t.group in LifeEvents.groups, "${t.slug} is in group ${t.group}, which no picker shows")
        }
    }

    @Test
    fun `the catalogue is the server's, grouped in its order`() {
        // Eighteen entries is the server's whole list; a copy that grew or
        // shrank is a picker that offers what the server refuses, or hides
        // what it accepts.
        assertEquals(18, LifeEvents.catalogue.size)
        assertEquals(LifeEvents.catalogue.size, LifeEvents.catalogue.map { it.slug }.distinct().size)
        val order = LifeEvents.catalogue.map { LifeEvents.groups.indexOf(it.group) }
        assertEquals(order.sorted(), order, "the groups are not in the served order")
        for (g in LifeEvents.groups) {
            val slugs = LifeEvents.catalogue.filter { it.group == g }.map { it.slug }
            assertEquals(slugs.sorted(), slugs, "group $g is not alphabetical by slug")
        }
    }

    @Test
    fun `an unknown type is refused and still readable`() {
        assertEquals(LifeEvents.Problem.UNKNOWN_TYPE, LifeEvents.check("wedding", 2020, null, null, someone))
        // Not hidden, though: a phone older than its server has to let somebody
        // read and delete what they recorded.
        assertEquals("📌", LifeEvents.emojiOf("wedding"))
        assertEquals("💍", LifeEvents.emojiOf("married"))
    }

    @Test
    fun `an event needs the year it happened`() {
        assertEquals(LifeEvents.Problem.NO_YEAR, LifeEvents.check("moved", null, null, null, someone))
        assertEquals(LifeEvents.Problem.NO_YEAR, LifeEvents.check("moved", 0, null, null, someone))
        assertNull(LifeEvents.check("moved", 1998, null, null, someone))
    }

    @Test
    fun `a day with no month is not a date`() {
        assertEquals(LifeEvents.Problem.DAY_WITHOUT_MONTH, LifeEvents.check("trip", 2020, null, 14, someone))
        assertEquals(LifeEvents.Problem.BAD_DATE, LifeEvents.check("trip", 2021, 2, 29, someone))
        // 2020 is a leap year, so the same day is a date.
        assertNull(LifeEvents.check("trip", 2020, 2, 29, someone))
    }

    @Test
    fun `an event nobody was at is refused`() {
        // The server refuses it because such a row belongs to no sheet and can
        // be reached only by its id.
        assertEquals(LifeEvents.Problem.NO_PARTICIPANTS, LifeEvents.check("married", 2010, 6, 5, emptyList()))
    }

    @Test
    fun `a participant is a contact or a name, never both or neither`() {
        val both = listOf(LifeEvents.Participant("uid-a", "Alex", null))
        val neither = listOf(LifeEvents.Participant("  ", "", "best man"))
        val twice = listOf(LifeEvents.Participant("uid-a", null, null), LifeEvents.Participant("uid-a", null, "bride"))
        assertEquals(LifeEvents.Problem.PARTICIPANT_BOTH_ENDS, LifeEvents.check("married", 2010, null, null, both))
        assertEquals(LifeEvents.Problem.PARTICIPANT_WITHOUT_END, LifeEvents.check("married", 2010, null, null, neither))
        assertEquals(LifeEvents.Problem.PARTICIPANT_TWICE, LifeEvents.check("married", 2010, null, null, twice))
        // Two guests recorded as names are two guests: the server's duplicate
        // rule only looks at contacts.
        val names = listOf(LifeEvents.Participant(null, "Alex", null), LifeEvents.Participant(null, "Alex", null))
        assertNull(LifeEvents.check("married", 2010, null, null, names))
    }

    @Test
    fun `the input leaves out what was not filled in`() {
        val onlyYear = LifeEvents.input("moved", 1998, null, null, "  ", "", "  ", someone)
        assertEquals(setOf("type", "date", "participants"), onlyYear.fields.keys)
        assertEquals(setOf("year"), onlyYear.obj("date")!!.fields.keys)
        assertEquals(1998L, onlyYear.obj("date")!!.long("year"))

        val full = LifeEvents.input(
            "married", 2010, 6, 5, " Wedding ", " Seville ", " a good day ",
            listOf(LifeEvents.Participant("uid-a", null, " groom "), LifeEvents.Participant(null, " Alex ", null)),
        )
        assertEquals(listOf("year", "month", "day"), full.obj("date")!!.fields.keys.toList())
        assertEquals("Wedding", full.string("title"))
        assertEquals("Seville", full.string("place"))
        assertEquals("a good day", full.string("description"))
        val people = LifeEvents.participantsOf(full)
        assertEquals(listOf("uid-a", null), people.map { it.contact })
        assertEquals(listOf(null, "Alex"), people.map { it.name })
        assertEquals("groom", people[0].role)
        // A day without its month never goes out, even if one is on screen.
        assertNull(LifeEvents.input("trip", 2020, null, 14, "", "", "", someone).obj("date")!!.long("day"))
    }

    @Test
    fun `an event is filed under the day it happened`() {
        val data = LifeEvents.input("married", 2010, 6, 5, "", "", "", someone)
        assertEquals(CivilDate(2010, 6, 5).toEpochDay() * 86_400L, LifeEvents.happenedAt(data))
        // A month or a day nobody gave counts as the first, which is the
        // server's own sort key and not a claim about the date.
        assertEquals(CivilDate(1998, 1, 1).toEpochDay() * 86_400L, LifeEvents.happenedAt(LifeEvents.input("moved", 1998, null, null, "", "", "", someone)))
        assertNull(LifeEvents.happenedAt(jsonObj("type" to "moved")))
    }

    @Test
    fun `when is typed as much of it as is remembered`() {
        assertEquals(Triple(1998, null, null), LifeEvents.parseWhen(" 1998 "))
        assertEquals(Triple(1998, 6, null), LifeEvents.parseWhen("6/1998"))
        assertEquals(Triple(1998, 6, null), LifeEvents.parseWhen("1998-06"))
        assertEquals(Triple(1998, 6, 5), LifeEvents.parseWhen("5/6/1998"))
        assertEquals(Triple(1998, 6, 5), LifeEvents.parseWhen("1998-06-05"))
        // Not dates: a day that does not exist, a month that is not one, and
        // the American order, which here would silently file May as the 5th.
        assertNull(LifeEvents.parseWhen("30/2/2020"))
        assertNull(LifeEvents.parseWhen("13/2020"))
        assertNull(LifeEvents.parseWhen("1998/06/05"))
        assertNull(LifeEvents.parseWhen(""))
        assertNull(LifeEvents.parseWhen("last summer"))
    }

    @Test
    fun `an event knows who was at it`() {
        val data = LifeEvents.input("married", 2010, null, null, "", "", "", listOf(
            LifeEvents.Participant("uid-a", null, null), LifeEvents.Participant(null, "Alex", null),
        ))
        assertTrue(LifeEvents.involves(data, "uid-a"))
        // A guest with no sheet is not a sheet: there is nobody to show it to.
        assertEquals(false, LifeEvents.involves(data, "Alex"))
        assertEquals(false, LifeEvents.involves(data, "uid-b"))
    }
}
