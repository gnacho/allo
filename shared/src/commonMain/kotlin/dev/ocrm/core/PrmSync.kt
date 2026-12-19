package dev.ocrm.core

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
 * everything still queued. A 4xx other than 404 means the server will never
 * accept the op; it is dropped and reported, and for edits the book is read
 * again from the start so the phone shows the server's truth.
 */
class PrmSync(
    private val remote: PrmRemote,
    private val store: LocalStore,
    private val newLocalId: () -> String,
    private val now: () -> Long,
) {
    data class Report(
        val sent: Int = 0,
        val received: Int = 0,
        val rejected: List<Rejected> = emptyList(),
        /** Rows the server deleted while the phone had unsent edits to them. */
        val lostToServerDelete: Int = 0,
        /** The run stopped before the end because the server was unreachable. */
        val offline: Boolean = false,
    )

    data class Rejected(val op: PendingOp, val status: Int, val message: String)

    suspend fun sync(book: String): Report {
        var report = Report()
        try {
            report = push(book, report)
            report = pull(book, report)
        } catch (e: OfflineException) {
            report = report.copy(offline = true)
        } catch (e: ServerException) {
            if (e.status >= 500) report = report.copy(offline = true) else throw e
        }
        return report
    }

    private suspend fun push(book: String, start: Report): Report {
        var report = start
        // A snapshot: ops queued while this runs wait for the next run.
        for (op in store.pendingOps()) {
            val item = store.item(op.localId)
            if (op !is PendingOp.Delete && item?.book != book) continue
            if (op is PendingOp.Delete && op.book != book) continue
            try {
                send(op, item)
                report = report.copy(sent = report.sent + 1)
            } catch (e: ServerException) {
                if (e.status >= 500) throw e
                if (e.status == 404) {
                    // Gone on the server. For a delete that is the goal; for an
                    // edit the row is gone too, and the next pull confirms it.
                    store.transaction {
                        store.removeOp(op.opId)
                        if (op !is PendingOp.Delete) store.deleteItem(op.localId)
                    }
                    continue
                }
                store.transaction {
                    store.removeOp(op.opId)
                    when (op) {
                        is PendingOp.Create -> store.deleteItem(op.localId)
                        else -> store.setCursor(book, 0)
                    }
                }
                report = report.copy(rejected = report.rejected + Rejected(op, e.status, e.message ?: ""))
            }
        }
        return report
    }

    private suspend fun send(op: PendingOp, item: Item?) {
        when (op) {
            is PendingOp.Create -> {
                val row = remote.create(op.kind, op.book, op.contact, op.input)
                store.transaction {
                    val current = store.item(op.localId)
                    if (current != null) {
                        store.upsertItem(current.copy(serverId = row.long("id"), data = row, updatedAt = now()))
                    }
                    store.removeOp(op.opId)
                }
            }
            is PendingOp.Update -> {
                val id = item?.serverId ?: return store.removeOp(op.opId)
                val row = remote.update(op.kind, id, op.input)
                store.transaction {
                    // Only the server's answer to the last queued edit should
                    // land; a later edit queued meanwhile keeps the local row.
                    if (store.pendingOps().none { it.localId == op.localId && it.opId != op.opId }) {
                        store.upsertItem(item.copy(data = row, updatedAt = now()))
                    }
                    store.removeOp(op.opId)
                }
            }
            is PendingOp.Dismiss -> {
                val id = item?.serverId ?: return store.removeOp(op.opId)
                val row = remote.dismissReminder(id)
                store.transaction {
                    if (store.pendingOps().none { it.localId == op.localId && it.opId != op.opId }) {
                        store.upsertItem(item.copy(data = row, updatedAt = now()))
                    }
                    store.removeOp(op.opId)
                }
            }
            is PendingOp.Delete -> {
                remote.delete(op.kind, op.serverId)
                store.removeOp(op.opId)
            }
        }
    }

    private suspend fun pull(book: String, start: Report): Report {
        var report = start
        while (true) {
            val since = store.cursor(book)
            val page = remote.changes(book, since)
            var received = 0
            var lost = 0
            store.transaction {
                val pending = store.pendingOps()
                for (change in page.changes) {
                    val kind = Kind.fromWire(change.kind) ?: continue // newer server: skip, keep going
                    val existing = store.itemByServerId(kind, change.id)
                    when (change.op) {
                        Op.UPSERT -> {
                            val row = change.item ?: continue
                            val deletedHere = pending.any { it is PendingOp.Delete && it.kind == kind && it.serverId == change.id }
                            if (deletedHere) continue
                            if (existing != null && pending.any { it.localId == existing.localId }) continue
                            store.upsertItem(
                                Item(
                                    localId = existing?.localId ?: newLocalId(),
                                    serverId = change.id,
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
                            if (queued.any { it !is PendingOp.Delete }) lost++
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
            report = report.copy(received = report.received + received, lostToServerDelete = report.lostToServerDelete + lost)
            if (!page.more || page.next <= since) return report
        }
    }
}
