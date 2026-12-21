package club.cloudless.allo.core

/**
 * What the home screen shows, worked out from the local rows only, so it is
 * right offline. The same choices as the web app's `src/utils/crm-feed.ts`:
 * reminders due within a week or overdue, open tasks due within a week, and
 * people whose last activity is more than `staleDays` old.
 */
object Feed {
    /** Somebody the attention list can be about, with the rhythm they were
     *  given, if any. Null is the default and means never chased. */
    data class Person(val uid: String, val name: String, val cadence: Cadence? = null)

    sealed interface Attention {
        val sort: Long

        data class Reminder(val item: Item, val date: CivilDate, val days: Long) : Attention {
            override val sort get() = days
        }

        data class Task(val item: Item, val days: Long) : Attention {
            override val sort get() = days
        }

        /**
         * Somebody whose own cadence has run out.
         *
         * [days] is null when nothing has ever been logged for them. That is
         * not the same as a long silence and is not written as a big number:
         * the app does not know when they were last spoken to, only that it
         * was asked to keep track and has nothing. It sorts above every
         * measured silence, because a person marked monthly with no history at
         * all is the one the list exists for.
         */
        data class Stale(val person: Person, val days: Long?) : Attention {
            /** How long the silence is for sorting: unknown is the longest. */
            val silence: Long get() = days ?: Long.MAX_VALUE

            override val sort get() = 1000 + (100_000 - minOf(silence, 100_000L))
        }
    }

    data class TimelineEntry(val item: Item, val at: Long)

    fun nextAt(item: Item): CivilDate? = item.data.long("next_at")?.let(CivilDate::ofEpochSecond)

    /**
     * The rows of one tab on a person's card, in the order they are read:
     * everything that already happened first, newest at the top, and pending
     * reminders after it, soonest first.
     *
     * Here rather than in the screen because a comparator is exactly the kind
     * of thing that looks right and throws, and a screen cannot be tested.
     */
    fun inOrder(items: List<Item>): List<Item> = items.sortedWith(
        // 0L, not 0. `compareBy` takes a `Comparable<*>`, so a branch returning
        // Int and a branch returning Long type-check happily and then throw
        // when a list contains both - which the Dates tab always does.
        compareBy<Item> { if (it.kind == Kind.REMINDER) nextAt(it)?.toEpochDay() ?: Long.MAX_VALUE else 0L }
            .thenByDescending { ownDate(it) ?: it.data.long("happened_at") ?: it.data.long("created_at") ?: it.updatedAt },
    )

    /**
     * When the thing itself happened, for the two kinds that carry a date of
     * their own and can be written years afterwards. Null for everything else,
     * where the row is the record and its timestamps are the date.
     *
     * Used by both the timeline and the tabs, because a list that disagrees
     * with the timeline about the order of the same rows is two answers to one
     * question.
     */
    /**
     * The contacts a row is about: the sheet it belongs to, or, for the two
     * kinds that belong to the book, the people named inside it.
     *
     * A timeline row with nobody on it reads as something that happened to no
     * one, which is not what a wedding with two people in it is.
     */
    fun peopleIn(i: Item): List<String> = when (i.kind) {
        Kind.LIFE_EVENT -> LifeEvents.participantsOf(i.data).mapNotNull { it.contact }
        Kind.JOURNAL_ENTRY -> Journal.mentionsOf(i.data)
        else -> listOfNotNull(i.contact)
    }

    fun ownDate(i: Item): Long? = when (i.kind) {
        Kind.LIFE_EVENT -> LifeEvents.happenedAt(i.data)
        Kind.JOURNAL_ENTRY -> Journal.writtenAbout(i.data)
        else -> null
    }

    /** The kinds that are something coming up rather than something that happened. */
    val UPCOMING_KINDS = setOf(Kind.REMINDER, Kind.DATE)

    /**
     * When a row is next expected, or null if it is not that sort of row.
     *
     * A reminder carries its own `next_at`, computed by whoever wrote it. An
     * important date carries a day of the year, so its next occurrence is
     * worked out here with the same yearly recurrence the server uses - which
     * is why 29 February lands on the 28th in ordinary years rather than being
     * skipped.
     *
     * One function because the home screen, the upcoming list and the daily
     * notification all have to agree about what is coming: they used not to,
     * and a birthday two days away read as "all caught up" on the one screen
     * whose job is to say what is coming.
     */
    fun upcomingAt(i: Item, today: CivilDate): CivilDate? = when (i.kind) {
        Kind.REMINDER -> nextAt(i)
        Kind.DATE -> {
            val month = i.data.long("month")?.toInt()
            val day = i.data.long("day")?.toInt()
            if (month == null || day == null) null
            else Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, null, month, day, today)
        }
        else -> null
    }

    fun reminders(items: List<Item>, today: CivilDate): List<Pair<Reminders.Bucket, List<Attention.Reminder>>> {
        val dated = items.mapNotNull { r ->
            val d = upcomingAt(r, today) ?: return@mapNotNull null
            Attention.Reminder(r, d, d.toEpochDay() - today.toEpochDay())
        }.sortedWith(compareBy({ it.days }, { it.item.localId }))
        return Reminders.Bucket.entries.filter { it != Reminders.Bucket.DONE }
            .map { b -> b to dated.filter { Reminders.bucket(it.date, today) == b } }
            .filter { it.second.isNotEmpty() }
    }

    /** Each person's latest logged activity (unix seconds). */
    fun lastActivity(items: List<Item>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (i in items) {
            if (i.kind != Kind.ACTIVITY) continue
            val c = i.contact ?: continue
            val at = i.data.long("happened_at") ?: continue
            if (at > (out[c] ?: Long.MIN_VALUE)) out[c] = at
        }
        return out
    }

    /**
     * What the home screen leads with: what is about to happen, and who has
     * gone quiet for longer than they were given.
     *
     * There is no global staleness number any more. A person is listed when
     * their own [Cadence] has run out, so the list is the people who were put
     * there on purpose rather than everybody in the address book measured
     * against a constant - which was either noise or empty, and both are read
     * once and then ignored.
     */
    fun attention(items: List<Item>, people: List<Person>, today: CivilDate, nowSeconds: Long, staleLimit: Int = 5): List<Attention> {
        val out = mutableListOf<Attention>()
        for (r in items.filter { it.kind in UPCOMING_KINDS }) {
            val d = upcomingAt(r, today) ?: continue
            val days = d.toEpochDay() - today.toEpochDay()
            if (days <= 7) out += Attention.Reminder(r, d, days)
        }
        for (t in items.filter { it.kind == Kind.TASK }) {
            if (t.data.long("completed_at") != null) continue
            val due = t.data.long("due_at") ?: continue
            val days = CivilDate.ofEpochSecond(due).toEpochDay() - today.toEpochDay()
            if (days <= 7) out += Attention.Task(t, days)
        }
        // Having a cadence is the opt-in, which is why somebody with nothing
        // logged at all is listed rather than skipped: marking your mother
        // monthly and watching nothing happen until you log a conversation
        // would make the feature look broken on the day it was switched on.
        out += overdue(items, people, nowSeconds).take(staleLimit)
        return out.sortedBy { it.sort }
    }

    /**
     * Everybody past the rhythm they were given, longest silence first.
     *
     * Its own function because two places need the same answer - the home
     * screen, which shows a few of them, and the weekly digest, which counts
     * all of them - and a rule written twice is a rule that disagrees with
     * itself the first time one copy is changed.
     */
    fun overdue(items: List<Item>, people: List<Person>, nowSeconds: Long): List<Attention.Stale> {
        val last = lastActivity(items)
        return people.mapNotNull { p ->
            val cadence = p.cadence ?: return@mapNotNull null
            val at = last[p.uid] ?: return@mapNotNull Attention.Stale(p, null)
            val days = (nowSeconds - at).floorDiv(86_400L)
            if (days > cadence.days) Attention.Stale(p, days) else null
        }.sortedWith(compareByDescending<Attention.Stale> { it.silence }.thenBy { it.person.uid })
    }

    /** The timeline, newest first, grouped by year as Monica does. */
    fun timeline(items: List<Item>): List<Pair<Int, List<TimelineEntry>>> {
        val entries = items.mapNotNull { i ->
            val at = when (i.kind) {
                Kind.ACTIVITY -> i.data.long("happened_at")
                Kind.NOTE, Kind.GIFT, Kind.DEBT, Kind.PET, Kind.RELATIONSHIP -> i.data.long("created_at")
                Kind.TASK -> i.data.long("completed_at") ?: i.data.long("created_at")
                Kind.LIFE_EVENT, Kind.JOURNAL_ENTRY -> ownDate(i) ?: i.data.long("created_at")
                else -> null
            } ?: return@mapNotNull null
            TimelineEntry(i, at)
        }.sortedByDescending { it.at }
        return entries.groupBy { CivilDate.ofEpochSecond(it.at).year }.toList()
    }
}
