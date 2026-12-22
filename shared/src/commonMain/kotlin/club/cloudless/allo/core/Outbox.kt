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
     * any more, so the local row and its queued ops should go with it.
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
     *   is the goal; for an edit the row is gone too, and the next pull
     *   confirms it.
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
        for (op in store.pendingOps()) {
            val item = store.item(op.localId)
            if (op !is PendingOp.Delete && item?.book != book) continue
            if (op is PendingOp.Delete && op.book != book) continue
            try {
                send.send(op, item)
                report = report.copy(sent = report.sent + 1)
            } catch (e: Gone) {
                store.transaction {
                    store.removeOp(op.opId)
                    if (op !is PendingOp.Delete) store.deleteItem(op.localId)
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
     * in flight: that edit is the newer truth and will be sent next time, so
     * overwriting it with the server's answer to the older one would undo
     * something somebody typed.
     */
    fun isLatest(op: PendingOp): Boolean =
        store.pendingOps().none { it.localId == op.localId && it.opId != op.opId }
}
