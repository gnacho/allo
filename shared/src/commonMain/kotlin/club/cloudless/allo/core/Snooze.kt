package club.cloudless.allo.core

/**
 * Things that were due, read, and put off until tomorrow.
 *
 * Putting a reminder off is deliberately **not** an edit. Pushing `next_at`
 * forward would move a repeating reminder's whole schedule, because that is
 * what the recurrence is computed from - so "not now" would silently become
 * "not every fortnight any more". It is also nobody else's business: that a
 * reminder came at a bad moment on this phone is not a fact about the person
 * it is about, so none of this goes to the server or becomes a `PendingOp`.
 *
 * What it is instead: a note on the phone saying "do not announce this one
 * again until day N", which costs nothing to survive a reboot or a sync.
 *
 * The state is deliberately a value with no storage in it, so the rules below
 * can be tested without an Android phone; the platform only has to keep a set
 * of strings, which is the one thing every platform can already do.
 */
object Snooze {
    /**
     * How many times one thing can be pushed before the action stops being
     * offered. A reminder put off every morning for a week is telling you
     * something about the reminder, and an app that keeps accepting "later"
     * forever is helping you not notice.
     *
     * The reminder still shows up on the day it is due. What runs out is the
     * offer to move it again, not the reminder.
     */
    const val LIMIT = 3

    /** Until when, and how many times it has been pushed to get there. */
    data class Entry(val untilDay: Long, val times: Int)

    /** Keyed by `local_id`, which is the only id a row has before it syncs. */
    data class State(val entries: Map<String, Entry> = emptyMap()) {
        /** Whether announcing this one today would be going back on a "later". */
        fun hidden(localId: String, today: Long): Boolean {
            val until = entries[localId]?.untilDay ?: return false
            return today < until
        }

        fun times(localId: String): Int = entries[localId]?.times ?: 0

        /** Whether the action should still be shown for this one. */
        fun canPutOff(localId: String): Boolean = times(localId) < LIMIT

        /**
         * Put off until tomorrow. Tomorrow rather than "in an hour" because
         * the app announces once a day by design: an hour from now there is no
         * run booked to say anything, and promising one would need an exact
         * alarm, a permission, and a second schedule to go wrong.
         */
        fun putOff(localId: String, today: Long): State =
            State(entries + (localId to Entry(today + 1, times(localId) + 1)))

        /** Dealt with: the count goes with it, so the next one starts fresh. */
        fun forget(localId: String): State =
            if (localId in entries) State(entries - localId) else this

        /**
         * Drops notes about things that are not coming back.
         *
         * An expired note has to be kept, not dropped on the day it runs out:
         * it carries the count, and a count that resets every morning is the
         * same as having no limit at all. What can go is a note about a row
         * that has not been due for a long time - it was finished, or deleted,
         * or its id changed, and either way nothing is ever going to clear it.
         *
         * @param due the ids due today, which are the ones still alive.
         */
        fun pruned(today: Long, due: Set<String>, keepDays: Long = 30): State {
            val kept = entries.filter { (id, e) -> id in due || today - e.untilDay <= keepDays }
            return if (kept.size == entries.size) this else State(kept)
        }
    }

    /**
     * One entry per line, as `untilDay|times|localId`.
     *
     * The id goes last on purpose: it is a row's own identifier rather than
     * anything this file made up, and anything that ends up inside it - a
     * separator included - stays in one piece if it is never split again.
     */
    fun encode(state: State): Set<String> =
        state.entries.map { (id, e) -> "${e.untilDay}|${e.times}|$id" }.toSet()

    /** Reads back what was stored, ignoring anything that is not an entry. */
    fun decode(lines: Set<String>): State {
        val entries = mutableMapOf<String, Entry>()
        for (line in lines) {
            val first = line.indexOf('|')
            if (first <= 0) continue
            val second = line.indexOf('|', first + 1)
            if (second < 0) continue
            val until = line.substring(0, first).toLongOrNull() ?: continue
            val times = line.substring(first + 1, second).toIntOrNull() ?: continue
            val id = line.substring(second + 1)
            if (id.isEmpty() || times < 0) continue
            entries[id] = Entry(until, times)
        }
        return State(entries)
    }
}
