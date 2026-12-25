package club.cloudless.allo.app

import club.cloudless.allo.core.Json
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Share
import club.cloudless.allo.core.jsonObj

/**
 * The back stack as text, so it can outlive the activity that holds it.
 *
 * [Navigator] is a plain object owned by the activity, and Android recreates
 * the activity on any configuration change it was not told to handle:
 * rotating the phone, switching light and dark, changing the system font
 * size. Rebuilt from scratch, the stack starts at `Home` again - so whatever
 * was open was lost, together with anything half typed on it, without a word.
 *
 * Written as JSON rather than as a format of its own: the reader and writer
 * already exist in `core` and are already tested, and a saved stack is
 * exactly the kind of thing that has to survive the version that wrote it.
 *
 * Two rules make it survivable:
 *
 * - A screen this version does not recognise is dropped, not an error. A
 *   stack saved by a newer build, or naming a screen since removed, still
 *   restores the parts it can.
 * - The result is never empty. A stack with nothing in it has no `current`,
 *   and an app that cannot answer "what am I showing" is worse than an app
 *   that went back to the home screen.
 */
object ScreenState {
    private const val NAME = "s"
    private const val ARG = "v"
    private const val BODY = "b"

    private fun name(s: Screen): String = when (s) {
        Screen.Home -> "home"
        Screen.People -> "people"
        Screen.Upcoming -> "upcoming"
        Screen.More -> "more"
        Screen.Pets -> "pets"
        Screen.Tasks -> "tasks"
        Screen.Journal -> "journal"
        Screen.Sync -> "sync"
        Screen.Refused -> "refused"
        Screen.Conflicts -> "conflicts"
        Screen.Import -> "import"
        Screen.Duplicates -> "duplicates"
        is Screen.Contact -> "contact"
        is Screen.Connect -> "connect"
        is Screen.FileShared -> "shared"
    }

    /** The stack, newest last, as one line of JSON. */
    fun write(stack: List<Screen>): String = Json.write(
        JsonValue.Arr(
            stack.map { s ->
                when (s) {
                    is Screen.Contact -> jsonObj(NAME to name(s), ARG to s.href)
                    is Screen.Connect -> jsonObj(NAME to name(s), ARG to s.code)
                    is Screen.FileShared -> jsonObj(NAME to name(s), ARG to s.shared.title, BODY to s.shared.body)
                    else -> jsonObj(NAME to name(s))
                }
            }
        )
    )

    /** What [write] wrote, with anything unreadable left out. */
    fun read(text: String): List<Screen> {
        val items = runCatching { (Json.parse(text) as? JsonValue.Arr)?.items }.getOrNull().orEmpty()
        val out = items.mapNotNull { item ->
            val o = item as? JsonValue.Obj ?: return@mapNotNull null
            val arg = o.string(ARG)
            when (o.string(NAME)) {
                "home" -> Screen.Home
                "people" -> Screen.People
                "upcoming" -> Screen.Upcoming
                "more" -> Screen.More
                "pets" -> Screen.Pets
                "tasks" -> Screen.Tasks
                "journal" -> Screen.Journal
                "sync" -> Screen.Sync
                "refused" -> Screen.Refused
                "conflicts" -> Screen.Conflicts
                "duplicates" -> Screen.Duplicates
                "import" -> Screen.Import
                // A contact screen with no href has nobody to show, so it is
                // dropped rather than restored as an empty one.
                "contact" -> arg?.takeIf { it.isNotBlank() }?.let { Screen.Contact(it) }
                "connect" -> Screen.Connect(arg)
                "shared" -> Screen.FileShared(Share.Text(arg.orEmpty(), o.string(BODY).orEmpty()))
                else -> null
            }
        }
        return out.ifEmpty { listOf(Screen.Home) }
    }
}
