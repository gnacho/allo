package club.cloudless.allo.core

/**
 * What the home-screen widget shows (#335): the home screen's two lists, cut
 * to the room a widget has.
 *
 * It takes [Feed.attention] as it is and decides nothing about who or what
 * belongs on it. The widget is "Today" without opening the app, and a widget
 * that listed somebody the home screen does not - or missed a birthday the
 * home screen shows - would be two answers to one question, on the screen
 * somebody looks at most. So the only rules here are the ones the home screen
 * never needed: which rows fit, and what is said while the app is locked.
 *
 * Read-only on purpose, like the weekly digest: no button here can say it did
 * something, so none can be wrong about it.
 */
object Widget {
    enum class What { REMINDER, DATE, TASK, BIRTHDAY, QUIET }

    /**
     * One row.
     *
     * [label] is the words somebody wrote for it - a reminder's label, a
     * task's title, the person's name on a quiet row - and is blank when they
     * wrote none, for the caller to fill with the name of the kind, as the
     * home screen does. [uid] is who it is about. [days] is the countdown on a
     * dated row and the silence on a quiet one, and null on a quiet row with
     * nothing logged: the app does not know, and does not make up a number.
     */
    data class Line(val key: String, val what: What, val uid: String?, val label: String, val days: Long?)

    /** The row for one thing on the home screen, the same fields it reads. */
    fun line(a: Feed.Attention): Line = when (a) {
        is Feed.Attention.Reminder -> Line(
            Feed.key(a), if (a.item.kind == Kind.DATE) What.DATE else What.REMINDER,
            a.item.contact, a.item.data.string("label")?.takeIf { it.isNotBlank() }.orEmpty(), a.days,
        )
        is Feed.Attention.Task -> Line(
            a.item.localId, What.TASK, a.item.contact,
            a.item.data.string("title")?.takeIf { it.isNotBlank() }.orEmpty(), a.days,
        )
        is Feed.Attention.Birthday -> Line(Feed.key(a), What.BIRTHDAY, a.person.uid, "", a.days)
        is Feed.Attention.Stale -> Line(a.person.uid, What.QUIET, a.person.uid, a.person.name.trim(), a.days)
    }

    sealed interface View {
        /**
         * The app is behind its fingerprint or PIN, so the widget says that
         * and nothing else.
         *
         * Not even a count. A widget is on a screen anybody holding the phone
         * can see without unlocking the app - on many launchers without
         * unlocking the phone - and "3 people you have not called" is already
         * something about somebody's life. The lock is a promise that nothing
         * is shown until it opens, and the conservative reading of it is the
         * one that cannot be argued with.
         */
        data object Locked : View

        /** What fits, in the home screen's order, and how many did not. */
        data class Open(val coming: List<Line>, val quiet: List<Line>, val hidden: Int) : View {
            /** The same "all caught up" the home screen says, on the same condition. */
            val clear: Boolean get() = coming.isEmpty() && quiet.isEmpty() && hidden == 0
        }
    }

    /**
     * What the widget says, for a widget with room for [rows] rows.
     *
     * [attention] is a function so that a locked app is never read at all:
     * what is not loaded cannot end up on the screen by mistake.
     */
    fun view(locked: Boolean, rows: Int, attention: () -> List<Feed.Attention>): View {
        if (locked) return View.Locked
        val all = attention()
        val coming = all.filter { it !is Feed.Attention.Stale }.map(::line)
        val quiet = all.filterIsInstance<Feed.Attention.Stale>().map(::line)
        val (c, q) = split(coming.size, quiet.size, rows.coerceAtLeast(1))
        return View.Open(coming.take(c), quiet.take(q), (coming.size - c) + (quiet.size - q))
    }

    /**
     * How many rows each list gets out of [rows].
     *
     * Half each when both have more than fits, the odd one to what is coming:
     * a week of reminders is not allowed to push every person off the widget,
     * which is the one place the rhythm is seen on the weeks the app is not
     * opened - the reason the widget exists. Room one list does not need goes
     * to the other.
     */
    fun split(coming: Int, quiet: Int, rows: Int): Pair<Int, Int> {
        var q = if (coming > 0) minOf(quiet, rows / 2) else minOf(quiet, rows)
        val c = minOf(coming, rows - q)
        q = minOf(quiet, rows - c)
        return c to q
    }

    /**
     * How many rows fit in a widget [heightDp] tall.
     *
     * The heading and the two section titles are taken off first, and the
     * answer is kept between one row and [MAX_ROWS]: a launcher that reports
     * no height at all still gets a widget with something on it, and a very
     * tall one is not an invitation to the whole address book.
     */
    fun rows(heightDp: Int): Int = ((heightDp - CHROME_DP) / ROW_DP).coerceIn(1, MAX_ROWS)

    const val MAX_ROWS = 8
    private const val CHROME_DP = 72
    private const val ROW_DP = 28
}
