package club.cloudless.allo.core

/**
 * What the home screen shows, worked out from the local rows only, so it is
 * right offline. The same choices as the web app's `src/utils/crm-feed.ts`:
 * reminders due within a week or overdue, open tasks due within a week, and
 * people whose last activity is more than `staleDays` old.
 */
object Feed {
    /**
     * Somebody in the book, with the two things about them that are written on
     * their card rather than in a row: the rhythm they were given, and their
     * birthday.
     *
     * [cadence] null is the default and means never chased, which is what
     * keeps the attention list to the people who were put there on purpose.
     *
     * [birthday] is `(year?, month, day)` straight off `BDAY`, year-less when
     * the card has no year. It travels here rather than being copied into a
     * `date` row at import time so that there is one answer to "when is their
     * birthday": edit the card anywhere - this app, the web app, any other
     * CardDAV client - and every screen follows. A second copy in a row would
     * have to be reconciled with the card, and nothing was ever going to.
     *
     * The constructor is `internal` so that no screen can assemble its own
     * people. One did, out of names and cadences, and got a list with every
     * birthday quietly missing - which looks exactly like a book that has
     * none, and is why the first fix for #98 passed every test and still
     * showed nothing. Screens ask `Ocrm` for them.
     */
    @ConsistentCopyVisibility
    data class Person internal constructor(
        val uid: String,
        val name: String,
        val cadence: Cadence? = null,
        val birthday: Triple<Int?, Int, Int>? = null,
    )

    /**
     * One person out of the cards the phone holds for them (#258).
     *
     * A person in an account book and in the phone's own book is two cards -
     * what #130 and moving a book into an account leave behind - and the lists
     * built from this want one entry each: two would announce one birthday
     * twice and count one person as two. Keeping one card was how that was
     * done, and it meant reading whichever book happened to be open and
     * throwing the other card away. Measured on a device: a rhythm set through
     * the sheet and a birthday ten days off, both on the phone's own card,
     * both gone from `Needs attention` and `Upcoming` the moment the account
     * book was selected - and nothing on either screen said so.
     *
     * The same mistake as #238, #252 and #256, and the same answer: fold the
     * copies instead of picking one.
     *
     * - The name is the longest one anybody wrote, as in [Mirror.merge]: a
     *   card that is a stub carries a shorter `FN`, and the stub is not the
     *   answer to what somebody is called.
     * - The **shortest** rhythm wins, not the first. There is no screen for
     *   giving somebody two different rhythms - the sheet writes to the card
     *   of the book that is open - so two is already a mistake, and of the two
     *   ways to be wrong, chasing somebody at the pace they asked for on one
     *   card keeps the promise that people with a rhythm are chased, while the
     *   longer one quietly breaks it.
     * - The birthday is whichever card has one, like [Mirror.merge]: a date of
     *   birth is a fact, and a card without one is saying nothing rather than
     *   saying no.
     */
    fun onePerson(copies: List<Person>): Person {
        copies.singleOrNull()?.let { return it }
        require(copies.isNotEmpty()) { "one person out of nobody" }
        return copies.first().copy(
            name = copies.map { it.name }.filter { it.isNotBlank() }.maxByOrNull { it.length }
                ?: copies.first().name,
            cadence = copies.mapNotNull { it.cadence }.minByOrNull { it.days },
            birthday = copies.firstNotNullOfOrNull { it.birthday },
        )
    }

    sealed interface Attention {
        val sort: Long

        /**
         * Something that falls on a known day, whatever it is written on.
         *
         * The upcoming list groups by how far off a thing is and needs the day
         * and the countdown without caring which of the two it is holding; the
         * row it draws does care, and is told apart there. Shared here rather
         * than cast for at the call site.
         */
        sealed interface Coming : Attention {
            val date: CivilDate
            val days: Long
        }

        data class Reminder(val item: Item, override val date: CivilDate, override val days: Long) : Coming {
            override val sort get() = days
        }

        data class Task(val item: Item, val days: Long) : Attention {
            override val sort get() = days
        }

        /**
         * A birthday that is on somebody's card and in no row anywhere.
         *
         * Its own variant rather than a made-up [Item] with a `date` kind. A
         * synthetic row would reach screens that offer to edit or delete what
         * they are showing, and the thing behind this one cannot be either:
         * it is a field on a vCard, and the row it would pretend to be does
         * not exist to delete. Being a separate shape means the compiler asks
         * every consumer what to do with it instead of letting one of them
         * quietly treat it as a row.
         */
        data class Birthday(val person: Person, override val date: CivilDate, override val days: Long) : Coming {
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
            .thenByDescending { readAt(it) },
    )

    /**
     * The moment a row is filed under when a sheet is read top to bottom.
     *
     * Its own function because the sheet also prints it, as the date of the row
     * and as the month above it, and a heading worked out differently from the
     * order would put a row under a month it is not in.
     */
    fun readAt(i: Item): Long =
        ownDate(i) ?: i.data.long("happened_at") ?: i.data.long("created_at") ?: i.updatedAt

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
        // An activity names everybody who was there, owner first (#59), so a
        // three-person lunch is about three people, not about the one it is
        // filed under.
        Kind.ACTIVITY -> Participants.of(i.data, i.contact).toList()
        else -> listOfNotNull(i.contact)
    }
    /**
     * When the thing itself happened, for the two kinds that carry a date of
     * their own and can be written years afterwards. Null for everything else,
     * where the row is the record and its timestamps are the date.
     *
     * Used by both the timeline and the tabs, because a list that disagrees
     * with the timeline about the order of the same rows is two answers to one
     * question.
     */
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

    /**
     * When [p]'s birthday next falls, or null if their card has none.
     *
     * The same yearly recurrence a `date` row gets, through the same function,
     * so a birthday on a card and a birthday in a row cannot land on different
     * days - including 29 February, which both read as the 28th in ordinary
     * years rather than skipping the year.
     */
    fun birthdayAt(p: Person, today: CivilDate): CivilDate? {
        val (_, month, day) = p.birthday ?: return null
        return Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, null, month, day, today)
    }

    /**
     * The card birthdays worth showing, with the ones already written as a row
     * left out.
     *
     * Somebody can have both: a `BDAY` on the card and a `date` row of kind
     * birthday, because the web app writes rows and every CardDAV client
     * writes cards. Showing each person twice on the one screen that says what
     * is coming would look like a bug whichever copy was right, so the row
     * wins - it is the copy that can be opened, edited and deleted, and it may
     * carry a label the card has no room for.
     *
     * Matched on the person and the day, not on the person alone: a row for
     * somebody's birthday on a different day is a disagreement worth seeing,
     * not a duplicate to hide.
     */
    fun birthdays(items: List<Item>, people: List<Person>, today: CivilDate): List<Attention.Birthday> {
        val inRows = items.filter { it.kind == Kind.DATE && (it.data.string("kind") ?: "birthday") == "birthday" }
            .mapNotNull { r ->
                val c = r.contact ?: return@mapNotNull null
                val m = r.data.long("month")?.toInt() ?: return@mapNotNull null
                val d = r.data.long("day")?.toInt() ?: return@mapNotNull null
                Triple(c, m, d)
            }.toSet()
        return people.mapNotNull { p ->
            val (_, month, day) = p.birthday ?: return@mapNotNull null
            if (Triple(p.uid, month, day) in inRows) return@mapNotNull null
            val next = birthdayAt(p, today) ?: return@mapNotNull null
            Attention.Birthday(p, next, next.toEpochDay() - today.toEpochDay())
        }
    }

    /**
     * What identifies the thing behind a row: its own id, or the person whose
     * card the birthday is on.
     *
     * Two callers. Here, it keeps the order from wobbling between runs when
     * two things fall on the same day. On screen, it is the list key, which
     * has to stay the same across a redraw - and a birthday has no row id to
     * be keyed by.
     */
    fun key(c: Attention.Coming): String = when (c) {
        is Attention.Reminder -> c.item.localId
        is Attention.Birthday -> Notify.cardBirthdayId(c.person.uid)
    }

    /**
     * Everything the book has coming, in buckets, rows and card birthdays
     * together.
     *
     * [people] is not optional and has no default on purpose: this is the list
     * behind the one screen whose job is to say what is coming, and a caller
     * that could leave the people out would be a caller that silently shows no
     * birthdays - which is the bug this grew out of (#98).
     */
    fun reminders(items: List<Item>, people: List<Person>, today: CivilDate): List<Pair<Reminders.Bucket, List<Attention.Coming>>> {
        val dated = (
            items.mapNotNull { r ->
                val d = upcomingAt(r, today) ?: return@mapNotNull null
                Attention.Reminder(r, d, d.toEpochDay() - today.toEpochDay())
            } + birthdays(items, people, today)
            ).sortedWith(compareBy({ it.days }, ::key))
        return Reminders.Bucket.entries.filter { it != Reminders.Bucket.DONE }
            .map { b -> b to dated.filter { Reminders.bucket(it.date, today) == b } }
            .filter { it.second.isNotEmpty() }
    }

    /** The headings of the agenda, in the order they are read. */
    sealed interface Section {
        data object Overdue : Section
        data object Week : Section

        /** Everything past a week, by the month it falls in. The year is part
         *  of it: a birthday eleven months off is not this month's. */
        data class Month(val year: Int, val month: Int) : Section
    }

    /** One line of the agenda: a day, and what falls on it. */
    data class Planned(val date: CivilDate, val days: Long, val what: Attention)

    /**
     * Everything with a day on it: reminders, dates, card birthdays, and the
     * open tasks that are due.
     *
     * The tasks are what [reminders] never had. A task due in three weeks was
     * on the home screen's count and in the task list, and the tab called what
     * is coming did not know about it. Open means what [openTasks] says it
     * means, so the two cannot disagree about a task that was ticked off.
     */
    fun agenda(items: List<Item>, people: List<Person>, today: CivilDate): List<Pair<Section, List<Planned>>> {
        val coming = reminders(items, people, today).flatMap { it.second }.map { Planned(it.date, it.days, it) }
        val due = openTasks(items).mapNotNull { t ->
            val at = t.data.long("due_at") ?: return@mapNotNull null
            val date = CivilDate.ofEpochSecond(at)
            val days = date.toEpochDay() - today.toEpochDay()
            Planned(date, days, Attention.Task(t, days))
        }
        return (coming + due)
            .sortedWith(compareBy({ it.days }, { plannedKey(it.what) }))
            .groupBy {
                when {
                    it.days < 0 -> Section.Overdue
                    it.days <= 7 -> Section.Week
                    else -> Section.Month(it.date.year, it.date.month)
                }
            }
            .toList()
    }

    /** What identifies a line of the agenda, for the reasons [key] gives. */
    fun plannedKey(a: Attention): String = when (a) {
        is Attention.Coming -> key(a)
        is Attention.Task -> a.item.localId
        is Attention.Stale -> a.person.uid
    }

    /** Each participant's latest logged activity (unix seconds). */
    fun lastActivity(items: List<Item>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (i in items) {
            if (i.kind != Kind.ACTIVITY) continue
            val at = i.data.long("happened_at") ?: continue
            // Counted for every participant, not only the owner: a lunch with
            // two people is contact with both (#59). The owner is always among
            // them, so an owner-only row still counts exactly once.
            for (uid in Participants.of(i.data, i.contact)) {
                if (at > (out[uid] ?: Long.MIN_VALUE)) out[uid] = at
            }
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
        // Within the same week as everything else here. A birthday is the one
        // thing on this list that cannot be dealt with early and cannot be
        // late, which is exactly why it has to appear before the day.
        for (b in birthdays(items, people, today)) if (b.days <= 7) out += b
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

    /**
     * Every task still open, soonest first, in one order (#186).
     *
     * Its own function for the reason [overdue] is: the home screen counts
     * them and the task list shows them, and a number that disagrees with the
     * list it is a door to is worse than either of them being wrong alone -
     * which is the rule #112 drew for notes and #180 for people.
     *
     * Only `attention` had a view of tasks before this, and only of the ones
     * with a due date inside a week, so a task due in three weeks and a task
     * with no date at all were counted on the home screen and visible nowhere
     * but inside their person's sheet.
     *
     * Dated ones come first because they are the ones that can be late, and
     * the undated ones follow newest first - a task written today is being
     * thought about today. `localId` breaks the ties so the list does not
     * reshuffle itself between two draws.
     */
    fun openTasks(items: List<Item>): List<Item> {
        val open = items.filter { it.kind == Kind.TASK && it.data.long("completed_at") == null }
        val (dated, undated) = open.partition { it.data.long("due_at") != null }
        return dated.sortedWith(compareBy({ it.data.long("due_at") }, { it.localId })) +
            undated.sortedWith(compareByDescending<Item> { it.data.long("created_at") ?: 0L }.thenBy { it.localId })
    }

    /** The timeline, newest first, grouped by year as Monica does. */
    fun timeline(items: List<Item>, zone: Zone = Zone.UTC): List<Pair<Int, List<TimelineEntry>>> {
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
        return entries.groupBy {
            // A day written down is read back as it is, a moment where the phone is.
            val offset = if (ownDate(it.item) != null) 0 else zone.offsetSeconds(it.at)
            CivilDate.ofEpochSecond(it.at, offset).year
        }.toList()
    }
}
