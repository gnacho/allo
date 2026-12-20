package club.cloudless.allo.core

/**
 * The rules a journal entry has to satisfy, and the five moods it can be
 * filed under.
 *
 * Checked here for the reason given in [Relationships]: the phone writes
 * offline and a create the server refuses is deleted rather than parked, so
 * what the server would refuse has to be refused in the form. An entry is the
 * worst thing to lose that way - it is the only kind in this app whose content
 * is writing rather than a field somebody can type again from memory.
 */
object Journal {
    /**
     * Best to worst, so a row of buttons reads as a scale rather than a menu.
     * The server's own list and order (`normaliseMood`), and the web app's.
     */
    val moods = listOf("great", "good", "ok", "down", "awful")

    /** The glyph per mood, as in the web app (`event-labels.ts`). */
    fun emojiOf(mood: String?): String = when (mood) {
        "great" -> "😄"
        "good" -> "🙂"
        "ok" -> "😐"
        "down" -> "😔"
        "awful" -> "😢"
        else -> ""
    }

    /** What is wrong with an entry, named so a screen can say which. */
    enum class Problem { NO_DATE, BAD_DATE, EMPTY, UNKNOWN_MOOD }

    /**
     * Null when the server would accept this entry.
     *
     * The date has to be a whole day: the server's note says an entry about
     * "some month in 2011" is a note, and the module has notes.
     */
    fun check(year: Int?, month: Int?, day: Int?, title: String, body: String, mood: String?): Problem? {
        if (year == null || month == null || day == null) return Problem.NO_DATE
        if (year !in 1..9999 || month !in 1..12 || day !in 1..CivilDate.daysInMonth(year, month)) return Problem.BAD_DATE
        // Written in, not merely dated: an entry with neither is a day with
        // nothing said about it.
        if (title.trim().isEmpty() && body.trim().isEmpty()) return Problem.EMPTY
        val m = mood?.trim().orEmpty()
        if (m.isNotEmpty() && m !in moods) return Problem.UNKNOWN_MOOD
        return null
    }

    /**
     * The input the API takes.
     *
     * An empty mood is left out rather than sent: the server says an entry
     * written without one must not be filed as "ok", which is an answer the
     * writer did not give.
     */
    fun input(year: Int, month: Int, day: Int, title: String, body: String, mood: String?, mentions: List<String>): JsonValue.Obj =
        JsonValue.Obj(buildMap {
            put("date", JsonValue.Obj(mapOf(
                "year" to JsonValue.Num(year.toString()),
                "month" to JsonValue.Num(month.toString()),
                "day" to JsonValue.Num(day.toString()),
            )))
            if (title.trim().isNotEmpty()) put("title", JsonValue.Str(title.trim()))
            if (body.trim().isNotEmpty()) put("body", JsonValue.Str(body.trim()))
            mood?.trim()?.takeIf { it.isNotEmpty() }?.let { put("mood", JsonValue.Str(it)) }
            // Deduplicated here as well as there: the server drops a repeat
            // rather than refusing it, so sending one is a silent difference
            // between what the phone shows and what it stored.
            put("mentions", JsonValue.Arr(mentions.map { it.trim() }.filter { it.isNotEmpty() }.distinct().map(JsonValue::Str)))
        })

    /** The contacts an entry names. */
    fun mentionsOf(data: JsonValue.Obj): List<String> =
        data.array("mentions").orEmpty().mapNotNull { (it as? JsonValue.Str)?.value }

    /** True when [uid] is named in this entry. */
    fun mentions(data: JsonValue.Obj, uid: String): Boolean = uid in mentionsOf(data)

    /** The day the entry is about, as a sort key, or null for an unusable date. */
    fun writtenAbout(data: JsonValue.Obj): Long? {
        val d = data.obj("date") ?: return null
        val year = d.long("year")?.toInt() ?: return null
        val month = d.long("month")?.toInt() ?: return null
        val day = d.long("day")?.toInt() ?: return null
        if (month !in 1..12 || day !in 1..CivilDate.daysInMonth(year, month)) return null
        return CivilDate(year, month, day).toEpochDay() * 86_400L
    }
}
