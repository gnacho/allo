package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RhythmTest {
    private val now = 1_766_188_800L + 36_000
    private val today = CivilDate.ofEpochSecond(now)
    private val day = 86_400L

    private var n = 0
    private fun activity(uid: String, daysAgo: Long, vararg with: String) = Item(
        "L${++n}", "$n", Kind.ACTIVITY, "/b/", uid,
        jsonObj("happened_at" to now - daysAgo * day, "participants" to with.toList()), 0,
    )

    @Test
    fun `no rhythm draws nothing and an empty one draws that it is empty`() {
        assertEquals(Rhythm.State.None, Rhythm.of(null, now, now))
        assertEquals(Rhythm.State.Unknown, Rhythm.of(Cadence.MONTHLY, null, now))
    }

    @Test
    fun `the ring empties as the days go by`() {
        assertEquals(Rhythm.State.Within(0, 1f), Rhythm.of(Cadence.MONTHLY, now, now))
        assertEquals(Rhythm.State.Within(15, 0.5f), Rhythm.of(Cadence.MONTHLY, now - 15 * day, now))
        assertEquals(Rhythm.State.Within(30, 0f), Rhythm.of(Cadence.MONTHLY, now - 30 * day, now))
        // Written down as later today than it is now.
        assertEquals(Rhythm.State.Within(0, 1f), Rhythm.of(Cadence.MONTHLY, now + 3_600, now))
    }

    @Test
    fun `the ring turns on the day the home screen lists them`() {
        // Two answers to "is she late" is a list and a circle disagreeing on
        // the same screen.
        for (c in Cadence.entries) for (ago in listOf(0L, 1, 7, 8, 30, 31, 91, 92, 365, 366)) {
            val items = listOf(activity("ada", ago))
            val listed = Feed.overdue(items, listOf(Feed.Person("ada", "Ada", c)), now).isNotEmpty()
            val ring = Rhythm.of(c, Feed.lastActivity(items)["ada"], now) is Rhythm.State.Past
            assertEquals(listed, ring, "${c.wire}, $ago days")
        }
    }

    @Test
    fun `the strip has one mark a day, oldest first, and nothing past its edge`() {
        val items = listOf(activity("ada", 0), activity("ada", 73), activity("ada", 73), activity("ada", 400), activity("bo", 10))
        assertEquals(listOf(0.8f, 1f), Rhythm.marks(items, "ada", now))
    }

    @Test
    fun `a lunch somebody was a guest at is a mark on their strip`() {
        assertEquals(1, Rhythm.marks(listOf(activity("ada", 5, "ada", "bo")), "bo", now).size)
    }

    @Test
    fun `yesterday is a day ago whatever time it is now`() {
        for (back in listOf(0L, 1, 2, 40, 400)) {
            val on = today.plusDays(-back)
            val at = Rhythm.happenedOn(on, today, now)
            assertEquals(back, (now - at) / day)
            assertEquals(on, Rhythm.dayOf(at, today, now))
        }
    }

    private fun task(vararg f: Pair<String, Any?>) = Item("L${++n}", "$n", Kind.TASK, "/b/", "ada", jsonObj(*f), 0)

    @Test
    fun `the agenda has the tasks that are due and not the ones that are done`() {
        val due = { d: Long -> today.plusDays(d).toEpochDay() * day }
        val items = listOf(
            task("title" to "late", "due_at" to due(-2)),
            task("title" to "soon", "due_at" to due(3)),
            task("title" to "done", "due_at" to due(3), "completed_at" to now),
            task("title" to "undated"),
            task("title" to "far", "due_at" to due(60)),
        )
        val far = today.plusDays(60)
        val shown = Feed.agenda(items, emptyList(), today).map { (s, l) ->
            s to l.map { (it.what as Feed.Attention.Task).item.data.string("title") }
        }
        assertEquals(
            listOf(
                Feed.Section.Overdue to listOf("late"),
                Feed.Section.Week to listOf("soon"),
                Feed.Section.Month(far.year, far.month) to listOf("far"),
            ),
            shown,
        )
    }

    @Test
    fun `the agenda holds everything the upcoming list held`() {
        val people = listOf(Feed.Person("ada", "Ada", null, Triple(1980, 5, 17)), Feed.Person("bo", "Bo", null, Triple(null, today.month, today.day)))
        val listed = Feed.reminders(emptyList(), people, today).flatMap { it.second }.map { Feed.key(it) }
        val planned = Feed.agenda(emptyList(), people, today).flatMap { it.second }
        assertEquals(listed, planned.map { Feed.plannedKey(it.what) })
        assertTrue(planned.zipWithNext().all { (a, b) -> a.days <= b.days })
    }
}
