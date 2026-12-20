package club.cloudless.allo.core

/**
 * What a row is called, in one line.
 *
 * Every kind keeps its name in a different field, several keep it in a field
 * that is allowed to be empty, and one of them - a relationship - keeps it as a
 * reference to somebody else. Which field wins, and what happens when it is
 * blank, is a decision, and it used to live in `Labels.kt` next to the drawing
 * code where no test could reach it. That is how #51 happened: a relationship
 * whose other end could not be resolved fell back to showing the relationship
 * *type*, so "sibling" read as though the sibling were the subject of the row
 * rather than its other end, and nothing failed because nothing was looking.
 *
 * It is here, and not there, for a second reason that only appeared once the
 * export was written: the export needs the same answer, and had grown its own
 * copy of it. Two copies of one rule do not stay the same, and the one without
 * tests is the one that drifts.
 *
 * The words come from outside, as everywhere else in `core`: this knows which
 * field, not what the field is called in Spanish.
 */
object Titles {
    /**
     * @param nameOf resolves a vCard UID to a name, for the one kind that
     *   stores a person rather than a string.
     * @param slug names one of the server's slugs, for kinds with no title
     *   field of their own.
     * @param unknownEnd what to say about somebody referred to by a UID this
     *   phone cannot resolve. Deliberately not the relationship type: see
     *   above.
     * @param fallback what a row with nothing in it at all is called, which is
     *   normally the name of its kind.
     */
    fun of(
        i: Item,
        nameOf: (String) -> String? = { null },
        slug: (String) -> String = { it },
        unknownEnd: String = "",
        fallback: String = "",
    ): String {
        val d = i.data
        val own = when (i.kind) {
            // A note's first line is a title somebody did write, just not in
            // the title box.
            Kind.NOTE, Kind.JOURNAL_ENTRY -> d.string("title")?.ifBlank { null }
                ?: d.string("body").orEmpty().lineSequence().firstOrNull().orEmpty()
            Kind.ACTIVITY -> d.string("summary").orEmpty()
            Kind.TASK -> d.string("title").orEmpty()
            Kind.DATE, Kind.REMINDER -> d.string("label").orEmpty()
            Kind.GIFT, Kind.PET -> d.string("name").orEmpty()
            Kind.DEBT -> d.string("reason").orEmpty()
            Kind.LIFE_EVENT -> d.string("title").orEmpty()
            // The row is about a person, so that person is the title.
            Kind.RELATIONSHIP -> when (val end = Relationships.otherEnd(d, nameOf)) {
                is Relationships.OtherEnd.Named -> end.name
                // #51: saying so keeps the row about a person. Falling back to
                // the type makes the type read as the subject.
                Relationships.OtherEnd.Unnamed -> unknownEnd
                Relationships.OtherEnd.Missing -> slug(d.string("type").orEmpty())
            }
        }
        if (own.isNotBlank()) return own
        // Nothing of their own. The type is worth borrowing only where it is
        // not already written next to the row - a pet's species and a gift's
        // status are, on the sheet and in the export both, and "Gato" above
        // "Gato · siamés" is a row that says one word twice. Read off the
        // screen rather than reasoned about: it looked silly.
        val byType = when (i.kind) {
            Kind.ACTIVITY -> slug(d.string("kind").orEmpty())
            // The line underneath a date is the date, so the kind of date is
            // new information rather than an echo.
            Kind.DATE -> slug(d.string("kind").orEmpty())
            Kind.LIFE_EVENT -> slug(d.string("type").orEmpty())
            else -> ""
        }
        return byType.ifBlank { fallback }
    }

    /**
     * A life event's date, as much of it as is known and no more.
     *
     * Padding a missing month out to January reads as a date somebody gave,
     * which is the whole reason the server stores the parts rather than a
     * timestamp. The three shapes are returned as a choice rather than a
     * string, because only the caller has the words for "May 2011".
     */
    sealed interface EventDate {
        data object None : EventDate
        data class Year(val year: Int) : EventDate
        data class MonthYear(val month: Int, val year: Int) : EventDate
        data class DayMonthYear(val day: Int, val month: Int, val year: Int) : EventDate
    }

    fun eventDate(d: JsonValue.Obj?): EventDate {
        val year = d?.long("year")?.toInt() ?: return EventDate.None
        val month = d.long("month")?.toInt() ?: return EventDate.Year(year)
        val day = d.long("day")?.toInt() ?: return EventDate.MonthYear(month, year)
        return EventDate.DayMonthYear(day, month, year)
    }
}
