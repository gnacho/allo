package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NotifyTest {
    private val today = CivilDate(2026, 12, 20)
    private var n = 0
    private fun item(kind: Kind, contact: String?, vararg f: Pair<String, Any?>) =
        Item("L${++n}", "$n", kind, "/b/", contact, jsonObj(*f), 0)

    private fun day(d: CivilDate) = d.toEpochDay() * 86_400

    @Test
    fun `announces only what is due today or already late`() {
        val items = listOf(
            item(Kind.REMINDER, "a", "label" to "Call the dentist", "next_at" to day(today.plusDays(3))),
            item(Kind.REMINDER, "a", "label" to "Water the plants", "next_at" to day(today)),
            item(Kind.REMINDER, "b", "label" to "Pay the rent", "next_at" to day(today.plusDays(-2))),
            // A reminder that has run its course has no next date at all.
            item(Kind.REMINDER, "b", "label" to "Finished", "next_at" to null),
            item(Kind.TASK, "c", "title" to "Send the photos", "due_at" to day(today)),
            item(Kind.TASK, "c", "title" to "Next week", "due_at" to day(today.plusDays(4))),
            item(Kind.TASK, "c", "title" to "Already done", "due_at" to day(today), "completed_at" to 1),
            // A task without a due date is a wish, not an appointment.
            item(Kind.TASK, "c", "title" to "Someday"),
            item(Kind.NOTE, "a", "body" to "not a thing that happens on a day"),
        )

        val due = Notify.due(items, emptyList(), today)

        // Overdue first, then today's, and nothing from the future.
        assertEquals(listOf("Pay the rent", "Water the plants", "Send the photos"), due.map { it.label })
        assertEquals(-2L, due.first().days)
    }

    @Test
    fun `anniversaries are announced on the day and not after`() {
        val items = listOf(
            item(Kind.DATE, "a", "label" to "Ada", "kind" to "birthday", "year" to 1815, "month" to 12, "day" to 20),
            item(Kind.DATE, "b", "label" to "Wedding", "kind" to "anniversary", "month" to 12, "day" to 19),
            item(Kind.DATE, "c", "label" to "Tomorrow", "kind" to "birthday", "month" to 12, "day" to 21),
        )

        val due = Notify.due(items, emptyList(), today)

        assertEquals(listOf("Ada"), due.map { it.label })
        assertEquals("birthday", due.single().dateKind)
        // Yesterday's is not announced late: a birthday is not an overdue
        // task, and a phone switched off for a week must not come back with
        // every date of the year.
        assertTrue(Notify.due(items, emptyList(), today.plusDays(1)).none { it.label == "Ada" })
    }

    @Test
    fun `the next run is always in the future`() {
        // Before the hour: later today.
        assertEquals(120L, Notify.minutesUntil(9, 7 * 60))
        // After it: tomorrow, not a negative delay.
        assertEquals(23 * 60L, Notify.minutesUntil(9, 10 * 60))
        // On the hour exactly: tomorrow, because a job that re-books itself at
        // zero minutes runs twice and announces everything again.
        assertEquals(24 * 60L, Notify.minutesUntil(9, 9 * 60))
        assertEquals(1L, Notify.minutesUntil(9, 9 * 60 - 1))
    }

    @Test
    fun `a 29 February birthday is announced in ordinary years`() {
        val leapling = listOf(item(Kind.DATE, "a", "label" to "Leapling", "kind" to "birthday", "year" to 2000, "month" to 2, "day" to 29))

        // 2027 has no 29 February, so the server's own rule puts it on the 28th.
        assertEquals(listOf("Leapling"), Notify.due(leapling, emptyList(), CivilDate(2027, 2, 28)).map { it.label })
        assertTrue(Notify.due(leapling, emptyList(), CivilDate(2027, 3, 1)).isEmpty())
        // And in a leap year it stays on its own day.
        assertTrue(Notify.due(leapling, emptyList(), CivilDate(2028, 2, 28)).isEmpty())
        assertEquals(listOf("Leapling"), Notify.due(leapling, emptyList(), CivilDate(2028, 2, 29)).map { it.label })
    }
}
