package club.cloudless.allo.core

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
    /** The id given to a birthday that lives on a card and in no row. Stable
     *  across runs, because the worker uses it to remember what it has already
     *  announced today, and prefixed so it can never collide with a row's own
     *  id. Nothing looks a row up by it: a `date` kind already means no "done"
     *  and no "later", which is exactly the treatment a card birthday needs. */
    fun cardBirthdayId(uid: String) = "bday:$uid"

    /** One thing to announce, already resolved to plain values. */
    data class Due(
        /** The row's id, or [cardBirthdayId] when it is a birthday off a card. */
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
    fun due(items: List<Item>, people: List<Feed.Person>, today: CivilDate): List<Due> {
        val out = mutableListOf<Due>()
        // Birthdays written on cards, which is where every birthday the app did
        // not invent itself lives: imported from the phone, synced from the
        // server, written by any other CardDAV client. [Feed.birthdays] drops
        // the ones that also exist as a row, so nobody is announced twice.
        for (b in Feed.birthdays(items, people, today)) {
            if (b.date != today) continue
            out += Due(
                cardBirthdayId(b.person.uid), Kind.DATE, b.person.uid,
                // No label: the title falls back to the person's name, which
                // is the whole of what a card birthday has to say.
                label = "", days = 0, dateKind = "birthday",
            )
        }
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
                // Feed.upcomingAt, so the notification and the screens cannot
                // drift apart about when an anniversary falls.
                val next = Feed.upcomingAt(i, today) ?: continue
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
     * Whether today is the day to send the weekly digest of people who have
     * gone quiet, given the day it was last sent.
     *
     * This is not a reminder and must not behave like one. A reminder is late
     * once and then gets dealt with; somebody past their rhythm is past it
     * again tomorrow, and the day after, until a conversation is logged.
     * Announced the way reminders are, that is the same notification every
     * single morning about the same person, which is how notifications get
     * switched off for good - and switching them off takes the reminders down
     * with them. So: one notification, on a day somebody chose, saying how
     * many rather than pretending any of it is urgent.
     *
     * Three rules, and the last two are the ones worth stating:
     *
     * - On the chosen day, and not twice on it.
     * - Never within [MIN_GAP] days of the last one, whatever the day says.
     *   Found by testing rather than by thinking: somebody who is sent a
     *   digest on Sunday and then changes the day to Monday would be sent a
     *   second one the next morning, which is two notifications in two days
     *   from a feature whose whole argument is that it is not noisy.
     * - On any day, if a whole week has gone by without one. A phone that was
     *   off on Sunday would otherwise wait another week, and a weekly digest
     *   that silently skips weeks is worse than a late one.
     *
     * [lastSentDay] is a day number as [CivilDate.toEpochDay] counts them, or
     * null when none has ever been sent - in which case the first chosen day
     * is waited for rather than firing on the day the feature is switched on,
     * because a notification nobody expected is one nobody asked for.
     */
    fun digestDue(today: CivilDate, weekday: Int, lastSentDay: Long?): Boolean {
        val day = today.toEpochDay()
        if (lastSentDay != null) {
            val since = day - lastSentDay
            if (since < MIN_GAP) return false
            if (since >= 7) return true
        }
        return weekdayOf(today) == weekday.coerceIn(1, 7)
    }

    /** Days that must pass between two digests, whatever the chosen day. */
    const val MIN_GAP = 4L

    /**
     * ISO weekday: 1 Monday to 7 Sunday.
     *
     * 1970-01-01 was a Thursday, which is the only awkward part - and it is
     * worked out rather than taken from the platform so the rule can be
     * tested, and so the phone's calendar settings cannot move the digest.
     */
    fun weekdayOf(date: CivilDate): Int = ((date.toEpochDay() + 3).mod(7L) + 1).toInt()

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
