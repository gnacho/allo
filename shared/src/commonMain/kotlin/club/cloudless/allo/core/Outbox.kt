package club.cloudless.allo.core

/**
 * Sending what the phone queued, and deciding what to do when the server says
 * no. Shared by both transports.
 *
 * Extracted from [PrmSync] when the file fallback (#61) arrived. The rules
 * below are not about the `prm` module: a 404 means gone whatever answered it,
 * a 4xx means the op will never be accepted however it was sent, and a 5xx
 * means try again later. Writing them a second time for files would have been
 * writing them differently, eventually, in the half nobody looks at.
 *
 * What is transport-specific is only [Send]: which request a queued op turns
 * into, and what to do with the answer.
 */
class Outbox(
    private val store: LocalStore,
    /**
     * Read this book again from the start, because an edit was refused for
     * good and the phone is now showing something the server will never have.
     *
     * Passed in rather than done here because "from the start" is the one part
     * of this that is transport-specific: the module has a cursor to rewind,
     * and the file transport has the remembered directory etags to forget.
     */
    private val readAgain: (String) -> Unit,
    /** For stamping a refusal, which is the only time this writes a time. */
    private val now: () -> Long,
) {

    /**
     * Carries out one queued operation.
     *
     * Receives the row it refers to, which is null for a delete - the row is
     * already gone locally, which is why the op carries its name on the server.
     * Throws [ServerException] when the server refuses, which is what the rules
     * here are about.
     */
    fun interface Send {
        suspend fun send(op: PendingOp, item: Item?)
    }

    /**
     * Thrown by a transport that has established the row is not on the server
     * any more.
     *
     * This used to be read off the status code here - a 404 meant gone. That
     * is true of the module, where every request names a row, and badly false
     * of files, where a 404 on a write means a directory is missing and the
     * answer is to make it. Reading it the one way for both cost two rows of a
     * live test before the first one was ever written, and in use it would
     * have cost somebody's notes.
     *
     * So the transport says it, rather than the shared code guessing.
     */
    class Gone : Exception("the row is no longer on the server")

    /**
     * Pushes everything queued for one book, oldest first.
     *
     * - A 5xx is rethrown: the run stops with everything still queued.
     * - [Gone] is the row having been deleted on the server. For a delete that
     *   is the goal. For an edit it is not: the row stays and is offered again
     *   as a create, because the delete up there is recoverable and an edit
     *   thrown away down here is not. See [offerAgainAfterRemoteDelete] (#142).
     * - A 4xx that is about the *content* means the server will never accept
     *   this op however often it is sent. It is dropped and reported. A create
     *   that was refused takes its local row with it, because the row only
     *   ever existed to be created; an edit leaves the row and reads the book
     *   again from the start, so the phone ends up showing the server's
     *   version rather than an edit that will never land.
     * - Any other 4xx is about the request's circumstances rather than what it
     *   carried, so the op stays queued. See [refusesContent]: this used to
     *   drop the lot, which meant a revoked token deleted the note somebody
     *   had just written, having never sent it anywhere. Issue #92.
     */
    suspend fun push(book: String, start: PrmSync.Report, send: Send): PrmSync.Report {
        var report = start
        // A snapshot: ops queued while this runs wait for the next run.
        for (queued in store.pendingOps()) {
            // Read again, because an earlier request in this same run took time
            // and this op may have been edited or dropped meanwhile.
            val op = store.pendingOps().firstOrNull { it.opId == queued.opId } ?: continue
            val item = store.item(op.localId)
            if (op !is PendingOp.Delete && item?.book != book) continue
            if (op is PendingOp.Delete && op.book != book) continue
            try {
                send.send(op, item)
                report = report.copy(sent = report.sent + 1)
            } catch (e: Gone) {
                store.transaction {
                    store.removeOp(op.opId)
                    if (op !is PendingOp.Delete) store.offerAgainAfterRemoteDelete(op.localId)
                }
            } catch (e: ServerException) {
                if (e.status >= 500) throw e
                // Let the caller see it: it is the one status with a screen of
                // its own, and the account needs reconnecting before any of
                // this can be sent. Swallowing it meant the phone reported a
                // successful sync that had thrown away what it was carrying.
                if (e.status == 401) throw e
                if (!refusesContent(e.status)) {
                    // Nothing wrong with the op, so it waits. No point trying
                    // the rest of the queue against a server in this state
                    // either - and the run must not look finished, or a pull
                    // that deletes by absence would run against a book whose
                    // creates have not landed.
                    report = report.copy(offline = true)
                    break
                }
                // What was refused is not what the row says any more, so the
                // newer words wait for their own answer.
                if (amended(op)) continue
                store.transaction {
                    store.removeOp(op.opId)
                    when (op) {
                        // The op goes and the row stays, marked (#138). It will
                        // be refused again for ever, so not sending it again is
                        // right - but the row is what somebody wrote, and with
                        // the create dropped the phone is the only place it
                        // exists. Deleting it left a counter that lived in
                        // memory until the next sync cleared it.
                        is PendingOp.Create -> store.markItemRejected(op.localId, now(), e.status, e.message ?: "")
                        // The same promise, kept for the other half of it
                        // (#234). This used to read the book again and nothing
                        // else: the row was left unmarked, the count stayed at
                        // zero, the screen listing refusals had no way in, and
                        // the re-read replaced what had just been typed with
                        // the server's older words - while the run reported
                        // success, so the phone said "Synced".
                        //
                        // Both things are true at once and both are kept. The
                        // book still has to be read again, because a phone
                        // showing an edit that will never land is what that
                        // re-read is for; and what was refused is kept beside
                        // the row, because the op carrying it has just been
                        // dropped and this is the only copy left.
                        is PendingOp.Update -> {
                            store.markItemRejected(op.localId, now(), e.status, e.message ?: "", op.input)
                            readAgain(book)
                        }
                        // A refused delete or dismiss carries nothing somebody
                        // typed: the row is already gone locally for a delete,
                        // and a dismissal is a date. Reading the book again is
                        // the whole answer.
                        else -> readAgain(book)
                    }
                }
                report = report.copy(rejected = report.rejected + PrmSync.Rejected(op, e.status, e.message ?: ""))
            }
        }
        return report
    }

    /**
     * Whether a 4xx is the server refusing what the op *carried*, as opposed to
     * refusing it for a reason that has nothing to do with the op.
     *
     * Only the first kind may be dropped, because only the first kind will be
     * refused again for ever. The ones deliberately left out are the ones that
     * used to cost data:
     *
     * - 401, handled above: a revoked token.
     * - 403: a permission or an ACL, which an admin can put back.
     * - 404: the endpoint, not the row - see [PrmSync.sending] and #91.
     * - 423 locked, 429 too many requests, 507 out of space: all of them mean
     *   "not now", and a queue is the right place for "not now".
     *
     * 409 is in rather than out because the module uses it for a row that
     * cannot exist as asked; the file transport turns its own 409 into a
     * [PathMissingException] long before this, so the two do not collide.
     *
     * 412 is in for a different reason: it is not about the content being
     * wrong, it is about this exact request never succeeding again. The write
     * carried an `If-Match` of a version the server no longer has, so sending
     * it unchanged would fail for ever. Dropping it and reading the book again
     * is how the phone ends up showing what the server actually has.
     */
    private fun refusesContent(status: Int) =
        status == 400 || status == 409 || status == 412 || status == 422

    /**
     * Whether the answer to a write still has to land on the row.
     *
     * False when another edit of the same row was queued while the request was
     * in flight, as an op of its own or folded into this one: that edit is the
     * newer truth and will be sent next time, so overwriting it with the
     * server's answer to the older one would undo something somebody typed.
     */
    fun isLatest(op: PendingOp): Boolean =
        store.pendingOps().none { it.localId == op.localId && it.opId != op.opId } && !amended(op)

    /**
     * Whether this op was edited after it was read from the queue.
     *
     * [Crm.update] folds an edit into the op already waiting for that row and
     * keeps its id, so the id alone says nothing about what was sent.
     */
    private fun amended(op: PendingOp): Boolean =
        store.pendingOps().any { it.opId == op.opId && it != op }

    /** Takes a sent op off the queue, unless it now carries something newer. */
    fun sent(op: PendingOp) {
        if (!amended(op)) store.removeOp(op.opId)
    }

    /**
     * The server took a new row and calls it [remoteId].
     *
     * What happened to the row during the request is queued against that name:
     * an edit becomes an update, because the create is done, and a delete
     * becomes a delete the server hears about. [Crm.delete] could not queue it
     * itself: as far as it knew, the row had never been sent.
     */
    fun created(op: PendingOp.Create, remoteId: String, land: (Item) -> Item) {
        store.transaction {
            val current = store.item(op.localId)
            // By row as well: an id is free again once its op is gone, so after
            // a delete it can belong to somebody else's op.
            val waiting = store.pendingOps().firstOrNull { it.opId == op.opId && it.localId == op.localId }
            if (waiting != null) store.removeOp(op.opId)
            if (current == null) {
                store.enqueue(PendingOp.Delete(store.nextOpId(), op.localId, op.kind, remoteId, op.book))
                return@transaction
            }
            store.upsertItem(land(current).copy(remoteId = remoteId))
            if (waiting is PendingOp.Create && waiting != op) {
                store.enqueue(PendingOp.Update(store.nextOpId(), op.localId, op.kind, waiting.input))
            }
        }
    }
}

/**
 * A row the server has deleted while this phone had an unsent edit to it.
 *
 * It used to be deleted here, queue and all. Measured: a note edited offline,
 * deleted in the web app, one sync - `0 items, 0 ops`, and half an hour of
 * writing gone with no trace to find it by. The report has a
 * `lostToServerDelete` field written for telling somebody, which nothing read,
 * and which in the common path was not even incremented, because the push runs
 * before the pull that counted.
 *
 * So the edit wins instead, and the row is offered again as a create: the
 * remote id goes, because the thing it named is not there any more, and a pull
 * that reads the delete afterwards finds nothing under that id and leaves the
 * row alone.
 *
 * Which side wins was already settled twice over. The file transport does
 * exactly this and says why - a PUT to a path nobody is using writes the file,
 * so "a row that came back can be deleted again, and an edit that was thrown
 * away is gone" - and the two transports disagreeing meant the same person
 * doing the same thing kept their notes on one server and lost them on the
 * other. #138 settled the shape: a row whose write did not land stays, and
 * goes again as a create. The reason being a 404 rather than a 400 changes
 * nothing about that (#142).
 *
 * In one place because both halves of a sync can meet this row: the push, when
 * the server answers 404 to the edit, and the pull, when the delete is read
 * before the edit was ever sent.
 */
internal fun LocalStore.offerAgainAfterRemoteDelete(localId: String) {
    val row = item(localId) ?: return
    // Whatever was queued for it named a row the server does not have. The
    // create below carries the same fields, so nothing queued is lost by
    // dropping them.
    pendingOps().filter { it.localId == localId }.forEach { removeOp(it.opId) }
    // The id named a row that no longer exists. Keeping it would send the
    // server a create carrying somebody else's future id, and would leave a
    // pull able to match this row to the delete that started all of it.
    upsertItem(row.copy(remoteId = null, etag = null))
    enqueue(
        PendingOp.Create(
            nextOpId(), row.localId, row.kind, row.book, row.contact,
            Inputs.of(row.kind, row.data.without("id")),
        ),
    )
}
