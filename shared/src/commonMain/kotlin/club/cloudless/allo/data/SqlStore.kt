package club.cloudless.allo.data

import club.cloudless.allo.core.ContactStore
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Json
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalStore
import club.cloudless.allo.core.PendingOp
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.VCard
import club.cloudless.allo.db.Contact
import club.cloudless.allo.db.OcrmDatabase
import club.cloudless.allo.db.Pending_op

/** The core's storage ports on SQLDelight. */
class SqlStore(private val db: OcrmDatabase) : LocalStore, ContactStore {
    private val q = db.ocrmQueries

    override fun <T> transaction(block: () -> T): T = db.transactionWithResult { block() }

    // --- Book state ----------------------------------------------------------

    private fun ensure(book: String) = q.ensureBook(book)

    override fun cursor(book: String): Long = q.bookState(book).executeAsOneOrNull()?.prm_cursor ?: 0
    override fun setCursor(book: String, seq: Long) { ensure(book); q.setCursor(seq, book) }
    override fun syncToken(book: String): String? = q.bookState(book).executeAsOneOrNull()?.dav_token
    override fun setSyncToken(book: String, token: String?) { ensure(book); q.setDavToken(token, book) }
    fun setLastSync(book: String, at: Long) { ensure(book); q.setLastSync(at, book) }
    fun lastSync(book: String): Long? = q.bookState(book).executeAsOneOrNull()?.last_sync_at

    // --- Items ---------------------------------------------------------------

    override fun item(localId: String): Item? = q.itemByLocalId(localId).executeAsOneOrNull()?.toItem()
    override fun itemByServerId(kind: Kind, serverId: Long): Item? =
        q.itemByServerId(kind.wire, serverId).executeAsOneOrNull()?.toItem()

    override fun upsertItem(item: Item) {
        q.upsertItem(
            item.localId, item.serverId, item.kind.wire, item.book, item.contact,
            Json.write(item.data), item.updatedAt, item.data.long("next_at"),
        )
    }

    override fun deleteItem(localId: String) { q.deleteItem(localId) }

    private fun club.cloudless.allo.db.Item.toItem(): Item? {
        val k = Kind.fromWire(kind) ?: return null
        return Item(local_id, server_id, k, book, contact, Json.parseObject(data_), updated_at)
    }

    // --- Outbox --------------------------------------------------------------

    override fun pendingOps(): List<PendingOp> = q.pendingOps().executeAsList().mapNotNull { it.toOp() }

    override fun enqueue(op: PendingOp) {
        when (op) {
            is PendingOp.Create -> q.insertOp(op.opId, "create", op.localId, op.kind.wire, op.book, op.contact, null, Json.write(op.input))
            is PendingOp.Update -> q.insertOp(op.opId, "update", op.localId, op.kind.wire, null, null, null, Json.write(op.input))
            is PendingOp.Delete -> q.insertOp(op.opId, "delete", op.localId, op.kind.wire, op.book, null, op.serverId, null)
            is PendingOp.Dismiss -> q.insertOp(op.opId, "dismiss", op.localId, op.kind.wire, null, null, null, null)
        }
    }

    override fun replaceOp(op: PendingOp) {
        val input = when (op) {
            is PendingOp.Create -> op.input
            is PendingOp.Update -> op.input
            else -> return
        }
        q.replaceOpInput(Json.write(input), op.opId)
    }

    override fun removeOp(opId: Long) { q.removeOp(opId) }
    override fun nextOpId(): Long = (q.maxOpId().executeAsOne().max ?: 0) + 1
    fun pendingCount(): Long = q.pendingCount().executeAsOne()

    private fun Pending_op.toOp(): PendingOp? {
        val k = Kind.fromWire(kind) ?: return null
        val obj = input?.let(Json::parseObject) ?: JsonValue.Obj(emptyMap())
        return when (type) {
            "create" -> PendingOp.Create(op_id, local_id, k, book ?: return null, contact, obj)
            "update" -> PendingOp.Update(op_id, local_id, k, obj)
            "delete" -> PendingOp.Delete(op_id, local_id, k, server_id ?: return null, book ?: return null)
            "dismiss" -> PendingOp.Dismiss(op_id, local_id, k)
            else -> null
        }
    }

    // --- Contacts ------------------------------------------------------------

    override fun contact(href: String): StoredContact? = q.contactByHref(href).executeAsOneOrNull()?.toStored()
    override fun contacts(book: String): List<StoredContact> = q.contactsInBook(book).executeAsList().map { it.toStored() }

    override fun upsertContact(c: StoredContact) {
        val card = VCard.parse(c.vcard)
        val name = card.formattedName.ifBlank { card.emails.firstOrNull() ?: card.phones.firstOrNull() ?: "" }
        q.upsertContact(
            c.href, c.book, c.etag, c.vcard, card.uid ?: c.href.substringAfterLast('/').removeSuffix(".vcf"),
            name, sortKey(name), if (card.isGroup) 1 else 0,
            c.dirty.toLong(), c.isNew.toLong(), c.deleted.toLong(), c.conflict,
        )
    }

    override fun removeContact(href: String) { q.removeContact(href) }

    private fun Contact.toStored() =
        StoredContact(href, book, etag, vcard, dirty == 1L, is_new == 1L, deleted == 1L, conflict)

    fun wipe() { db.transaction {
        q.wipeContacts(); q.wipeItems(); q.wipeOps(); q.wipeBooks()
    } }

    /** What moving a local book into an account's book did. */
    data class Adoption(val contacts: Long, val items: Long, val skipped: Long)

    /** Contacts and relationship rows sitting in a book, to offer moving them. */
    fun localCounts(book: String): Pair<Long, Long> =
        q.localContactCount(book).executeAsOne() to q.localItemCount(book).executeAsOne()

    /**
     * Whether a book has been opened on this phone before.
     *
     * This is how "I chose to use the app without an account" is remembered,
     * and it is remembered here rather than in a preference because this row
     * already survives everything it has to survive: it is created the first
     * time the local book is used and `wipe` spares it on disconnect, so
     * somebody who starts without an account is not asked to pair again on
     * every launch, and somebody who connects and later signs out lands back
     * in their own book instead of at the pairing screen.
     */
    fun hasBook(book: String): Boolean = q.bookState(book).executeAsOneOrNull() != null

    /** Remembers that this book is in use. */
    fun openBook(book: String) { q.ensureBook(book) }

    /**
     * Move everything in a local book into one of the account's books.
     *
     * Nothing is uploaded here. The rows are re-keyed and left in exactly the
     * state the sync already knows how to drain: contacts keep their vCard and
     * their uid but lose their etag and become `is_new` and dirty, so the next
     * sync PUTs them with `If-None-Match: *`; relationship rows already have a
     * queued `create` each - the outbox has been filling up since before there
     * was an account - so pointing those operations at the new book is all that
     * is needed for them to be sent.
     *
     * A uid that already exists in the destination keeps the row where it is
     * rather than overwriting what the server has: the local copy stays visible
     * under the local book, which is worth a duplicate the user can see and
     * merge over a silent overwrite of the account's version. `skipped` counts
     * those, so the screen can say so instead of claiming everything moved.
     */
    fun adoptLocalInto(from: String, into: String): Adoption = db.transactionWithResult {
        val contacts = q.localContactCount(from).executeAsOne()
        val items = q.localItemCount(from).executeAsOne()
        q.moveLocalContacts(into, from)
        q.moveLocalItems(into, from)
        q.moveLocalOps(into, from)
        // Whatever a uid collision left behind, counted after the fact rather
        // than predicted: the UPDATE decides, not a query run before it.
        val skipped = q.localContactCount(from).executeAsOne()
        if (skipped == 0L) q.dropLocalBookState(from)
        Adoption(contacts - skipped, items, skipped)
    }

    private fun Boolean.toLong() = if (this) 1L else 0L

    companion object {
        /** Accent-insensitive sort: "Álvaro" next to "Alba", not after "Zoe". */
        fun sortKey(name: String): String = buildString {
            for (ch in name.lowercase()) append(FOLD[ch] ?: ch)
        }

        private val FOLD = mapOf(
            'á' to 'a', 'à' to 'a', 'ä' to 'a', 'â' to 'a', 'ã' to 'a', 'å' to 'a',
            'é' to 'e', 'è' to 'e', 'ë' to 'e', 'ê' to 'e',
            'í' to 'i', 'ì' to 'i', 'ï' to 'i', 'î' to 'i',
            'ó' to 'o', 'ò' to 'o', 'ö' to 'o', 'ô' to 'o', 'õ' to 'o',
            'ú' to 'u', 'ù' to 'u', 'ü' to 'u', 'û' to 'u',
            'ñ' to 'n', 'ç' to 'c',
        )
    }
}
