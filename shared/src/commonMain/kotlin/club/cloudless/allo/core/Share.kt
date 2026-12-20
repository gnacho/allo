package club.cloudless.allo.core

/**
 * Text handed over by another app, read into something worth filing.
 *
 * Android gives a share two separate things and no rules about either: a
 * subject, which some apps fill in and most do not, and the text itself. A
 * browser sends the page title as the subject and the link as the text. A
 * messaging app sends the message as the text and nothing as the subject. Some
 * apps send the title twice - once as the subject and again as the first line
 * of the text - which is the case worth writing down, because filing it
 * verbatim shows the same sentence twice, once as the row's name and once
 * underneath it.
 *
 * Nothing here decides *what* the text becomes, only how it reads: a note and
 * an activity keep their title in differently named fields, and which of the
 * two a share is filed as belongs to the screen, not to this.
 */
object Share {
    /**
     * @param title the row's name, empty when the sharing app gave nothing to
     *   name it with. Not invented from the body: a note with no title already
     *   shows its first line, so there is nothing to gain by copying that line
     *   into the title and a repetition to lose.
     */
    data class Text(val title: String, val body: String) {
        /** Whether there is anything here at all. */
        val isEmpty: Boolean get() = title.isBlank() && body.isBlank()

        /**
         * The same text with a title it is allowed not to have.
         *
         * A note may be body-only, because a note with no title is shown by
         * its first line. An activity may not: it keeps its title in
         * `summary`, which is the only thing a list of activities shows, so a
         * share with no subject has to give up its first line to name the row
         * - and leaving that line in the body as well prints it twice.
         */
        fun titled(): Text {
            if (title.isNotBlank() || body.isBlank()) return this
            val lines = body.lines()
            return Text(lines.first().trim(), lines.drop(1).joinToString("\n").trim())
        }
    }

    /**
     * Reads a share, or null when it carried nothing - an empty share is
     * nothing to open a filing screen for.
     */
    fun read(subject: String?, text: String?): Text? {
        val title = clean(subject)
        var body = clean(text)
        // The same sentence as subject and as first line, which is what a
        // page shared from a browser often looks like.
        if (title.isNotEmpty() && body.isNotEmpty()) {
            val lines = body.lines()
            if (lines.first().trim() == title) body = lines.drop(1).joinToString("\n").trim()
        }
        val read = Text(title, body)
        return if (read.isEmpty) null else read
    }

    /**
     * Carriage returns go because they travel with text copied from a web page
     * and show up as blank lines everywhere it is read afterwards - the list,
     * the export, the server.
     */
    private fun clean(s: String?): String = s.orEmpty().replace("\r\n", "\n").replace("\r", "\n").trim()
}
