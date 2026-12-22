package club.cloudless.allo.core

/**
 * Where a relationship row lives when it lives in a file, and what the phone
 * should do about the files it finds.
 *
 * The shape, and why (measured on #61):
 *
 * - **One directory per contact**, not one per kind. The whole point of the
 *   file transport is that a sync can ask "did anything under here change"
 *   instead of listing everything, and that only pays off if what changed is
 *   under a directory nobody else wrote to. A directory per kind puts every
 *   contact's notes together, so it moves whenever anybody writes a note.
 * - **Named by UID**, never by the displayed name. Vinci keys its folders by
 *   display name, which means renaming somebody orphans their history and two
 *   people called the same thing share a folder. A UID does neither.
 * - **The directory name is a hint; the file is the truth.** Which contact a
 *   row belongs to is read out of the row's own JSON, never out of the path.
 *   So a UID that cannot be a directory name, or two UIDs that a
 *   case-insensitive server would fold into one directory, cost tidiness and
 *   nothing else: the rows still land on the right people.
 * - **The kind is in the file name**, because it is the one thing not in the
 *   row's JSON - the module carries it in the change feed instead.
 *
 * No index file anywhere. The server keeps the last-changed marker already,
 * in the etags, and maintains it itself; a copy of it up there would be state
 * written by clients that two phones can disagree about, which is the exact
 * thing that goes wrong when one of them has been offline.
 */
object FileLayout {

    /** Everything this app writes ends in this, so a stray file is ignorable. */
    const val SUFFIX = ".json"

    /**
     * The directory for rows that belong to the book rather than to a person
     * (life events, the journal).
     *
     * Leading underscore so it sorts away from the UIDs and so it cannot
     * collide with one: a vCard UID is free text, but one that is exactly
     * `_book` is somebody going out of their way.
     */
    const val BOOK_DIR = "_book"

    /**
     * The directory one address book's rows live in, under the app's own
     * folder.
     *
     * The book's last path segment, which is what somebody would recognise,
     * plus a hash of the whole href, which is what makes it unique. The hash
     * is not decoration: an account can hold `/addressbooks/users/me/contacts/`
     * and a shared `/addressbooks/users/someone/contacts/` at once, and two
     * books sharing a directory would make each sync read the other's rows as
     * missing and delete them.
     *
     * Always, rather than only when a collision exists, because a name that
     * changes when an unrelated book is added is a name that moves every row
     * in the book.
     */
    fun bookDir(book: String): String {
        // Trimmed before hashing, not only before naming: the same book is
        // written with and without its trailing slash in different places, and
        // two hashes for it would be two directories holding half the rows
        // each, with each sync deleting what the other wrote.
        val key = book.trimEnd('/')
        return "${safe(key.substringAfterLast('/').ifEmpty { "book" })}-${hash(key)}"
    }

    /**
     * FNV-1a, 32 bits, as eight hex digits.
     *
     * A hash and not a counter because it has to be the same on every phone
     * and after every reinstall, with nothing stored anywhere to agree on.
     * Collisions are possible and harmless here: it only ever separates the
     * books of one account, and the row's own JSON still says which book it
     * belongs to.
     */
    private fun hash(s: String): String {
        var h = 0x811C9DC5u
        for (c in s) for (b in c.utf8()) {
            h = h xor b.toUInt()
            h *= 0x01000193u
        }
        return h.toString(16).padStart(8, '0')
    }

    /** A row's path inside the book's root, directory included. */
    fun path(item: Item): String = "${dir(item.kind, item.contact)}/${name(item.kind, item.localId)}"

    fun dir(kind: Kind, contact: String?): String =
        if (kind.bookScoped || contact.isNullOrEmpty()) BOOK_DIR else safe(contact)

    /**
     * The file name: kind, then the id the phone gave the row.
     *
     * The local id and not the server's name for it, because the file *is* the
     * server's name for it - a row has to know where to be written before the
     * server has said anything about it. Local ids are UUIDs, so they need no
     * escaping and cannot collide.
     */
    fun name(kind: Kind, localId: String): String = "${kind.wire}-$localId$SUFFIX"

    /** What a file name says about itself, or null when it is not one of ours. */
    data class Ref(val kind: Kind, val localId: String)

    fun parse(fileName: String): Ref? {
        if (!fileName.endsWith(SUFFIX)) return null
        val stem = fileName.removeSuffix(SUFFIX)
        // Longest wire name first, so `life_event` is not read as something
        // shorter that happens to be a prefix of it.
        val kind = Kind.entries.sortedByDescending { it.wire.length }
            .firstOrNull { stem.startsWith(it.wire + "-") } ?: return null
        val id = stem.removePrefix(kind.wire + "-")
        return if (id.isEmpty()) null else Ref(kind, id)
    }

    /**
     * The kind-looking part of a name this build cannot place, or null when
     * the name is not shaped like one of ours at all (#144).
     *
     * Needed because "not one of ours" covers two different things that look
     * the same from here: somebody else's file in the same folder, which is
     * none of this app's business, and a row written by a newer build of this
     * app, which is. They cannot be told apart for certain - so the shape is
     * the test, and what it answers is only ever written down, never acted on
     * until the name turns out to be a kind.
     */
    fun unknownKind(fileName: String): String? {
        if (!fileName.endsWith(SUFFIX) || parse(fileName) != null) return null
        val stem = fileName.removeSuffix(SUFFIX)
        val dash = stem.indexOf('-')
        return if (dash <= 0 || dash == stem.length - 1) null else stem.substring(0, dash)
    }

    /**
     * A UID as a directory name.
     *
     * Percent-encoding, keeping the characters that are safe everywhere and
     * encoding the rest, so an ordinary UID stays readable to somebody looking
     * at their own files and an awkward one is still a single path segment.
     * `urn:uuid:…` becomes `urn%3Auuid%3A…`, which is ugly and correct.
     *
     * Not reversed anywhere: see the note at the top about the directory being
     * a hint. This only has to be a function, not an injection.
     */
    fun safe(uid: String): String = buildString {
        for (c in uid) {
            if (c.isSafe()) append(c) else for (b in c.utf8()) append('%').append(hex(b))
        }
    }

    /**
     * The name of a directory as this app would have written it, whatever the
     * server called it back.
     *
     * A server is free to answer a PROPFIND with the href encoded differently
     * from the way it was asked for: `%3A` or `%3a`, or a colon left as a
     * colon because a colon is legal in a path segment. All three are the same
     * directory, and comparing them as text would make the phone descend into
     * one it has already read and, worse, see no directory where its rows live
     * and conclude somebody deleted them.
     *
     * So every name is put through the same mill before it is compared or
     * stored: decode whatever arrived, then encode it the one way this app
     * encodes things. Idempotent by construction, because [safe] never emits a
     * `%` except as an escape.
     */
    fun canonical(name: String): String = safe(decode(name))

    /** Percent-decoding, UTF-8, leaving anything malformed as it stands. */
    fun decode(s: String): String {
        if ('%' !in s) return s
        val bytes = mutableListOf<Int>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val b = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (b != null) { bytes += b; i += 3; continue }
            }
            // Not an escape: its own UTF-8 bytes, so the two halves of the
            // string are put back together the same way.
            for (b in c.utf8()) bytes += b
            i++
        }
        return utf8String(bytes)
    }

    /** UTF-8 bytes back to text, replacing anything that is not valid. */
    private fun utf8String(bytes: List<Int>): String = buildString {
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i]
            fun cont(n: Int): Boolean = i + n < bytes.size && (1..n).all { bytes[i + it] and 0xC0 == 0x80 }
            when {
                b < 0x80 -> { append(b.toChar()); i++ }
                b and 0xE0 == 0xC0 && cont(1) -> {
                    append((((b and 0x1F) shl 6) or (bytes[i + 1] and 0x3F)).toChar()); i += 2
                }
                b and 0xF0 == 0xE0 && cont(2) -> {
                    append((((b and 0x0F) shl 12) or ((bytes[i + 1] and 0x3F) shl 6) or (bytes[i + 2] and 0x3F)).toChar())
                    i += 3
                }
                b and 0xF8 == 0xF0 && cont(3) -> {
                    val cp = ((b and 0x07) shl 18) or ((bytes[i + 1] and 0x3F) shl 12) or
                        ((bytes[i + 2] and 0x3F) shl 6) or (bytes[i + 3] and 0x3F)
                    val v = cp - 0x10000
                    append((0xD800 + (v shr 10)).toChar()); append((0xDC00 + (v and 0x3FF)).toChar())
                    i += 4
                }
                else -> { append('\uFFFD'); i++ }
            }
        }
    }

    private fun Char.isSafe(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '-' || this == '_' || this == '.'

    /** The bytes of one character, because a path is bytes on the far end. */
    internal fun Char.utf8(): List<Int> {
        val cp = code
        return when {
            cp < 0x80 -> listOf(cp)
            cp < 0x800 -> listOf(0xC0 or (cp shr 6), 0x80 or (cp and 0x3F))
            else -> listOf(0xE0 or (cp shr 12), 0x80 or ((cp shr 6) and 0x3F), 0x80 or (cp and 0x3F))
        }
    }

    private fun hex(b: Int): String = "0123456789ABCDEF".let { "${it[(b shr 4) and 0xF]}${it[b and 0xF]}" }

    // --- Deciding ------------------------------------------------------------

    /**
     * What to do about one directory whose etag moved.
     *
     * @param present every entry the server listed in it, collections included.
     * @param mine the rows the phone holds under that same directory.
     */
    data class Plan(
        /** File names to read, because they are new or their etag moved. */
        val fetch: List<String>,
        /** Local ids of rows the server no longer has. */
        val remove: List<String>,
    ) {
        val isEmpty: Boolean get() = fetch.isEmpty() && remove.isEmpty()
    }

    fun plan(present: List<FileRef>, mine: List<Item>): Plan {
        val files = present.filter { !it.collection }.associate { it.href.substringAfterLast('/') to it.etag }

        // Matched by the name a row would be written under, both ways round.
        // Not by the id inside the file name on its own: that would make
        // `gift-L1.json` answer for a note called L1, and a row's kind is
        // half of what its file says.
        val held = mine.associateBy { name(it.kind, it.localId) }

        val fetch = files.keys.filter { fileName ->
            parse(fileName) ?: return@filter false
            val row = held[fileName]
            // Never seen, or seen at a version that is not the one up there.
            // A server that sends no etag means every sync reads the file
            // again, which is wasteful and still correct - better than
            // deciding it is unchanged on no evidence.
            row == null || row.etag == null || row.etag != files[fileName]
        }.sorted()

        // A directory is listed whole, so a row of ours whose file is not in
        // the listing is a row somebody deleted. Files this version cannot
        // read are simply not ours: they answer for no row, and they condemn
        // none either.
        //
        // Except a row that has never been sent: there is nothing of it up
        // there to be missing, and it is waiting in the queue to be written.
        // Reading its absence as a deletion would mean a sync quietly eating
        // whatever somebody wrote while they had no signal.
        val remove = held.filterKeys { it !in files }.values
            .filter { it.remoteId != null }
            .map { it.localId }
            .sorted()

        return Plan(fetch, remove)
    }
}
