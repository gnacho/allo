package club.cloudless.allo.data

import club.cloudless.allo.core.Names
import club.cloudless.allo.core.Unknown
import club.cloudless.allo.core.ContactStore
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Inputs
import club.cloudless.allo.core.without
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

    override fun unknown(book: String): Unknown? {
        val state = q.bookState(book).executeAsOneOrNull() ?: return null
        val from = state.unknown_from ?: return null
        // Names are not read back as a set to be intersected with anything
        // here: the caller asks whether it knows them, and an empty string
        // would otherwise split into one blank name.
        val kinds = state.unknown_kinds.orEmpty().split(',').filter { it.isNotBlank() }
        return Unknown(from, kinds)
    }

    override fun noteUnknown(book: String, seq: Long, kind: String) {
        ensure(book)
        val had = unknown(book)
        q.setUnknown(
            minOf(had?.from ?: seq, seq),
            ((had?.kinds.orEmpty() + kind).distinct()).joinToString(","),
            book,
        )
    }

    override fun clearUnknown(book: String) { ensure(book); q.setUnknown(null, null, book) }
    override fun syncToken(book: String): String? = q.bookState(book).executeAsOneOrNull()?.dav_token
    override fun setSyncToken(book: String, token: String?) { ensure(book); q.setDavToken(token, book) }
    fun setLastSync(book: String, at: Long?) { ensure(book); q.setLastSync(at, book) }
    fun lastSync(book: String): Long? = q.bookState(book).executeAsOneOrNull()?.last_sync_at

    /**
     * Remembers that this book was the one on screen (#119).
     *
     * [ensure] because a book can be chosen before it has ever been synced -
     * right after pairing, or the phone's own book on a phone that started
     * with an account - and a row that is only created by syncing would lose
     * exactly those. The row it creates says nothing else: `transport` stays
     * NULL and so does `last_sync_at`, which is what `Transports.pick` reads
     * as "not decided yet" rather than as "decided before that column
     * existed".
     */
    fun markOpened(book: String) { ensure(book); q.markOpened(book) }

    /** The book to reopen, if one was ever chosen. */
    fun lastOpenedBook(): String? = q.lastOpenedBook().executeAsOneOrNull()
    fun transport(book: String): String? = q.bookState(book).executeAsOneOrNull()?.transport
    fun fileBase(book: String): String? = q.bookState(book).executeAsOneOrNull()?.file_base
    override fun setTransport(book: String, transport: String, fileBase: String?) {
        ensure(book); q.setTransport(transport, fileBase, book)
    }

    // --- Items ---------------------------------------------------------------

    override fun item(localId: String): Item? = q.itemByLocalId(localId).executeAsOneOrNull()?.toItem()
    override fun itemByRemoteId(kind: Kind, remoteId: String): Item? =
        q.itemByRemoteId(kind.wire, remoteId).executeAsOneOrNull()?.toItem()

    override fun upsertItem(item: Item) {
        q.upsertItem(
            item.localId, item.remoteId, item.kind.wire, item.book, item.contact,
            Json.write(item.data), item.updatedAt, item.data.long("next_at"), item.etag,
            item.rejectedAt, item.rejectedStatus?.toLong(), item.rejectedReason,
            item.rejectedInput?.let { Json.write(it) },
        )
    }

    override fun upsertItemFromServer(item: Item) {
        val data = Json.write(item.data)
        val nextAt = item.data.long("next_at")
        q.transaction {
            q.insertItemFromServer(
                item.localId, item.remoteId, item.kind.wire, item.book, item.contact,
                data, item.updatedAt, nextAt, item.etag,
            )
            q.updateItemFromServer(
                item.remoteId, item.kind.wire, item.book, item.contact,
                data, item.updatedAt, nextAt, item.etag, item.localId,
            )
        }
    }

    override fun deleteItem(localId: String) { q.deleteItem(localId) }

    override fun items(book: String): List<Item> = q.itemsOfBook(book).executeAsList().mapNotNull { it.toItem() }

    // --- Directory etags -----------------------------------------------------

    override fun dirEtag(book: String, path: String): String? =
        q.dirEtag(book, path).executeAsOneOrNull()?.etag

    override fun setDirEtag(book: String, path: String, etag: String?) { q.setDirEtag(book, path, etag) }

    override fun forgetDir(book: String, path: String) { q.forgetDir(book, path) }

    override fun forgetBookDirs(book: String) { q.forgetBookDirs(book) }


    override fun markItemRejected(localId: String, at: Long, status: Int, reason: String, input: JsonValue.Obj?) {
        q.markItemRejected(at, status.toLong(), reason, input?.let { Json.write(it) }, localId)
    }

    // Mapped back through the table's own row type rather than converted a
    // second time: a query with an ORDER BY gets a generated type of its own,
    // and two copies of "how a row becomes an Item" is two things that can
    // drift.
    override fun rejectedItems(): List<Item> = q.rejectedItems { localId, remoteId, kind, book, contact, data, updatedAt, nextAt, etag, at, status, reason, input ->
        club.cloudless.allo.db.Item(localId, remoteId, kind, book, contact, data, updatedAt, nextAt, etag, at, status, reason, input)
    }.executeAsList().mapNotNull { it.toItem() }

    // --- Outbox --------------------------------------------------------------

    override fun pendingOps(): List<PendingOp> = q.pendingOps().executeAsList().mapNotNull { it.toOp() }

    override fun enqueue(op: PendingOp) {
        when (op) {
            is PendingOp.Create -> q.insertOp(op.opId, "create", op.localId, op.kind.wire, op.book, op.contact, null, Json.write(op.input))
            is PendingOp.Update -> q.insertOp(op.opId, "update", op.localId, op.kind.wire, null, null, null, Json.write(op.input))
            is PendingOp.Delete -> q.insertOp(op.opId, "delete", op.localId, op.kind.wire, op.book, null, op.remoteId, null)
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

    /**
     * Everything waiting to reach the server, ops and people both.
     *
     * The counter and the per-row label have to agree about what "waiting"
     * means - that is the rule #112 drew for notes - and a person waiting was
     * counted by neither, so the screen said `0 changes pending` with somebody
     * on the phone who had never been sent (#180).
     */
    fun waitingToSendCount(): Long = pendingCount() + q.unsentContactCount().executeAsOne()

    private fun Pending_op.toOp(): PendingOp? {
        val k = Kind.fromWire(kind) ?: return null
        val obj = input?.let(Json::parseObject) ?: JsonValue.Obj(emptyMap())
        return when (type) {
            "create" -> PendingOp.Create(op_id, local_id, k, book ?: return null, contact, obj)
            "update" -> PendingOp.Update(op_id, local_id, k, obj)
            "delete" -> PendingOp.Delete(op_id, local_id, k, remote_id ?: return null, book ?: return null)
            "dismiss" -> PendingOp.Dismiss(op_id, local_id, k)
            else -> null
        }
    }

    // --- Contacts ------------------------------------------------------------

    override fun contact(href: String): StoredContact? = q.contactByHref(href).executeAsOneOrNull()?.toStored()
    override fun contacts(book: String): List<StoredContact> = q.contactsInBook(book).executeAsList().map { it.toStored() }

    /** Every card the app holds, in every book, deleted ones left out. */
    fun allContacts(): List<StoredContact> = q.allContacts().executeAsList().map { it.toStored() }

    override fun upsertContact(c: StoredContact) {
        val card = VCard.parse(c.vcard)
        val name = card.formattedName.ifBlank { card.emails.firstOrNull() ?: card.phones.firstOrNull() ?: "" }
        q.upsertContact(
            c.href, c.book, c.etag, c.vcard, card.uid ?: c.href.substringAfterLast('/').removeSuffix(".vcf"),
            name, sortKey(name), card.searchable, if (card.isGroup) 1 else 0,
            c.dirty.toLong(), c.isNew.toLong(), c.deleted.toLong(), c.conflict,
            // Only ever upwards: see the query. A card arriving from the
            // server carries `false` and must not clear what somebody marked.
            c.favorite.toLong(),
        )
    }

    /**
     * Work out `search_text` for the rows written before the column existed
     * (#190), once, and say how many were done.
     *
     * Here rather than in the migration because SQL cannot take a vCard apart,
     * and parsing is what deciding which lines are a person's needs. Costs one
     * indexed-free count on a book that has already been filled in, which is
     * every run after the first.
     *
     * Not in a transaction on purpose: a book of a few thousand cards is a few
     * thousand parses, and holding a write lock for all of them would block
     * the sync behind it. Each row is right once it is written, and a run cut
     * short leaves the rest for the next one - the query is "what is still
     * empty", not "have I run before".
     */
    fun fillSearchText(): Int {
        val rows = q.contactsWithoutSearchText().executeAsList()
        for (r in rows) q.setSearchText(VCard.parse(r.vcard).searchable, r.href)
        return rows.size
    }

    override fun removeContact(href: String) { q.removeContact(href) }

    private fun Contact.toStored() =
        StoredContact(href, book, etag, vcard, dirty == 1L, is_new == 1L, deleted == 1L, conflict, favorite == 1L)

    fun wipe() { db.transaction {
        // Before the deletes, because what the server never had is kept rather
        // than deleted and the deletes are written as "everything not in the
        // phone's own book" (#168).
        q.keepUnsentContacts(LocalBook.ID)
        q.keepUnsentItems(LocalBook.ID)
        q.wipeContacts(); q.wipeItems(); q.wipeOps(); q.wipeBooks()
    } }

    /** What disconnecting will lose even now: changes to rows the server has. */
    fun unsentLostOnDisconnect(): Long = q.unsentLostOnDisconnect().executeAsOne()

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
        val moving = q.itemsOfBook(from).executeAsList().map { it.local_id }.toSet()
        q.moveLocalContacts(into, from)
        // Order matters: the rows read "whose person is still here", and the
        // people still here are the ones the UPDATE above refused to move.
        q.moveLocalItems(into, from)
        q.moveLocalOps(into, from)
        // What makes a card new to the server is the mark `moveLocalContacts`
        // just put on it. A row has no such mark: what makes a row new to a
        // server is an entry in the outbox, so a row that arrives here without
        // one would sit in the account's book for ever, with no remote id and
        // nothing to send it (#170). Two ways to arrive like that, both real:
        // the server refused it and the outbox dropped the op while keeping the
        // row (#138), or it was kept when an account was disconnected and the
        // queue went with the account it belonged to (#168).
        //
        // Only the rows this move brought in. A row already in the account's
        // book whose create was refused was refused by *this* server, and
        // sending it again unasked would be arguing with an answer.
        for (row in q.itemsOfBook(into).executeAsList().mapNotNull { it.toItem() }) {
            if (row.localId !in moving || row.remoteId != null) continue
            if (pendingOps().any { it.localId == row.localId }) continue
            // A refusal is about a row and the server that refused it. This row
            // is now queued for a different one, which has not said anything
            // yet, so the sheet would be quoting an answer nobody gave about
            // where it is going. Cleared by writing the row, which is how this
            // table asks for it to be cleared (#138).
            if (row.rejected) upsertItem(row.copy(rejectedAt = null, rejectedStatus = null, rejectedReason = null))
            enqueue(
                PendingOp.Create(
                    nextOpId(), row.localId, row.kind, row.book, row.contact,
                    Inputs.of(row.kind, row.data.without("id")),
                ),
            )
        }
        // Whatever a uid collision left behind, counted after the fact rather
        // than predicted: the UPDATE decides, not a query run before it. The
        // same for the rows, which is why they are counted and not assumed -
        // a card that stays keeps everything written about it (#132).
        val skipped = q.localContactCount(from).executeAsOne()
        val stayed = q.localItemCount(from).executeAsOne()
        if (skipped == 0L) q.dropLocalBookState(from)
        Adoption(contacts - skipped, items - stayed, skipped)
    }

    private fun Boolean.toLong() = if (this) 1L else 0L

    companion object {
        /**
         * Accent-insensitive sort: "Álvaro" next to "Alba", not after "Zoe".
         *
         * The same answer the search uses, which is the point of it living in
         * `Names`: a sort key the search cannot reproduce is a column the
         * search cannot use, which is how #76 happened.
         */
        fun sortKey(name: String): String = Names.fold(name)
    }
}

/**
 * How a stored row becomes an [Item], in one place.
 *
 * It was in two: `SqlStore` had this one and `Ocrm` had its own, which left out
 * the etag and then left out the refusal columns as well - so every screen read
 * rows that claimed never to have been refused while the database said
 * otherwise. Measured on a device: a note the server had answered 400 to, with
 * `rejected_status = 400` in SQLite, showing `Note · not synced` on the card.
 *
 * So there is one copy now, and both callers use it.
 */
internal fun club.cloudless.allo.db.Item.toItem(): Item? {
    val k = Kind.fromWire(kind) ?: return null
    return Item(
        local_id, remote_id, k, book, contact, Json.parseObject(data_), updated_at, etag,
        rejected_at, rejected_status?.toInt(), rejected_reason,
        // Parsed rather than carried as text, because the only thing that ever
        // reads it is a form being filled in (#234).
        rejected_input?.let { runCatching { Json.parseObject(it) }.getOrNull() },
    )
}
