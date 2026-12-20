package club.cloudless.allo.core

/** A calendar day with no time zone, as the server stores dates. */
data class CivilDate(val year: Int, val month: Int, val day: Int) : Comparable<CivilDate> {
    init {
        require(month in 1..12) { "month $month" }
        require(day in 1..daysInMonth(year, month)) { "day $day of $year-$month" }
    }

    /** Days since 1970-01-01 (proleptic Gregorian). */
    fun toEpochDay(): Long {
        // Howard Hinnant's days_from_civil.
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era.toLong() * 146097 + doe - 719468
    }

    fun plusDays(n: Long): CivilDate = ofEpochDay(toEpochDay() + n)

    override fun compareTo(other: CivilDate): Int = toEpochDay().compareTo(other.toEpochDay())

    override fun toString(): String =
        "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"

    companion object {
        fun ofEpochDay(epochDay: Long): CivilDate {
            val z = epochDay + 719468
            val era = (if (z >= 0) z else z - 146096) / 146097
            val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
            val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
            val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
            return CivilDate(y, m, d)
        }

        /**
         * The civil day an instant falls on **in UTC**.
         *
         * Right for every timestamp this app stores, because the module's own
         * convention is that a civil day is midnight UTC of that day: a
         * reminder's `next_at`, a task's `due_at` and a journal entry's `at`
         * are all written that way, so reading them back in UTC returns the
         * day that was meant, on any phone, anywhere.
         *
         * Wrong for `now`, which is a real instant and not a day written down.
         * That is [ofEpochSecond] with an offset.
         */
        fun ofEpochSecond(s: Long): CivilDate = ofEpochDay(s.floorDiv(86_400L))

        /**
         * The civil day an instant falls on where somebody is standing.
         *
         * [offsetSeconds] is the offset at that instant and not a property of
         * the place, which is why it is passed per instant: Madrid is +1 in
         * January and +2 in July, and a day that starts in one ends in the
         * other twice a year.
         */
        fun ofEpochSecond(s: Long, offsetSeconds: Int): CivilDate =
            ofEpochDay((s + offsetSeconds).floorDiv(86_400L))

        fun isLeap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0

        fun daysInMonth(y: Int, m: Int): Int = when (m) {
            2 -> if (isLeap(y)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

        /** The day exists in that month, or the month's last day if it does not. */
        fun clamped(y: Int, m: Int, d: Int) = CivilDate(y, m, minOf(d, daysInMonth(y, m)))
    }
}

/**
 * The reminder rules of the server (ocapps `internal/prm/store/recur.go`),
 * so the phone can show and advance reminders while offline and agree with
 * what the server will say once it syncs.
 */
object Reminders {
    enum class Frequency(val wire: String) {
        ONCE("once"), DAILY("daily"), WEEKLY("weekly"), MONTHLY("monthly"), YEARLY("yearly");

        companion object {
            fun fromWire(w: String?): Frequency? = entries.firstOrNull { it.wire == (w ?: "once") }
        }
    }

    /**
     * The first occurrence on or after [after]; null for a one-off whose day
     * has passed. A day that does not exist in a month (31st, 29 February)
     * falls on that month's last day rather than being skipped.
     */
    fun nextOccurrence(freq: Frequency, every: Int, year: Int?, month: Int, day: Int, after: CivilDate): CivilDate? {
        require(every >= 1) { "recur_every must be >= 1" }
        val anchorYear = year ?: after.year
        val anchor = CivilDate.clamped(anchorYear, month, day)
        return when (freq) {
            Frequency.ONCE -> {
                requireNotNull(year) { "a one-off reminder needs a year" }
                if (anchor < after) null else anchor
            }
            Frequency.DAILY -> advanceDays(anchor, after, every.toLong())
            Frequency.WEEKLY -> advanceDays(anchor, after, every * 7L)
            Frequency.MONTHLY -> {
                val months = (after.year - anchor.year) * 12 + after.month - anchor.month
                advanceCycles(anchorYear, month, day, after, every, months, ::addMonths)
            }
            Frequency.YEARLY -> {
                val years = after.year - anchor.year
                advanceCycles(anchorYear, month, day, after, every, years, ::addYears)
            }
        }
    }

    /** Where a reminder moves when it is marked done on [today]: past today. */
    fun nextAfterDismiss(reminder: JsonValue.Obj, today: CivilDate): CivilDate? {
        val freq = Frequency.fromWire(reminder.string("frequency")) ?: return null
        if (freq == Frequency.ONCE) return null
        return nextOccurrence(
            freq,
            (reminder.long("recur_every") ?: 1).toInt().coerceAtLeast(1),
            reminder.long("year")?.toInt(),
            (reminder.long("month") ?: return null).toInt(),
            (reminder.long("day") ?: return null).toInt(),
            today.plusDays(1),
        )
    }

    private fun advanceDays(anchor: CivilDate, after: CivilDate, step: Long): CivilDate {
        val gap = after.toEpochDay() - anchor.toEpochDay()
        val n = if (gap > 0) (gap + step - 1) / step else 0
        return anchor.plusDays(n * step)
    }

    private fun advanceCycles(
        anchorYear: Int, month: Int, day: Int, after: CivilDate, every: Int, elapsed: Int,
        add: (Int, Int, Int, Int) -> CivilDate,
    ): CivilDate {
        var n = if (elapsed > 0) elapsed / every else 0
        var candidate = add(anchorYear, month, day, n * every)
        while (candidate < after) {
            n++
            candidate = add(anchorYear, month, day, n * every)
        }
        while (n > 0) {
            val prev = add(anchorYear, month, day, (n - 1) * every)
            if (prev < after) break
            n--
            candidate = prev
        }
        return candidate
    }

    private fun addMonths(year: Int, month: Int, day: Int, steps: Int): CivilDate {
        val total = year * 12 + month - 1 + steps
        val y = total.floorDiv(12)
        val m = total.mod(12) + 1
        return CivilDate.clamped(y, m, day)
    }

    private fun addYears(year: Int, month: Int, day: Int, steps: Int) = CivilDate.clamped(year + steps, month, day)

    /** The reminders screen's groups, by the same cut-offs as the web app
     *  (`reminderBucket` in opencloud-contacts `src/utils/crm-feed.ts`). */
    enum class Bucket { OVERDUE, THIS_WEEK, THIS_MONTH, LATER, DONE }

    fun bucket(next: CivilDate?, today: CivilDate): Bucket {
        if (next == null) return Bucket.DONE
        val d = next.toEpochDay() - today.toEpochDay()
        return when {
            d < 0 -> Bucket.OVERDUE
            d <= 7 -> Bucket.THIS_WEEK
            d <= 31 -> Bucket.THIS_MONTH
            else -> Bucket.LATER
        }
    }
}
