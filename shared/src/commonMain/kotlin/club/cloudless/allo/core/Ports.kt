package club.cloudless.allo.core

/*
 * The edges of the core. The app implements them with Ktor and SQLDelight;
 * the tests implement them with plain maps. Nothing in the core knows about
 * HTTP or SQL.
 */

/** The ocapps `prm` module. Implementations throw [OfflineException] when the
 *  server could not be reached and [ServerException] when it answered no. */
interface PrmRemote {
    suspend fun changes(book: String, since: Long, limit: Int = 500): ChangePage
    suspend fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj): JsonValue.Obj
    suspend fun update(kind: Kind, id: String, input: JsonValue.Obj): JsonValue.Obj
    suspend fun delete(kind: Kind, id: String)
    suspend fun dismissReminder(id: String): JsonValue.Obj
}

/**
 * Plain WebDAV, for the file fallback: no CardDAV, no sync-collection, nothing
 * the server has to have installed. Hrefs are paths on the server and the
 * implementation adds the origin, as in [DavRemote].
 *
 * Measured against a real ownCloud-family server before this existed (#61):
 * `REPORT sync-collection` on a files collection answers 400, and
 * `supported-report-set` is not there at all - so the only thing to work with
 * is PROPFIND and etags. Etags do propagate upwards, which is what makes the
 * descent in [FileSync] possible.
 */
interface FileRemote {
    /**
     * PROPFIND for etags. [children] is Depth 1, which includes the collection
     * itself as the first entry; without it, Depth 0 - the cheap question
     * "has anything under here changed at all".
     *
     * A collection that is not there answers 404, which is a [ServerException]
     * and not an error: it means nothing has ever been written for this book.
     */
    suspend fun list(href: String, children: Boolean): Listing

    /** GET. The body, or null when the file is no longer there. */
    suspend fun read(href: String): String?

    /**
     * PUT. With [ifMatch] the write only happens if the server still has that
     * version; with [create] only if there is nothing there yet. Either
     * refusal is [ServerException] 412. Returns the new etag when the server
     * sends one - some do not, and then the next sync reads the file back.
     */
    suspend fun write(href: String, body: String, ifMatch: String?, create: Boolean): String?

    suspend fun remove(href: String, ifMatch: String?)

    /** MKCOL, including any parents. Doing nothing when it is already there. */
    suspend fun makeCollection(href: String)
}

/** One entry of a PROPFIND. */
data class FileRef(val href: String, val etag: String?, val collection: Boolean)

/**
 * The answer to a PROPFIND: what it listed, and how much of it could not be
 * read.
 *
 * [refused] is the count of responses the server returned with a status of its
 * own that was not a success - a 403 on one folder, a 404 on another. They
 * used to be filtered out and forgotten, which made "the server listed nothing"
 * and "the server refused everything" the same value: an empty list. Sync works
 * out what was deleted by subtracting what was listed from what the phone
 * holds, so those two being the same value meant a refusal deleted a book.
 * Issue #93.
 */
data class Listing(val refs: List<FileRef>, val refused: Int = 0)

/**
 * Changes a build met and could not read, kept so a build that can read them
 * knows where to go back to (#144).
 *
 * @param from the oldest sequence number skipped, which is where a rewind goes
 *   back to - one before it, so that entry is read again - or [WHOLE_BOOK]
 *   when the transport counts in etags rather than sequence numbers.
 * @param kinds the wire names that were skipped, since "do I know this one
 *   now?" is the question asked later and a sequence number cannot answer it.
 */
data class Unknown(val from: Long, val kinds: List<String>) {
    companion object {
        /**
         * What [from] says when the transport has no log to rewind: read the
         * book again, all of it. The file transport is kept out of reading a
         * directory by the etag of the directory, and a file it never read
         * does not change that etag, so there is no smaller place to go back
         * to than the book itself.
         */
        const val WHOLE_BOOK = 0L
    }
}

/** Local storage of the relationship rows and of what is still to be sent. */
interface LocalStore {
    fun cursor(book: String): Long
    fun setCursor(book: String, seq: Long)

    /**
     * Records where this book's rows live, once: the transport's wire name and,
     * when it is files, the root they are written under. Written by the first
     * sync and by [TransportMove].
     */
    fun setTransport(book: String, transport: String, fileBase: String?)

    /**
     * The oldest change of this book that no version so far could read, and
     * the wire names it could not read, or null when nothing was skipped -
     * which is every book until a server starts writing a kind this build has
     * never heard of (#144).
     */
    fun unknown(book: String): Unknown?

    /** Remembers one skipped change. The oldest sequence number wins. */
    fun noteUnknown(book: String, seq: Long, kind: String)

    /** Forgets them, because they have been read. */
    fun clearUnknown(book: String)

    /**
     * The etag last seen for one directory of files, or null when the phone
     * has never looked in it. An empty [path] is the book's own root.
     */
    fun dirEtag(book: String, path: String): String?
    fun setDirEtag(book: String, path: String, etag: String?)
    fun forgetDir(book: String, path: String)

    /** Forget every directory of one book, so the next sync reads it whole. */
    fun forgetBookDirs(book: String)

    fun item(localId: String): Item?
    fun itemByRemoteId(kind: Kind, remoteId: String): Item?
    fun upsertItem(item: Item)

    /**
     * The row as a server has it, leaving this phone's refusal alone (#270).
     *
     * Every pull writes rows it built out of an answer, and a server's answer
     * carries nothing about a refusal, so [upsertItem] wrote those columns back
     * as null - erasing the mark, the status, the server's own words and the
     * only copy of what somebody typed.
     *
     * Which is worse than it sounds, because the two meet by design: a content
     * 4xx drops the op, marks the row and reads the book again from the start
     * so the phone stops showing an edit that will never land. The re-read the
     * refusal asks for was the thing taking the mark away, in the same run,
     * leaving the server's older wording on screen and nothing anywhere saying
     * why. Measured in #270 on both transports.
     *
     * [data] still becomes the server's: that part was always deliberate. What
     * a pull has no opinion about is words this phone is holding and has
     * nowhere left to send.
     */
    fun upsertItemFromServer(item: Item)

    fun deleteItem(localId: String)

    /**
     * Records that the server refused what this row carried (#138).
     *
     * One statement rather than reading the row back and writing it out: the
     * outbox is holding the op that was refused, not the row, and the row is
     * not otherwise changing.
     *
     * @param input what the refused op carried, for an edit, and null for a
     *   create - where the row itself is still what was written (#234).
     */
    fun markItemRejected(localId: String, at: Long, status: Int, reason: String, input: JsonValue.Obj? = null)

    /** Every refused row, newest first, for the screen that lists them. */
    fun rejectedItems(): List<Item>

    /** Every row of one book, for working out which of them the server no
     *  longer has. */
    fun items(book: String): List<Item>

    /** Pending operations, oldest first. */
    fun pendingOps(): List<PendingOp>
    fun enqueue(op: PendingOp)
    fun replaceOp(op: PendingOp)
    fun removeOp(opId: Long)
    fun nextOpId(): Long

    /** Runs [block] atomically: a page of changes is applied whole or not at all. */
    fun <T> transaction(block: () -> T): T
}

/** CardDAV, for the contacts themselves. Books and hrefs are paths on the
 *  server (`/…/addressbook/`, `/…/addressbook/uid.vcf`); the implementation
 *  adds the origin. */
interface DavRemote {
    /** RFC 6578 sync-collection. A null [token] asks for everything. Throws
     *  [ServerException] with 403 or 409 when the server no longer accepts the
     *  token, which means: start again from null. */
    suspend fun syncCollection(book: String, token: String?): DavSync
    suspend fun multiget(book: String, hrefs: List<String>): List<DavCard>
    /** Writes a card. With [ifMatch] the write only happens if the server still
     *  has that version; with [create] only if there is no card at [href] yet
     *  (`If-None-Match: *`). Either refusal is [ServerException] 412. Returns
     *  the new ETag when the server sends one. */
    suspend fun put(href: String, vcard: String, ifMatch: String?, create: Boolean): String?
    suspend fun delete(href: String, ifMatch: String?)
}

data class DavRef(val href: String, val etag: String?)
data class DavSync(
    val changed: List<DavRef>,
    val removed: List<String>,
    val token: String?,
    /**
     * Responses the server refused rather than listed. See [Listing.refused]:
     * a full listing is subtracted from what the phone holds, so one that was
     * partly refused is not evidence of a deletion. Issue #93.
     */
    val refused: Int = 0,
)
data class DavCard(val href: String, val etag: String?, val vcard: String)

/** A contact as the phone keeps it. */
data class StoredContact(
    val href: String,
    val book: String,
    val etag: String?,
    val vcard: String,
    /** Edited on the phone and not yet written to the server. */
    val dirty: Boolean = false,
    /** Created on the phone: there is no version on the server to match. */
    val isNew: Boolean = false,
    /** Deleted on the phone, still to be deleted on the server. */
    val deleted: Boolean = false,
    /** The phone's edit that lost to a newer version on the server. It is kept
     *  so the person can choose it again; [vcard] is the server's version. */
    val conflict: String? = null,
    /**
     * Marked by hand on this phone.
     *
     * Carried here because it lives nowhere else: it is not in the vCard and
     * it is never sent, so a backup is the only way it survives moving to
     * another phone, and it used not to (#212).
     */
    val favorite: Boolean = false,
)

interface ContactStore {
    fun syncToken(book: String): String?
    fun setSyncToken(book: String, token: String?)
    fun contact(href: String): StoredContact?
    fun contacts(book: String): List<StoredContact>
    fun upsertContact(c: StoredContact)
    fun removeContact(href: String)
    fun <T> transaction(block: () -> T): T
}

/**
 * Where the phone is, as far as deciding which civil day it is goes.
 *
 * A port and not a call to a time-zone library because the core compiles with
 * the standard library and nothing else - `tools/test-core-standalone.sh`
 * depends on that - and because a zone is exactly the kind of thing a test
 * needs to state rather than inherit from the machine it runs on. The
 * implementation is one line in the data layer.
 *
 * The offset is asked per instant, not once: it changes twice a year in most
 * of the places this app will be used.
 */
fun interface Zone {
    fun offsetSeconds(epochSeconds: Long): Int

    companion object {
        /** For stored timestamps, which are already midnight UTC of their day. */
        val UTC = Zone { 0 }
    }
}
