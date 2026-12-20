package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The tabs on a person's card used to sort themselves, and one of them threw
 * `ClassCastException: Integer cannot be cast to Long` as soon as it held a
 * reminder next to anything else. Nothing caught it: the rules were tested,
 * the sorting was not.
 */
class TabOrderTest {
    private val today = CivilDate(2026, 12, 20)
    private var n = 0
    private fun item(kind: Kind, vararg f: Pair<String, Any?>) =
        Item("L${++n}", n.toLong(), kind, "/b/", "ada", jsonObj(*f), 0)

    private fun day(d: CivilDate) = d.toEpochDay() * 86_400

    @Test
    fun `the dates tab holds reminders next to important dates`() {
        // Exactly what the Dates tab is: Kind.DATE and Kind.REMINDER together.
        // A birthday takes one branch of the comparator and a reminder takes
        // the other, which is the whole bug.
        val birthday = item(Kind.DATE, "label" to "Ada turns old", "kind" to "birthday", "month" to 12, "day" to 20)
        val reminder = item(Kind.REMINDER, "label" to "Water the plants", "next_at" to day(today))

        val shown = Feed.inOrder(listOf(birthday, reminder))

        assertEquals(2, shown.size)
        // The date already happened, the reminder is still pending.
        assertEquals(listOf(birthday.localId, reminder.localId), shown.map { it.localId })
    }

    @Test
    fun `pending reminders come soonest first`() {
        val late = item(Kind.REMINDER, "next_at" to day(today.plusDays(-2)))
        val soon = item(Kind.REMINDER, "next_at" to day(today))
        val far = item(Kind.REMINDER, "next_at" to day(today.plusDays(30)))
        // One that has run its course has no next date, and belongs last rather
        // than first, which is what Long.MAX_VALUE buys.
        val done = item(Kind.REMINDER, "next_at" to null)

        val shown = Feed.inOrder(listOf(far, done, soon, late))

        assertEquals(listOf(late.localId, soon.localId, far.localId, done.localId), shown.map { it.localId })
    }

    @Test
    fun `things that happened read newest first`() {
        val older = item(Kind.ACTIVITY, "happened_at" to day(today.plusDays(-9)))
        val newer = item(Kind.ACTIVITY, "happened_at" to day(today.plusDays(-1)))
        // A note has no date of its own, so it falls back to when it was made.
        val note = item(Kind.NOTE, "created_at" to day(today.plusDays(-4)))

        val shown = Feed.inOrder(listOf(older, note, newer))

        assertEquals(listOf(newer.localId, note.localId, older.localId), shown.map { it.localId })
    }
}
