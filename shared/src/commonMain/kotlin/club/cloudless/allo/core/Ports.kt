package club.cloudless.allo.core

/**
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

/** Local storage of the relationship rows and of what is still to be sent. */
interface LocalStore {
    fun cursor(book: String): Long
    fun setCursor(book: String, seq: Long)

    fun item(localId: String): Item?
    fun itemByRemoteId(kind: Kind, remoteId: String): Item?
    fun upsertItem(item: Item)
    fun deleteItem(localId: String)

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
data class DavSync(val changed: List<DavRef>, val removed: List<String>, val token: String?)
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
