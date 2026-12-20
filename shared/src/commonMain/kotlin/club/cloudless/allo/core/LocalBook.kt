package club.cloudless.allo.core

/**
 * The address book that lives on this phone and nowhere else.
 *
 * The app is a personal CRM first and an OpenCloud client second: somebody who
 * has no account, or has not connected one yet, still has contacts, notes and
 * reminders. Those rows need a `book`, because every table is keyed by one, so
 * there is a book that belongs to the phone.
 *
 * Its id is deliberately **not** shaped like anything the server can hand out.
 * A server book is a collection path and therefore starts with `/`; this one
 * starts with `local:`, which is not a path and cannot be turned into a URL by
 * accident. That is what keeps the two apart in the only places where mixing
 * them would be silent rather than loud:
 *
 * - sync iterates the connection's books, so a local book is never in that list
 *   and cannot reach a request;
 * - disconnecting wipes the copy of the account's data and leaves local rows
 *   alone, because they were never the account's to lose;
 * - `ConnectionCode.decode` refuses books that are not collection paths, so a
 *   code cannot claim to carry a local book and get the two confused.
 */
object LocalBook {
    /** Prefix of every book that belongs to this phone. */
    const val PREFIX = "local:"

    /**
     * The one local book there is for now.
     *
     * It ends with `/` because hrefs are built as `book + uid + ".vcf"`, and a
     * contact keyed `local:defaultada.vcf` would be unreadable in a log for no
     * reason. Nothing else depends on the shape.
     */
    const val ID = "${PREFIX}default/"

    /** Whether these rows belong to the phone rather than to an account. */
    fun isLocal(book: String): Boolean = book.startsWith(PREFIX)

    /**
     * Whether a book is a server collection path, which is the only thing a
     * connection code is allowed to carry. The relationship module keys its
     * state by exactly this string, and CardDAV resolves it against the server
     * origin, so anything that is not a path is not a book: it is a mistake
     * that would otherwise become a request to a URL nobody meant to build.
     */
    fun isServerCollection(book: String): Boolean = book.startsWith("/")

    /**
     * Which books are worth offering a choice between.
     *
     * The phone's own is always there to be written to, but it is only worth
     * naming when it holds something or is the one being read: an account owner
     * who never used it should not have to look at it, and somebody without an
     * account has nothing to choose from, so the picker disappears rather than
     * showing a single option.
     *
     * Here rather than in a screen because two screens ask the same question
     * and had drifted apart: one of them was still reading the account's books
     * directly and so could never offer this one at all.
     */
    fun listed(all: List<String>, current: String, localHasRows: Boolean): List<String> =
        all.filter { !isLocal(it) || it == current || localHasRows }
}
