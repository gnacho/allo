package club.cloudless.allo.core

/**
 * What of a refusal can be read out to somebody, and what is only wire (#236).
 *
 * When the server turns a row down, the phone keeps the body of the response
 * so that the screens can say why. The body is whatever arrived, and two
 * things were measured arriving at a phone against a server answering 400 to
 * the PUT of an edit:
 *
 * ```
 * con el modulo    {"message":"body: too long for this server"}
 * con un proxy     300 caracteres de HTML, saltos de linea incluidos
 * ```
 *
 * Both were printed under somebody's note as "Error 400 · <that>". The first
 * has the reason in it, wrapped in punctuation nobody needs to see; the second
 * has no reason in it at all, and three hundred characters of markup is not an
 * explanation, it is a transcript.
 *
 * So this reads a body the way somebody reading the screen would: the words if
 * there are words, and nothing if there are none. Nothing is not a failure
 * here - a screen saying the server gave no reason it could show is telling
 * the truth, and that is the honest end of some refusals.
 *
 * The raw body is not thrown away: it is what the row stores, and this runs
 * where it is shown. A server that starts answering in some new shape can be
 * read out of a database that already holds it.
 */
object Refusals {
    /** Keys that carry a sentence for a person, in the order they are trusted. */
    private val SAYS = listOf("message", "error_description", "detail", "error", "reason")

    /** How much of a reason a card can carry before it stops being read. */
    private const val LIMIT = 200

    /**
     * The words in [body] that can be shown, or `null` if there are none.
     *
     * `null` for an empty body, for markup, and for a body whose fields hold
     * no sentence - an error code on its own says no more than the status
     * already on the card.
     */
    fun readable(body: String?): String? {
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return null
        // Markup first, and before any parsing: an HTML error page can be
        // valid XML, and `<p>Your session may have expired</p>` is a sentence
        // in a transcript rather than something a server said to this phone.
        if (text.startsWith("<")) return null
        if (text.startsWith("{") || text.startsWith("[")) return fromJson(text)
        return tidy(text)
    }

    private fun fromJson(text: String): String? {
        val parsed = try {
            Json.parse(text)
        } catch (e: JsonException) {
            // Not JSON after all, only something that starts like it: a body
            // cut off mid-sentence by the cap on how much is kept, most
            // likely. Whatever is legible in it is still better than nothing,
            // which is why this does not give up here.
            return tidy(text)
        }
        val obj = parsed as? JsonValue.Obj ?: return null
        // The module answers `{"message": ...}`. OCS, which is what an older
        // server or a different app on the same host answers with, buries it
        // two deep instead.
        val ocs = obj.obj("ocs")?.obj("meta")
        for (where in listOfNotNull(obj, ocs)) {
            for (key in SAYS) {
                val said = where.string(key)?.let(::tidy)
                if (said != null) return said
            }
        }
        return null
    }

    /**
     * One line of plain words, or `null` if what is left is not worth a line.
     *
     * Newlines and runs of spaces collapse because the card is one line and a
     * body that arrived formatted would otherwise push the row apart. Over
     * [LIMIT] it is cut at a word, with an ellipsis, rather than mid-word.
     */
    private fun tidy(raw: String): String? {
        val one = raw.split('\n', '\r', '\t', ' ').filter { it.isNotEmpty() }.joinToString(" ").trim()
        if (one.isEmpty()) return null
        // A body that is only a number or a code word says nothing the status
        // on the card does not already say.
        if (one.length < 3) return null
        if (one.length <= LIMIT) return one
        val cut = one.take(LIMIT).substringBeforeLast(' ', one.take(LIMIT))
        return cut.trimEnd(',', ';', ':', '.', ' ') + "…"
    }
}
