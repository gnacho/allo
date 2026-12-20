package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The two ways this feature can go wrong are filing something under the wrong
 * person and filing something that never happened. Both are tested here; the
 * Android side is left with nothing to decide.
 */
class CallsTest {
    private val cards = listOf(
        Calls.Card("ana", listOf("+34 600 123 456")),
        Calls.Card("luis", listOf("600987654", "+34 91 123 45 67")),
    )

    private fun item(kind: Kind, vararg data: Pair<String, Any?>) =
        Item("i${data.hashCode()}", null, kind, "b", "ana", jsonObj(*data), 0)

    @Test
    fun `a number is matched however it was written`() {
        // The same phone number in four of the shapes an address book holds
        // them in. This is `Import.sameNumber`'s job; what is checked here is
        // that it is actually being asked.
        for (n in listOf("+34600123456", "600123456", "0034 600 12 34 56", "600 123 456")) {
            assertEquals("ana", Calls.match(n, cards), n)
        }
    }

    @Test
    fun `a stranger is nobody`() {
        assertNull(Calls.match("+34611000111", cards))
        assertNull(Calls.match("", cards))
    }

    @Test
    fun `a number two people share is nobody, rather than a guess`() {
        // A couple with one landline. Filing the call under whoever sorted
        // first would be a quiet lie about somebody's family.
        val shared = listOf(
            Calls.Card("ana", listOf("911234567")),
            Calls.Card("luis", listOf("+34 911 23 45 67")),
        )
        assertNull(Calls.match("911234567", shared))
    }

    @Test
    fun `a call that happened is worth writing down`() {
        assertTrue(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.INCOMING, 95, 1_700_000_000)))
        assertTrue(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.OUTGOING, 4, 1_700_000_000)))
    }

    @Test
    fun `a call that did not happen is not`() {
        // Nothing was said, so there is nothing to record as having been said.
        assertFalse(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.MISSED, 0, 1)))
        assertFalse(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.OUTGOING, 0, 1)))
        assertFalse(Calls.worthRecording(Calls.Call("", Calls.Direction.INCOMING, 60, 1)))
    }

    @Test
    fun `the record says when the call was, not when it was filed`() {
        // Tapping the notification the next morning must not move the call to
        // the next morning.
        val call = Calls.Call("600123456", Calls.Direction.INCOMING, 60, 1_700_000_000)
        val row = Calls.record(call, "Llamada de 1 min")
        assertEquals("call", row.string("kind"))
        assertEquals("Llamada de 1 min", row.string("summary"))
        assertEquals(1_700_000_000, row.long("happened_at"))
    }

    @Test
    fun `the briefing counts the days since the last time`() {
        val today = CivilDate.ofEpochDay(20_000)
        val tenDaysAgo = CivilDate.ofEpochDay(19_990).toEpochDay() * 86_400 + 3_600
        val brief = Calls.brief(
            listOf(item(Kind.ACTIVITY, "happened_at" to tenDaysAgo, "summary" to "Comida")),
            today,
        )
        assertEquals(10, brief.daysSinceLast)
        assertEquals("Comida", brief.lastSummary)
        assertFalse(brief.empty)
    }

    @Test
    fun `the briefing takes the most recent of several`() {
        val today = CivilDate.ofEpochDay(20_000)
        fun at(day: Long) = CivilDate.ofEpochDay(day).toEpochDay() * 86_400
        val brief = Calls.brief(
            listOf(
                item(Kind.ACTIVITY, "happened_at" to at(19_900), "summary" to "Vieja"),
                item(Kind.ACTIVITY, "happened_at" to at(19_998), "summary" to "Reciente"),
                item(Kind.NOTE, "title" to "una nota"),
            ),
            today,
        )
        assertEquals(2, brief.daysSinceLast)
        assertEquals("Reciente", brief.lastSummary)
    }

    @Test
    fun `the briefing counts what is due with the same rule as the notification`() {
        // Including a birthday: being told it is their birthday while the
        // phone is ringing is most of the value of this whole feature.
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(
            listOf(
                item(Kind.REMINDER, "label" to "Llamar", "next_at" to CivilDate.ofEpochDay(19_999).toEpochDay() * 86_400),
                item(Kind.TASK, "title" to "Devolver el libro", "due_at" to CivilDate.ofEpochDay(20_000).toEpochDay() * 86_400),
            ),
            today,
        )
        assertEquals(2, brief.due)
        assertEquals(Notify.due(
            listOf(
                item(Kind.REMINDER, "label" to "Llamar", "next_at" to CivilDate.ofEpochDay(19_999).toEpochDay() * 86_400),
                item(Kind.TASK, "title" to "Devolver el libro", "due_at" to CivilDate.ofEpochDay(20_000).toEpochDay() * 86_400),
            ),
            today,
        ).size, brief.due)
    }

    @Test
    fun `somebody with nothing on their card gets no briefing`() {
        // Rather than a notification that says nothing, which is worse than no
        // notification at all.
        val brief = Calls.brief(emptyList(), CivilDate.ofEpochDay(20_000))
        assertTrue(brief.empty)
        assertNull(brief.daysSinceLast)
        assertEquals(0, brief.due)
    }
}
