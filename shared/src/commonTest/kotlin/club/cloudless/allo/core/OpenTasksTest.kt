package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The list behind the home screen's "Open tasks" number (#186).
 *
 * Measured on a device before it existed: the three counters on the home
 * screen are all `Card(onClick = …)`, so all three take the tap and tell a
 * screen reader they are buttons, and the third was handed `{}`. Tapping it
 * stayed on Home. There was nowhere to go: `Feed.UPCOMING_KINDS` is reminders
 * and dates, so the Upcoming tab never showed tasks, and `Feed.attention`
 * picks up a task only when it has a due date inside a week. A task due in
 * three weeks, or with no date at all, was counted on the home screen and
 * visible nowhere but inside its person's sheet.
 *
 * The counting and the listing go through this one function, for the reason
 * #112 gave for notes and #180 for people: a number that disagrees with the
 * list it is a door to is worse than either being wrong on its own.
 */
class OpenTasksTest {
    private var n = 0
    private fun task(vararg f: Pair<String, Any?>) =
        Item("L${++n}", "$n", Kind.TASK, "/b/", "ada", jsonObj(*f), 0)

    private val day = 86_400L
    private val now = 1_766_188_800L

    private fun titles(items: List<Item>) = Feed.openTasks(items).map { it.data.string("title") }

    @Test
    fun `a task that has been ticked off is not open`() {
        val done = task("title" to "sent", "completed_at" to now)
        val open = task("title" to "to send")

        assertEquals(listOf("to send"), titles(listOf(done, open)))
    }

    @Test
    fun `a task with no due date is open, which is the half nothing else showed`() {
        // Neither the Upcoming tab nor the attention list has ever had a view
        // of this one, and it was already being counted.
        assertEquals(listOf("ring the vet"), titles(listOf(task("title" to "ring the vet"))))
    }

    @Test
    fun `a task due in three weeks is open too`() {
        // `attention` stops at seven days on purpose - it is a list of what is
        // happening now - so this is the other task that was counted and
        // could not be seen.
        val far = task("title" to "renew the passport", "due_at" to now + 21 * day)
        assertEquals(listOf("renew the passport"), titles(listOf(far)))
    }

    @Test
    fun `the soonest thing is first and the undated ones follow`() {
        val later = task("title" to "later", "due_at" to now + 10 * day)
        val soon = task("title" to "soon", "due_at" to now + day)
        val overdue = task("title" to "overdue", "due_at" to now - 5 * day)
        val undated = task("title" to "someday", "created_at" to now - 100 * day)
        val writtenToday = task("title" to "today's thought", "created_at" to now)

        assertEquals(
            listOf("overdue", "soon", "later", "today's thought", "someday"),
            titles(listOf(later, undated, overdue, writtenToday, soon)),
            "dated ones first because they are the ones that can be late, newest undated next",
        )
    }

    @Test
    fun `two tasks due the same day keep a settled order`() {
        // Otherwise the list reshuffles itself between two draws of the same
        // data, which looks like rows appearing and disappearing.
        val a = task("title" to "a", "due_at" to now + day)
        val b = task("title" to "b", "due_at" to now + day)

        assertEquals(titles(listOf(a, b)), titles(listOf(b, a)))
    }

    @Test
    fun `an undated task with no created_at still has a place`() {
        // Rows arrive from other clients and from older versions of this one.
        // Dropping one because a field is missing would lose somebody's task.
        val nothing = task("title" to "no dates at all")
        val dated = task("title" to "written today", "created_at" to now)

        assertEquals(listOf("written today", "no dates at all"), titles(listOf(nothing, dated)))
    }

    @Test
    fun `nothing but tasks`() {
        val note = Item("LN", "n", Kind.NOTE, "/b/", "ada", jsonObj("body" to "hello"), 0)
        val reminder = Item("LR", "r", Kind.REMINDER, "/b/", "ada", jsonObj("label" to "call"), 0)

        assertEquals(emptyList(), Feed.openTasks(listOf(note, reminder)))
    }

    @Test
    fun `which book a task is in is not part of the question`() {
        // The number on the home screen is read across books, so the list it
        // opens has to be as well, or tapping a 2 would show one row.
        val work = Item("LW", "w", Kind.TASK, "/carddav/u/work/", "ada", jsonObj("title" to "work"), 0)
        val family = Item("LF", "f", Kind.TASK, "/carddav/u/family/", "bea", jsonObj("title" to "family"), 0)

        assertEquals(2, Feed.openTasks(listOf(work, family)).size)
    }

    @Test
    fun `nobody has anything to do`() {
        assertEquals(emptyList(), Feed.openTasks(emptyList()))
        assertEquals(emptyList(), Feed.openTasks(listOf(task("title" to "done", "completed_at" to now))))
    }
}
