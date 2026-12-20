package dev.ocrm.core

/**
 * What is worth waking somebody's phone for today.
 *
 * Deliberately narrower than the home screen's [Feed.attention], which shows
 * anything due within a week: a screen somebody chose to open can afford to
 * say "in six days", a notification cannot. Only what is due today or already
 * late is announced, so the daily notification is either absent or actionable.
 *
 * Pure on purpose - the same rules can then be checked in a test instead of on
 * a phone at nine in the morning.
 */
object Notify {
    /** One thing to announce, already resolved to plain values. */
    data class Due(
        val localId: String,
        val kind: Kind,
        /** vCard UID of the person it belongs to, when it belongs to one. */
        val contact: String?,
        /** The row's own words: the reminder's label, the task's title. */
        val label: String,
        /** Days from today: 0 today, negative when overdue. */
        val days: Long,
        /** For dates: birthday, anniversary, deceased, custom. */
        val dateKind: String? = null,
    )

    /**
     * Everything due on or before [today], worst first.
     *
     * Reminders and tasks carry their own date and so can be late; an
     * anniversary cannot, so dates are announced on the day only. Yesterday's
     * birthday is not news, and announcing it would also mean announcing every
     * birthday of the year to a phone that was switched off for a week.
     */
    fun due(items: List<Item>, today: CivilDate): List<Due> {
        val out = mutableListOf<Due>()
        for (i in items) when (i.kind) {
            Kind.REMINDER -> {
                val next = Feed.nextAt(i) ?: continue
                val days = next.toEpochDay() - today.toEpochDay()
                if (days <= 0) out += Due(i.localId, i.kind, i.contact, i.data.string("label").orEmpty(), days)
            }

            Kind.TASK -> {
                if (i.data.long("completed_at") != null) continue
                val due = i.data.long("due_at") ?: continue
                val days = CivilDate.ofEpochSecond(due).toEpochDay() - today.toEpochDay()
                if (days <= 0) out += Due(i.localId, i.kind, i.contact, i.data.string("title").orEmpty(), days)
            }

            Kind.DATE -> {
                val month = i.data.long("month")?.toInt() ?: continue
                val day = i.data.long("day")?.toInt() ?: continue
                // The same recurrence the server uses, so 29 February lands on
                // the 28th in ordinary years instead of being skipped.
                val next = Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, null, month, day, today) ?: continue
                if (next == today) {
                    out += Due(
                        i.localId, i.kind, i.contact, i.data.string("label").orEmpty(), 0,
                        dateKind = i.data.string("kind") ?: "birthday",
                    )
                }
            }

            else -> {}
        }
        // Overdue before due-today, and within each group the oldest first;
        // `localId` only to keep the order from wobbling between runs.
        return out.sortedWith(compareBy({ it.days }, { it.localId }))
    }

    /**
     * Minutes from now until the next [hour] o'clock, given the time of day in
     * minutes since midnight. Never zero: a job asked to run "now" can run
     * twice in the same minute and announce everything again.
     */
    fun minutesUntil(hour: Int, nowMinuteOfDay: Int): Long {
        val target = hour.coerceIn(0, 23) * 60
        val wait = target - nowMinuteOfDay
        return if (wait > 0) wait.toLong() else (wait + 24 * 60).toLong()
    }
}
