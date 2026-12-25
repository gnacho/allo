package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * What goes on the home-screen widget, and how much of it (#335).
 *
 * The widget is drawn by the launcher, out of reach of any test, so what it
 * says is decided here and the Android half only writes it out.
 */
class WidgetTest {
    private val now = 1_800_000_000L
    private val today = CivilDate.ofEpochSecond(now)
    private fun daysAgo(n: Long) = now - n * 86_400L
    private fun inDays(n: Long) = today.plusDays(n).toEpochDay() * 86_400L + 43_200L

    private var n = 0
    private fun item(kind: Kind, contact: String?, vararg f: Pair<String, Any?>) =
        Item("L${++n}", "$n", kind, "/b/", contact, jsonObj(*f), 0)

    private fun person(uid: String, cadence: Cadence? = null, birthday: Triple<Int?, Int, Int>? = null) =
        Feed.Person(uid, uid.replaceFirstChar { it.uppercase() }, cadence, birthday)

    private fun activity(uid: String, at: Long) = item(Kind.ACTIVITY, uid, "summary" to "x", "happened_at" to at)

    /** A book with a bit of everything the home screen shows, and things it does not. */
    private val people = listOf(
        person("ana", Cadence.MONTHLY),
        person("luis", Cadence.WEEKLY),
        person("eva", birthday = Triple(1990, today.plusDays(2).month, today.plusDays(2).day)),
        person("fontanero"),
    )
    private val items = listOf(
        activity("ana", daysAgo(90)),
        activity("fontanero", daysAgo(3000)),
        item(Kind.REMINDER, "ana", "label" to "Call about the flat", "next_at" to inDays(1)),
        item(Kind.REMINDER, "luis", "label" to "", "next_at" to inDays(-2)),
        item(Kind.TASK, null, "title" to "Book the table", "due_at" to inDays(3)),
        // Out of the week, so off the home screen and off the widget.
        item(Kind.TASK, null, "title" to "Renew passport", "due_at" to inDays(40)),
        item(Kind.TASK, null, "title" to "Done already", "due_at" to inDays(1), "completed_at" to now),
    )

    private fun attention() = Feed.attention(items, people, today, now)

    @Test
    fun `with room for everything it lists exactly what the home screen lists`() {
        val home = attention()
        val view = assertIs<Widget.View.Open>(Widget.view(locked = false, rows = Widget.MAX_ROWS) { home })
        assertEquals(home.filter { it !is Feed.Attention.Stale }.map { Widget.line(it).key }, view.coming.map { it.key })
        assertEquals(home.filterIsInstance<Feed.Attention.Stale>().map { it.person.uid }, view.quiet.map { it.key })
        assertEquals(0, view.hidden)
        // And what that is, spelled out, so the line above cannot pass by both
        // sides being empty.
        assertEquals(listOf(-2L, 1L, 2L, 3L), view.coming.map { it.days })
        assertEquals(listOf(Widget.What.REMINDER, Widget.What.REMINDER, Widget.What.BIRTHDAY, Widget.What.TASK), view.coming.map { it.what })
        assertEquals(listOf("luis", "ana"), view.quiet.map { it.uid })
    }

    @Test
    fun `a locked app is not even read`() {
        var read = false
        val view = Widget.view(locked = true, rows = 4) { read = true; attention() }
        assertEquals(Widget.View.Locked, view)
        assertTrue(!read, "the rows of a locked app were loaded for a widget that may not show them")
    }

    @Test
    fun `the rows say what the home screen says about them`() {
        val lines = attention().map(Widget::line).associateBy { it.uid to it.what }
        // A label somebody wrote is the title; a blank one is left blank for
        // the caller to name the kind, as the home screen does.
        assertEquals("Call about the flat", lines.getValue("ana" to Widget.What.REMINDER).label)
        assertEquals("", lines.getValue("luis" to Widget.What.REMINDER).label)
        assertEquals("", lines.getValue("eva" to Widget.What.BIRTHDAY).label)
        assertEquals("Ana", lines.getValue("ana" to Widget.What.QUIET).label)
        assertEquals(90L, lines.getValue("ana" to Widget.What.QUIET).days)
        // A rhythm and nothing logged is not zero days.
        assertEquals(null, lines.getValue("luis" to Widget.What.QUIET).days)
    }

    @Test
    fun `nothing to say is the home screen's all caught up`() {
        val view = assertIs<Widget.View.Open>(Widget.view(false, 4) { Feed.attention(emptyList(), listOf(person("x")), today, now) })
        assertTrue(view.clear)
    }

    @Test
    fun `a short widget keeps room for people and says how many did not fit`() {
        val view = assertIs<Widget.View.Open>(Widget.view(false, rows = 2) { attention() })
        assertEquals(1, view.coming.size)
        assertEquals(1, view.quiet.size)
        assertEquals(4, view.hidden)
        // The ones that stay are the first of each list, not any two.
        assertEquals(-2L, view.coming.single().days)
        assertEquals("luis", view.quiet.single().uid)
    }

    @Test
    fun `the rows are shared out so neither list crowds the other off`() {
        assertEquals(2 to 2, Widget.split(coming = 10, quiet = 10, rows = 4))
        assertEquals(3 to 2, Widget.split(coming = 10, quiet = 10, rows = 5))
        // Room one list does not need goes to the other, both ways.
        assertEquals(1 to 3, Widget.split(coming = 1, quiet = 10, rows = 4))
        assertEquals(3 to 1, Widget.split(coming = 10, quiet = 1, rows = 4))
        assertEquals(0 to 4, Widget.split(coming = 0, quiet = 10, rows = 4))
        assertEquals(4 to 0, Widget.split(coming = 10, quiet = 0, rows = 4))
        assertEquals(2 to 1, Widget.split(coming = 2, quiet = 1, rows = 8))
        // One row and both lists: what is coming, the odd one.
        assertEquals(1 to 0, Widget.split(coming = 3, quiet = 3, rows = 1))
    }

    @Test
    fun `the widget never holds more people than the home screen does`() {
        // The home screen takes five. A widget listing a sixth would be naming
        // somebody the app itself does not, on a tall enough launcher.
        val many = (1..9).map { person("p$it", Cadence.WEEKLY) }
        val logged = many.map { activity(it.uid, daysAgo(30)) }
        val view = assertIs<Widget.View.Open>(Widget.view(false, Widget.MAX_ROWS) { Feed.attention(logged, many, today, now) })
        assertEquals(5, view.quiet.size)
        assertEquals(0, view.hidden)
    }

    @Test
    fun `how many rows fit follows the height, within bounds`() {
        assertEquals(1, Widget.rows(0))
        assertEquals(1, Widget.rows(110))
        assertEquals(4, Widget.rows(190))
        assertEquals(Widget.MAX_ROWS, Widget.rows(2000))
    }
}
