package club.cloudless.allo.core

/**
 * The rules a task's own fields follow, which is one rule: what `due_at` is
 * when somebody types a day.
 *
 * Here rather than in the form because a form cannot be tested and this has
 * already been wrong twice - once reading the day in UTC, once filling in the
 * year from it.
 */
object Tasks {
    /**
     * A typed day as the stored `due_at`: midnight UTC of that civil day, which
     * is how the module stores a day and how [CivilDate.ofEpochSecond] reads
     * one back.
     *
     * A day with no year means the one it is now where the phone is, which is
     * why [today] is passed rather than worked out: taking it from the UTC day
     * filed a task typed as `25/12` in the year that had just ended, when the
     * typing happened after midnight on the 1st of January. A due date in the
     * past is a legitimate thing to type, so nothing complained.
     */
    fun dueAt(year: Int?, month: Int, day: Int, today: CivilDate): Long =
        CivilDate(year ?: today.year, month, day).toEpochDay() * 86_400L
}
