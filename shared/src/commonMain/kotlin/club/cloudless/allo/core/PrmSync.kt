package club.cloudless.allo.core

/**
 * Synchronises the relationship rows of one address book with the server.
 *
 * Order: first send what the phone queued (oldest first), then read the
 * server's change log from the stored cursor. Reading after sending means the
 * phone's own writes come back as ordinary upserts, which are idempotent.
 *
 * Rules when both sides touched the same row:
 * - An edit or dismiss still queued on the phone wins over a server upsert of
 *   that row: the queued op is sent next time and the server's answer to it
 *   becomes the row.
 * - A delete queued on the phone wins: the server's upsert does not bring the
 *   row back.
 * - A delete on the server wins over everything: the row and its queued ops are
 *   dropped, and the report counts it so the UI can say so.
 *
 * Failures: a network failure ([OfflineException]) or a 5xx stops the run with
 * everything still queued. What happens to an op the server refuses is
 * [Outbox]'s, because it is the same answer whichever transport asked. An
 * answer that is not the row that was written stops the run the same way a 5xx
 * does, with the op still queued: see [written].
 */
class PrmSync(
    private val remote: PrmRemote,
    private val store: LocalStore,
    private val newLocalId: () -> String,
    private val now: () -> Long,
) {
    private val outbox = Outbox(store, { book -> store.setCursor(book, 0) }, now)

    /**
     * A 404 from the module is the row being gone - but only when the request
     * named the row.
     *
     * [PendingOp.Update], [PendingOp.Dismiss] and [PendingOp.Delete] all put a
     * row id in the path, so there is nothing else a 404 could be about.
     * [PendingOp.Create] does not: it POSTs to a collection, so a 404 is the
     * endpoint not being there - the module disabled or uninstalled - and the
     * row it was creating has never been anywhere near the server.
     *
     * Reading it the one way for every op meant that a server whose module
     * went away deleted every queued create and every queued edit, which is
     * #88's outbox bug in the half its comment declared safe. #61 would have
     * made it recur daily rather than once: a book keeps the transport it
     * started with, so it would go on asking the module that is no longer
     * there. Issue #91.
     */
    private suspend fun sending(op: PendingOp, item: Item?) = try {
        send(op, item)
    } catch (e: ServerException) {
        if (e.status == 404 && op !is PendingOp.Create) throw Outbox.Gone() else throw e
    }

    data class Report(
        val sent: Int = 0,
        val received: Int = 0,
        val rejected: List<Rejected> = emptyList(),
        /** The run stopped before the end because the server was unreachable. */
        val offline: Boolean = false,
        /**
         * This book did not finish, while the server was answering.
         *
         * A listing that could not be believed and whose rows are kept (#93), a
         * folder that could not be made, a folder gone between being listed and
         * being read, a file held back. The rows stay, nothing is written down
         * as seen, and the book is asked again next time.
         *
         * Its own field because it used to be told as [offline], which stops
         * the whole run: every book after this one was then asked nothing at
         * all, and the screen said the phone had no network while the server
         * was answering 201 (#268, and #266 for the same mistake in contacts).
         */
        val unfinished: Boolean = false,
    )

    data class Rejected(val op: PendingOp, val status: Int, val message: String)

    suspend fun sync(book: String): Report {
        var report = Report()
        try {
            report = outbox.push(book, report) { op, item -> sending(op, item) }
            report = pull(book, report)
        } catch (e: OfflineException) {
            report = report.copy(offline = true)
        } catch (e: ServerException) {
            if (e.status >= 500) report = report.copy(offline = true) else throw e
        }
        return report
    }

    /**
     * The answer to a write, once it is known to be the row that was written.
     *
     * Every row the module returns carries its `id` (`internal/prm/store`), so
     * an answer without one is not a row, whatever its status code said. The
     * phone used to store it as the row anyway: a 200 carrying some other JSON
     * object replaced a record somebody typed with that object and took the
     * queued op away as done, leaving no copy of it anywhere. Found with a
     * stub server that answered the change feed to everything, which turned a
     * stored relationship into `{"changes":[],"next":0,"more":false}`.
     *
     * A self-hosted deployment has more than the server in the path, and these
     * are its normal failures: a proxy answering 200 with a maintenance page,
     * an auth gateway returning a JSON error with a 200, a misrouted vhost. In
     * all of them the write never reached the module, so this is treated as
     * exactly that - [UnreadableException], the same as a body that would not
     * parse at all. The run stops, the op stays queued and is sent again, and
     * the screen already has the words for it: "the server answered with
     * something this app cannot read, your data on this phone is untouched".
     *
     * An edit is a PUT and a repeat is harmless. A create and a dismiss are
     * not idempotent, and retrying them is still the right bet: the answer did
     * not come from the module, so the write it describes did not happen.
     */
    private fun written(what: String, answer: JsonValue.Obj, id: String?): JsonValue.Obj {
        val got = answer.text("id")
        // Read as text so a file transport's path passes the same check as the
        // module's number. "0" and negatives are still refused: the module
        // hands out ids from 1 up, so they mean the field was defaulted by
        // something that was not the module.
        if (got.isNullOrEmpty() || (got.toLongOrNull() ?: 1L) <= 0L || (id != null && got != id)) {
            val keys = answer.fields.keys.take(6).joinToString(", ").ifEmpty { "nothing" }
            throw UnreadableException("$what answered with $keys, not the row" + if (id != null) " $id" else "")
        }
        return answer
    }

    private suspend fun send(op: PendingOp, item: Item?) {
        when (op) {
            is PendingOp.Create -> {
                val row = written("create ${op.kind.wire}", remote.create(op.kind, op.book, op.contact, op.input), null)
                store.transaction {
                    val current = store.item(op.localId)
                    if (current != null) {
                        store.upsertItem(current.copy(remoteId = row.text("id"), data = row, updatedAt = now()))
                    }
                    store.removeOp(op.opId)
                }
            }
            is PendingOp.Update -> {
                val id = item?.remoteId ?: return store.removeOp(op.opId)
                val row = written("update ${op.kind.wire}", remote.update(op.kind, id, op.input), id)
                store.transaction {
                    // Only the server's answer to the last queued edit should
                    // land; a later edit queued meanwhile keeps the local row.
                    if (outbox.isLatest(op)) {
                        store.upsertItem(item.copy(data = row, updatedAt = now()))
                    }
                    store.removeOp(op.opId)
                }
            }
            is PendingOp.Dismiss -> {
                val id = item?.remoteId ?: return store.removeOp(op.opId)
                val row = written("dismiss reminder", remote.dismissReminder(id), id)
                store.transaction {
                    if (outbox.isLatest(op)) {
                        store.upsertItem(item.copy(data = row, updatedAt = now()))
                    }
                    store.removeOp(op.opId)
                }
            }
            is PendingOp.Delete -> {
                remote.delete(op.kind, op.remoteId)
                store.removeOp(op.opId)
            }
        }
    }

    /**
     * Goes back to the oldest change an earlier run could not read, now that
     * this build knows what it was (#144).
     *
     * One before it, because `GET changes` answers `seq > since` and the entry
     * itself has to come back. Only ever downwards: a rewind to the start for
     * another reason has already asked for more than this.
     *
     * Both are cleared even when only some of the names are known now. The
     * re-read meets whatever is still unreadable on the way back up and writes
     * it down again, so the record rebuilds itself and there is no second
     * place keeping a partial list.
     */
    private fun rewindToUnknown(book: String) {
        val unknown = store.unknown(book) ?: return
        if (unknown.kinds.none { Kind.fromWire(it) != null }) return
        store.transaction {
            val back = maxOf(0, unknown.from - 1)
            if (store.cursor(book) > back) store.setCursor(book, back)
            store.clearUnknown(book)
        }
    }

    private suspend fun pull(book: String, start: Report): Report {
        var report = start
        rewindToUnknown(book)
        while (true) {
            val since = store.cursor(book)
            val page = remote.changes(book, since)
            var received = 0
            store.transaction {
                val pending = store.pendingOps()
                for (change in page.changes) {
                    val kind = Kind.fromWire(change.kind) ?: run {
                        // A newer server. Skipping is the contract - the names
                        // are stable strings so an older client can do exactly
                        // this - and the cursor has to move past it, or every
                        // sync would ask for the same page for ever. So where
                        // to come back to is written down instead (#144).
                        store.noteUnknown(book, change.seq, change.kind)
                        continue
                    }
                    val existing = store.itemByRemoteId(kind, change.id)
                    when (change.op) {
                        Op.UPSERT -> {
                            val row = change.item ?: continue
                            val deletedHere = pending.any { it is PendingOp.Delete && it.kind == kind && it.remoteId == change.id }
                            if (deletedHere) continue
                            if (existing != null && pending.any { it.localId == existing.localId }) continue
                            // Not `upsertItem`: this row is built out of the
                            // server's answer and would carry no refusal, which
                            // is how the re-read a refusal asks for erased the
                            // refusal (#270).
                            store.upsertItemFromServer(
                                Item(
                                    localId = existing?.localId ?: newLocalId(),
                                    remoteId = change.id,
                                    kind = kind,
                                    book = row.string("book") ?: book,
                                    contact = row.string("contact")?.takeIf { it.isNotEmpty() },
                                    data = row,
                                    updatedAt = now(),
                                ),
                            )
                            received++
                        }
                        Op.DELETE -> {
                            if (existing == null) continue
                            val queued = pending.filter { it.localId == existing.localId }
                            // An unsent edit on a row the server has deleted:
                            // the same meeting the push has when it gets a 404,
                            // reached from the other side when the push never
                            // got as far as this op - it stops at the first
                            // status that is nobody's fault, and the pull runs
                            // anyway. The edit wins and the row goes again as a
                            // create (#142).
                            if (queued.any { it !is PendingOp.Delete }) {
                                store.offerAgainAfterRemoteDelete(existing.localId)
                                continue
                            }
                            queued.forEach { store.removeOp(it.opId) }
                            store.deleteItem(existing.localId)
                            received++
                        }
                    }
                }
                // The cursor moves in the same transaction as the rows: a crash
                // halfway re-reads the page instead of skipping it.
                store.setCursor(book, maxOf(page.next, since))
            }
            report = report.copy(received = report.received + received)
            if (!page.more || page.next <= since) return report
        }
    }
}
