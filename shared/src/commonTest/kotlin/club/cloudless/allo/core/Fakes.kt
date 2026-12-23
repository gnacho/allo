package club.cloudless.allo.core

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** Runs a suspend block whose fakes never actually suspend. Keeps the core's
 *  tests free of kotlinx-coroutines. */
fun <T> runSync(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return result!!.getOrThrow()
}

class MemoryStore : LocalStore {
    val items = linkedMapOf<String, Item>()
    val ops = mutableListOf<PendingOp>()
    val cursors = mutableMapOf<String, Long>()
    val dirs = mutableMapOf<Pair<String, String>, String?>()
    val unknowns = mutableMapOf<String, Unknown>()
    private var opSeq = 0L

    override fun cursor(book: String) = cursors[book] ?: 0
    override fun setCursor(book: String, seq: Long) { cursors[book] = seq }

    val transports = mutableMapOf<String, String>()
    val fileBases = mutableMapOf<String, String?>()
    override fun setTransport(book: String, transport: String, fileBase: String?) {
        transports[book] = transport
        fileBases[book] = fileBase
    }

    override fun unknown(book: String) = unknowns[book]

    override fun noteUnknown(book: String, seq: Long, kind: String) {
        val had = unknowns[book]
        unknowns[book] = Unknown(minOf(had?.from ?: seq, seq), (had?.kinds.orEmpty() + kind).distinct())
    }

    override fun clearUnknown(book: String) { unknowns.remove(book) }
    override fun item(localId: String) = items[localId]
    override fun itemByRemoteId(kind: Kind, remoteId: String) = items.values.firstOrNull { it.kind == kind && it.remoteId == remoteId }
    override fun upsertItem(item: Item) { items[item.localId] = item }

    /**
     * The same rule the database keeps: a row read back from a server says
     * nothing about a refusal, so it must not say there was never one (#270).
     */
    override fun upsertItemFromServer(item: Item) {
        val held = items[item.localId]
        items[item.localId] = item.copy(
            rejectedAt = held?.rejectedAt, rejectedStatus = held?.rejectedStatus,
            rejectedReason = held?.rejectedReason, rejectedInput = held?.rejectedInput,
        )
    }
    override fun deleteItem(localId: String) { items.remove(localId) }
    override fun items(book: String) = items.values.filter { it.book == book }

    override fun markItemRejected(localId: String, at: Long, status: Int, reason: String, input: JsonValue.Obj?) {
        items[localId] = items[localId]?.copy(
            rejectedAt = at, rejectedStatus = status, rejectedReason = reason, rejectedInput = input,
        ) ?: return
    }

    override fun rejectedItems() = items.values.filter { it.rejected }.sortedByDescending { it.rejectedAt }

    override fun dirEtag(book: String, path: String) = dirs[book to path]
    override fun setDirEtag(book: String, path: String, etag: String?) { dirs[book to path] = etag }
    override fun forgetDir(book: String, path: String) { dirs.remove(book to path) }
    override fun forgetBookDirs(book: String) { dirs.keys.removeAll { it.first == book } }
    override fun pendingOps() = ops.toList()
    override fun enqueue(op: PendingOp) { ops += op }
    override fun replaceOp(op: PendingOp) { ops[ops.indexOfFirst { it.opId == op.opId }] = op }
    override fun removeOp(opId: Long) { ops.removeAll { it.opId == opId } }
    override fun nextOpId() = ++opSeq

    /** Rolls back on failure, like the SQL implementation. */
    override fun <T> transaction(block: () -> T): T {
        val i = LinkedHashMap(items); val o = ops.toList(); val c = HashMap(cursors); val d = HashMap(dirs)
        val u = HashMap(unknowns); val t = HashMap(transports); val f = HashMap(fileBases)
        try {
            return block()
        } catch (e: Throwable) {
            items.clear(); items.putAll(i); ops.clear(); ops.addAll(o); cursors.clear(); cursors.putAll(c)
            dirs.clear(); dirs.putAll(d); unknowns.clear(); unknowns.putAll(u)
            transports.clear(); transports.putAll(t); fileBases.clear(); fileBases.putAll(f)
            throw e
        }
    }
}

/** A fake prm module with a change log, close to ocapps' behaviour. */
class FakePrm : PrmRemote {
    data class Row(val kind: Kind, val id: Long, var data: JsonValue.Obj)

    val rows = linkedMapOf<Long, Row>()
    private val log = mutableListOf<Change>()
    private var idSeq = 100L
    private var seq = 0L
    var offline = false
    var reject: ((Kind, JsonValue.Obj) -> Int?)? = null

    /**
     * Something other than the row to answer every write with, which is what a
     * proxy or an auth gateway in front of the server does: a 200 with a body
     * of its own. The write still happens here, because the point is what the
     * phone does with an answer it cannot trust, not what the server stored.
     */
    var answerWith: JsonValue.Obj? = null
    val calls = mutableListOf<String>()

    /**
     * A server older than ocapps v0.1.30: it accepts `participants` with a
     * 201 and silently drops it, so neither the write response nor the change
     * feed carries the field. This is the one caveat #144 names.
     */
    var dropParticipants = false

    private fun kept(data: JsonValue.Obj): JsonValue.Obj =
        if (dropParticipants) JsonValue.Obj(data.fields - "participants") else data

    /**
     * The `prm` app disabled or uninstalled, so the server's router answers
     * 404 to every path it used to serve. Not the same as [offline]: the
     * server is up and talking, it just has no module any more - which is the
     * case that deleted rows in #91, and which no test could reach before,
     * because this fake only knew how to be unreachable or to refuse one write.
     */
    var moduleGone = false

    /** Fails every delete, as a server in trouble would, for a move whose cleanup has to be seen to fail. */
    var failDelete = false

    private fun check() {
        if (offline) throw OfflineException("no network")
        if (moduleGone) throw ServerException(404, "Not Found")
    }

    private fun record(kind: Kind, id: Long, op: Op) {
        // The module's ids are numbers and this fake keeps them as numbers;
        // the port carries them as text, because the file transport names rows
        // with paths. Converted here, at the edge, rather than making every
        // test that talks about "row 101" write it in quotes.
        log += Change(++seq, kind.wire, op, id.toString(), null)
    }

    /** A write made elsewhere (the web app). */
    fun serverWrite(kind: Kind, book: String, contact: String?, fields: JsonValue.Obj): Long {
        val id = ++idSeq
        var data = fields.with("id", id).with("book", book)
        if (contact != null) data = data.with("contact", contact)
        data = kept(data)
        rows[id] = Row(kind, id, data)
        record(kind, id, Op.UPSERT)
        return id
    }

    fun serverEdit(id: Long, key: String, value: Any?) {
        val r = rows.getValue(id)
        r.data = r.data.with(key, value)
        record(r.kind, id, Op.UPSERT)
    }

    fun serverDelete(id: Long) {
        val r = rows.remove(id)!!
        record(r.kind, id, Op.DELETE)
    }

    override suspend fun changes(book: String, since: Long, limit: Int): ChangePage {
        check()
        calls += "changes $since"
        val after = log.filter { it.seq > since }
        val page = after.take(limit)
        // Collapsed to the last entry per row, current row attached, as the server does.
        val last = page.groupBy { it.kind to it.id }.map { it.value.last() }.sortedBy { it.seq }
        val out = last.mapNotNull { c ->
            val row = rows[c.id.toLongOrNull()]
            if (c.op == Op.DELETE || row == null) {
                c.copy(op = Op.DELETE, item = null)
            } else if (row.data.string("book") != book) {
                null
            } else {
                c.copy(item = row.data)
            }
        }
        return ChangePage(out, page.lastOrNull()?.seq ?: since, after.size > page.size)
    }

    override suspend fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj): JsonValue.Obj {
        check()
        reject?.invoke(kind, input)?.let { throw ServerException(it, "rejected") }
        calls += "create ${kind.wire}"
        val id = serverWrite(kind, book, contact, input)
        return answerWith ?: rows.getValue(id).data
    }

    override suspend fun update(kind: Kind, id: String, input: JsonValue.Obj): JsonValue.Obj {
        check()
        reject?.invoke(kind, input)?.let { throw ServerException(it, "rejected") }
        calls += "update $id"
        val r = rows[id.toLongOrNull()] ?: throw ServerException(404, "not found")
        // PUT replaces the writable fields, as on the server: what the phone
        // leaves out is cleared. Only id, book and contact are kept.
        r.data = kept(JsonValue.Obj(LinkedHashMap(input.fields).also { f ->
            listOf("id", "book", "contact").forEach { k -> r.data[k]?.let { f[k] = it } }
        }))
        record(kind, id.toLong(), Op.UPSERT)
        return answerWith ?: r.data
    }

    override suspend fun delete(kind: Kind, id: String) {
        check()
        if (failDelete) throw ServerException(500, "cleanup failed")
        calls += "delete $id"
        if (rows[id.toLongOrNull()] == null) throw ServerException(404, "not found")
        serverDelete(id.toLong())
    }

    override suspend fun dismissReminder(id: String): JsonValue.Obj {
        check()
        calls += "dismiss $id"
        val r = rows[id.toLongOrNull()] ?: throw ServerException(404, "not found")
        r.data = r.data.with("last_fired_at", 1)
        record(Kind.REMINDER, id.toLong(), Op.UPSERT)
        return answerWith ?: r.data
    }
}

class MemoryContacts : ContactStore {
    val contacts = linkedMapOf<String, StoredContact>()
    val tokens = mutableMapOf<String, String?>()
    override fun syncToken(book: String) = tokens[book]
    override fun setSyncToken(book: String, token: String?) { tokens[book] = token }
    override fun contact(href: String) = contacts[href]
    override fun contacts(book: String) = contacts.values.filter { it.book == book }
    override fun upsertContact(c: StoredContact) { contacts[c.href] = c }
    override fun removeContact(href: String) { contacts.remove(href) }
    override fun <T> transaction(block: () -> T): T = block()
}

/** A fake CardDAV collection with ETags and sync tokens. */
class FakeDav : DavRemote {
    data class Card(var vcard: String, var etag: String)

    val cards = linkedMapOf<String, Card>()
    private val history = mutableListOf<Pair<Int, String>>() // token number -> href touched
    private var version = 0
    private var etagSeq = 0
    var forgetTokensBefore = 0
    var offline = false

    /**
     * A 403 that is *not* the token having expired: a share pulled, an ACL
     * changed, an auth gateway in the way. The body has no `valid-sync-token`
     * in it, because that is not what happened.
     *
     * Until #93 this was indistinguishable from [forgetTokensBefore], so an
     * address book the phone had merely lost access to was read as a book to
     * list again - and a listing it could not get was read as a book emptied.
     */
    var refuseWith: Int? = null

    /**
     * Responses the server returns with a status of its own instead of a card,
     * inside an otherwise fine 207. The cards are still listed here: the point
     * is what the phone does when told that part of the answer is missing.
     */
    var refusedResponses = 0

    /** A 207 that lists nothing at all, with the cards still on the server. */
    var listNothing = false

    /**
     * Cards the server has but leaves out of a listing - the half of a refusal
     * that [refusedResponses] only counts. A test that wants the absence to
     * mean something has to produce the absence.
     */
    var hiddenFromListing = emptySet<String>()

    /** How many sync-collection requests arrived, and with which token. */
    val listings = mutableListOf<String?>()

    /**
     * Cards the server lists and then does not hand over from a multiget - the
     * mirror image of [hiddenFromListing], and the one that costs a card
     * rather than a deletion. A multiget answers per href, so this is a 403 or
     * 404 inside an otherwise fine 207, a card the server cannot read, or a
     * proxy cutting the multistatus short. Issue #114.
     */
    var withholdFromMultiget = emptySet<String>()

    /** Every multiget that arrived, with the hrefs it asked about. */
    val multigets = mutableListOf<List<String>>()

    /**
     * The collection itself is not there: the book was deleted on the server,
     * or the pairing code named one that never existed. Everything inside it
     * answers 404, which is the same status a card that is merely gone
     * answers - and telling those two apart is the whole of #96.
     */
    var collectionGone = false

    /** Every write that arrived, as `"put a.vcf"` / `"delete a.vcf"`. */
    val writes = mutableListOf<String>()

    /**
     * Hrefs whose DELETE answers 404 while the card is still there and still
     * listed. Not a shape anybody designed - a proxy answering for a path it
     * does not have, a server with its own ideas - but it is the third reading
     * of a 404, and the one where forgetting the tombstone loses the deletion
     * without anything being missing at all.
     */
    var denyDelete = emptySet<String>()

    /** The same for writes: a 404 to a `PUT` for a card the server still has. */
    var denyPut = emptySet<String>()

    private fun touch(href: String) { history += (++version) to href }
    private fun newEtag() = "\"e${++etagSeq}\""

    fun serverPut(href: String, vcard: String): String {
        val e = newEtag()
        cards[href] = Card(vcard, e)
        touch(href)
        return e
    }

    fun serverDelete(href: String) { cards.remove(href); touch(href) }

    override suspend fun syncCollection(book: String, token: String?): DavSync {
        if (offline) throw OfflineException("no network")
        listings += token
        if (collectionGone) throw ServerException(404, "no such collection")
        refuseWith?.let { throw ServerException(it, "<d:error><d:need-privileges/></d:error>") }
        val from = token?.removePrefix("t")?.toInt()
        if (from != null && from < forgetTokensBefore) {
            throw ServerException(403, "<d:error><d:valid-sync-token/></d:error>")
        }
        val mine = cards.filterKeys { it.startsWith(book) }
        if (from == null) {
            val listed = if (listNothing) emptyList() else {
                mine.filterKeys { it !in hiddenFromListing }.map { DavRef(it.key, it.value.etag) }
            }
            return DavSync(listed, emptyList(), "t$version", refusedResponses)
        }
        val touched = history.filter { it.first > from }.map { it.second }.distinct().filter { it.startsWith(book) }
        return DavSync(
            touched.filter { it in cards }.map { DavRef(it, cards.getValue(it).etag) },
            touched.filter { it !in cards },
            "t$version",
            refusedResponses,
        )
    }

    override suspend fun multiget(book: String, hrefs: List<String>): List<DavCard> {
        if (offline) throw OfflineException("no network")
        // A REPORT is addressed to the collection, so a missing one answers 404
        // rather than listing nothing. Measured in `Http.send`: every status
        // over 400 becomes a ServerException, multiget included.
        if (collectionGone) throw ServerException(404, "no such collection")
        multigets += hrefs
        return hrefs.filter { it !in withholdFromMultiget }
            .mapNotNull { h -> cards[h]?.let { DavCard(h, it.etag, it.vcard) } }
    }

    override suspend fun put(href: String, vcard: String, ifMatch: String?, create: Boolean): String? {
        if (offline) throw OfflineException("no network")
        writes += "put " + href.substringAfterLast('/')
        if (collectionGone) throw ServerException(404, "no such collection")
        if (href in denyPut) throw ServerException(404, "not here, says the server")
        val existing = cards[href]
        if (create && existing != null) throw ServerException(412, "exists")
        if (!create && existing == null) throw ServerException(404, "gone")
        if (ifMatch != null && existing?.etag != ifMatch) throw ServerException(412, "changed")
        return serverPut(href, vcard)
    }

    override suspend fun delete(href: String, ifMatch: String?) {
        if (offline) throw OfflineException("no network")
        writes += "delete " + href.substringAfterLast('/')
        if (collectionGone) throw ServerException(404, "no such collection")
        if (href in denyDelete) throw ServerException(404, "not here, says the server")
        val existing = cards[href] ?: throw ServerException(404, "gone")
        if (ifMatch != null && existing.etag != ifMatch) throw ServerException(412, "changed")
        serverDelete(href)
    }
}
