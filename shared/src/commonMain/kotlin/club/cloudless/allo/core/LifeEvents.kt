package club.cloudless.allo.core

/**
 * The life event catalogue, and the rules an event has to satisfy before it is
 * worth queueing.
 *
 * Copied from the server for the same reason the relationship catalogue is
 * (see [Relationships]): the slug is validated in Go and an unknown one is
 * **refused**, the phone writes offline, and a create the server refuses is
 * deleted rather than parked. The server's own note on the list says it is
 * deliberately short - eighteen events that earn a glyph, and `other` with a
 * title for everything else - so copying it is copying a list that is not
 * meant to grow every release.
 *
 * An unknown slug coming the other way is shown as itself, never hidden: a
 * phone older than its server must still let somebody read and delete what
 * they recorded.
 */
object LifeEvents {
    /** One entry: the slug stored in `type` and the group a picker sections by. */
    data class Type(val slug: String, val group: String, val emoji: String)

    const val WORK = "work"
    const val HOME = "home"
    const val FAMILY = "family"
    const val HEALTH = "health"
    const val EDUCATION = "education"
    const val TRAVEL = "travel"
    const val OTHER = "other"

    /**
     * The served order, not alphabetical. The server says why: every client
     * relabels the groups into its own language, where alphabetical is a
     * different order, and a catalogue that reshuffles itself per language is
     * one nobody can learn.
     */
    val groups = listOf(WORK, HOME, FAMILY, HEALTH, EDUCATION, TRAVEL, OTHER)

    /**
     * Grouped in the served order and alphabetical by slug inside each group,
     * which is how `GET life-event-types` answers.
     *
     * The glyphs are the web app's (`event-labels.ts`), kept because they are
     * what makes a history skimmable down its left edge, and because two
     * clients picking different emoji for a wedding is two apps for one diary.
     */
    val catalogue = listOf(
        Type("left_job", WORK, "📦"),
        Type("new_job", WORK, "💼"),
        Type("promotion", WORK, "📈"),
        Type("retired", WORK, "🎣"),
        Type("bought_home", HOME, "🏠"),
        Type("moved", HOME, "🚚"),
        Type("bereavement", FAMILY, "🕯️"),
        Type("child_born", FAMILY, "👶"),
        Type("engaged", FAMILY, "💐"),
        Type("married", FAMILY, "💍"),
        Type("separated", FAMILY, "💔"),
        Type("diagnosis", HEALTH, "🩺"),
        Type("recovered", HEALTH, "🌱"),
        Type("surgery", HEALTH, "🏥"),
        Type("graduated", EDUCATION, "🎓"),
        Type("started_studies", EDUCATION, "📚"),
        Type("trip", TRAVEL, "✈️"),
        Type("other", OTHER, "📌"),
    )

    private val bySlug = catalogue.associateBy { it.slug }

    fun known(slug: String): Boolean = slug in bySlug

    /** The glyph for a slug, with a pin for one this build has no wording for. */
    fun emojiOf(slug: String?): String = bySlug[slug]?.emoji ?: "📌"

    /** Somebody who was there: a sheet in this book, or a written name. */
    data class Participant(val contact: String?, val name: String?, val role: String?)

    /** What is wrong with an event, named so a screen can say which. */
    enum class Problem { UNKNOWN_TYPE, NO_YEAR, DAY_WITHOUT_MONTH, BAD_DATE, NO_PARTICIPANTS, PARTICIPANT_WITHOUT_END, PARTICIPANT_BOTH_ENDS, PARTICIPANT_TWICE }

    /**
     * Null when the server would accept this event.
     *
     * Each case is one of `normaliseLifeEvent`'s refusals, in the same order,
     * so the two can be read side by side.
     */
    fun check(type: String, year: Int?, month: Int?, day: Int?, participants: List<Participant>): Problem? {
        if (!known(type.trim())) return Problem.UNKNOWN_TYPE
        if (year == null || year !in 1..9999) return Problem.NO_YEAR
        if (month == null) {
            // "Some day in a month I did not give" is not a date.
            if (day != null) return Problem.DAY_WITHOUT_MONTH
        } else {
            if (month !in 1..12) return Problem.BAD_DATE
            if (day != null && day !in 1..CivilDate.daysInMonth(year, month)) return Problem.BAD_DATE
        }
        // An event nobody was at belongs to no sheet and can only be reached by
        // its id, which is why the server refuses it rather than filing it.
        if (participants.isEmpty()) return Problem.NO_PARTICIPANTS
        val seen = mutableSetOf<String>()
        for (p in participants) {
            val contact = p.contact?.trim().orEmpty()
            val name = p.name?.trim().orEmpty()
            when {
                contact.isEmpty() && name.isEmpty() -> return Problem.PARTICIPANT_WITHOUT_END
                contact.isNotEmpty() && name.isNotEmpty() -> return Problem.PARTICIPANT_BOTH_ENDS
                contact.isNotEmpty() && !seen.add(contact) -> return Problem.PARTICIPANT_TWICE
            }
        }
        return null
    }

    /**
     * The input the API takes.
     *
     * Empty text is left out rather than sent as "", the way [Relationships.input]
     * leaves out the end it does not use: the server trims and stores what it is
     * given, and a row full of empty strings is a row that reads as written-in
     * blanks on every other client.
     */
    fun input(
        type: String,
        year: Int,
        month: Int?,
        day: Int?,
        title: String,
        place: String,
        description: String,
        participants: List<Participant>,
    ): JsonValue.Obj {
        val date = buildMap<String, JsonValue> {
            put("year", JsonValue.Num(year.toString()))
            if (month != null) put("month", JsonValue.Num(month.toString()))
            if (month != null && day != null) put("day", JsonValue.Num(day.toString()))
        }
        return JsonValue.Obj(buildMap {
            put("type", JsonValue.Str(type.trim()))
            put("date", JsonValue.Obj(date))
            for ((k, v) in listOf("title" to title, "place" to place, "description" to description)) {
                if (v.trim().isNotEmpty()) put(k, JsonValue.Str(v.trim()))
            }
            put("participants", participantsJson(participants))
        })
    }

    /**
     * The guest list as the API takes it.
     *
     * Its own function because a row is written back with one name taken out
     * as well as written from a form (#147), and a guest list that is built
     * one way on the way in and another way on the way back is two shapes for
     * one field.
     */
    fun participantsJson(participants: List<Participant>): JsonValue.Arr = JsonValue.Arr(
        participants.map { p ->
            val contact = p.contact?.trim().orEmpty()
            val name = p.name?.trim().orEmpty()
            val role = p.role?.trim().orEmpty()
            JsonValue.Obj(buildMap {
                if (contact.isNotEmpty()) put("contact", JsonValue.Str(contact))
                if (name.isNotEmpty()) put("name", JsonValue.Str(name))
                if (role.isNotEmpty()) put("role", JsonValue.Str(role))
            })
        },
    )

    /**
     * A date typed as much of it as is remembered: `1998`, `6/1998`,
     * `5/6/1998`, or the ISO forms `1998-06` and `1998-06-05`. Returns year,
     * month (or null) and day (or null); null when it is not a date.
     *
     * A year on its own is the point of the field. The server takes one
     * because somebody knows the year they moved house and not the week, and a
     * form that demands a day gets a day somebody made up.
     *
     * [style] decides only which of the two numbers in `5/6/1998` is the day;
     * `6/1998` is a month and a year in either order, and the ISO form is the
     * same everywhere. As in [Formats.parseDay], an order that produces a day
     * that cannot exist falls back to the other one.
     */
    fun parseWhen(text: String, style: Formats.Style = Formats.EUROPEAN): Triple<Int, Int?, Int?>? {
        val t = text.trim()
        val iso = Regex("^(\\d{4})(?:-(\\d{1,2})(?:-(\\d{1,2}))?)?$").find(t)
        val slash = Regex("^(?:(?:(\\d{1,2})/)?(\\d{1,2})/)?(\\d{4})$").find(t)
        val (y, m, d) = when {
            iso != null -> iso.groupValues.let { Triple(it[1], it[2], it[3]) }
            // The year is always last; the two before it are whichever way
            // round this reader writes them.
            slash != null -> slash.groupValues.let {
                if (it[1].isEmpty() || style.dayFirst) Triple(it[3], it[2], it[1]) else Triple(it[3], it[1], it[2])
            }
            else -> return null
        }
        val year = y.toIntOrNull() ?: return null
        if (year !in 1..9999) return null
        val whole = whenParts(year, m.toIntOrNull(), d.toIntOrNull())
        // Read the other way round rather than refused: the 17th month is not
        // a date in any order, and "not a real day" is not an answer to it.
        return whole ?: if (slash != null && slash.groupValues[1].isNotEmpty()) {
            whenParts(year, d.toIntOrNull(), m.toIntOrNull())
        } else {
            null
        }
    }

    private fun whenParts(year: Int, month: Int?, day: Int?): Triple<Int, Int?, Int?>? {
        if (month != null && month !in 1..12) return null
        if (day != null && (month == null || day !in 1..CivilDate.daysInMonth(year, month))) return null
        return Triple(year, month, day)
    }

    /** The participants of a stored row, as the server writes them back. */
    fun participantsOf(data: JsonValue.Obj): List<Participant> =
        data.array("participants").orEmpty().mapNotNull { it as? JsonValue.Obj }.map {
            Participant(it.string("contact"), it.string("name"), it.string("role"))
        }

    /** True when [uid] was at this event. */
    fun involves(data: JsonValue.Obj, uid: String): Boolean =
        participantsOf(data).any { it.contact == uid }

    /**
     * When the event happened, as a sort key, or null for a row with no usable
     * year.
     *
     * A missing month or day counts as the first, which is the server's own
     * `sortKey()`. It is the date the event is filed under, not a claim that it
     * happened on the first of January.
     */
    fun happenedAt(data: JsonValue.Obj): Long? {
        val d = data.obj("date") ?: return null
        val year = d.long("year")?.toInt() ?: return null
        val month = d.long("month")?.toInt() ?: 1
        val day = d.long("day")?.toInt() ?: 1
        if (month !in 1..12 || day !in 1..CivilDate.daysInMonth(year, month)) return null
        return CivilDate(year, month, day).toEpochDay() * 86_400L
    }
}
