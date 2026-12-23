package club.cloudless.allo.core

/**
 * Moving a book from one transport to the other, only because somebody asked.
 *
 * This is #89, the migration [Transports.pick] points at and deliberately does
 * not do. It reads every local row of one book and writes it into the other
 * place, getting the new remote ids on the way: a number in the module, a path
 * in files. A row's name on the server changes meaning between the two, so the
 * switch is one transaction that rewrites every row's `remote_id` and flips the
 * book's transport, or it does not happen at all.
 *
 * The rules, in order:
 *
 * - Refuse while there is anything still waiting to be sent, a conflict, or a
 *   kind this build could not read, so the local rows are exactly what the
 *   source has and nothing is silently left behind on it.
 * - Refuse when the destination already holds rows for the book. Two histories
 *   are not merged, ever.
 * - Write every row to the destination. If a write fails halfway, do not
 *   switch; best-effort delete only the rows this attempt wrote - the
 *   destination was verified empty, so nothing pre-existing is touched - so a
 *   retry is not blocked by the empty check. If that cleanup also fails, the
 *   destination now holds a partial copy and the move stays refused until
 *   somebody empties it.
 * - Leave the source untouched. Nothing here deletes from where the book came.
 *
 * Nothing here is called on its own: [club.cloudless.allo.data.Ocrm] decides
 * when a move is allowed and the screen asks the user first.
 */
object TransportMove {

    /** Why a move was refused. Each one names its reason on screen. */
    enum class Reason {
        /** The outbox still holds something, so the local rows are not the source's. */
        PENDING,
        /** A card has an edit that lost to the server, so sync has to settle it first. */
        CONFLICTS,
        /** The app is mid-sync; the move runs once the sync is idle. */
        SYNC_RUNNING,
        /** The server could not be reached. */
        OFFLINE,
        /** The source holds rows of kinds this build does not read, so a move would strand them. */
        UNKNOWN_ROWS,
        /** The destination is not there: no module, or no WebDAV root answered. */
        DESTINATION_UNAVAILABLE,
        /** The destination already holds rows for this book, so there is nothing to merge. */
        DESTINATION_NOT_EMPTY,
        /** Some writes failed and the ones that landed were removed again. */
        WRITE_FAILED,
        /** Some writes failed and removing the ones that landed did not work either. */
        CLEANUP_FAILED,
    }

    sealed interface Result {
        /** Every row is in the new place and the book now reads and writes it. */
        data class Moved(val rows: Int) : Result
        data class Refused(val reason: Reason) : Result
    }

    /**
     * The preconditions read straight off the phone, before the network is
     * asked anything. Pure, so a screen can say why before starting and a test
     * can pin each refusal without a fake server.
     */
    fun localRefusal(pendingOps: Boolean, conflicts: Boolean, unknownRows: Boolean): Reason? = when {
        pendingOps -> Reason.PENDING
        conflicts -> Reason.CONFLICTS
        unknownRows -> Reason.UNKNOWN_ROWS
        else -> null
    }

    /** One row this attempt wrote to the destination, kept so a later failure can undo it. */
    private data class Written(
        val localId: String,
        val kind: Kind,
        val remoteId: String,
        val etag: String?,
        val data: JsonValue.Obj,
    )

    /**
     * @param base the file transport's own folder, with a trailing slash, for a
     *   move into files; ignored (may be null) when moving into the module.
     * @param destination where the rows are going.
     * @param conflicts whether any card of this account holds an edit that lost.
     */
    suspend fun move(
        store: LocalStore,
        prm: PrmRemote,
        files: FileRemote,
        base: String?,
        book: String,
        destination: Transport,
        conflicts: Boolean,
    ): Result {
        localRefusal(
            pendingOps = store.pendingOps().any { opBook(store, it) == book },
            conflicts = conflicts,
            unknownRows = store.unknown(book)?.kinds?.isNotEmpty() == true,
        )?.let { return Result.Refused(it) }

        val rows = store.items(book)
        val root = if (destination == Transport.FILES) base?.let { it + FileLayout.bookDir(book) + "/" } else null
        if (destination == Transport.FILES && root == null) return Result.Refused(Reason.DESTINATION_UNAVAILABLE)

        // The destination has to be there and empty, verified before anything is
        // written, so a failure later can delete its own rows and touch nothing
        // that was already there.
        try {
            when (destination) {
                Transport.MODULE -> {
                    // The module answers "nothing here" only when it is there and
                    // the book has no rows; 404 is the module not being there at all.
                    val page = prm.changes(book, 0, 1)
                    if (page.changes.isNotEmpty() || page.more) return Result.Refused(Reason.DESTINATION_NOT_EMPTY)
                }
                Transport.FILES -> {
                    val listing = try {
                        files.list(root!!, children = true)
                    } catch (e: ServerException) {
                        if (e.status == 404) Listing(emptyList(), 0) else throw e
                    }
                    // Any file, or any directory beyond the root itself, means the
                    // book already has rows there. Counting the self entry rather
                    // than comparing hrefs stays true when a server spells a name
                    // differently from how it was asked.
                    val hasRows = listing.refs.any { !it.collection } || listing.refs.count { it.collection } > 1
                    if (hasRows) return Result.Refused(Reason.DESTINATION_NOT_EMPTY)
                }
            }
        } catch (e: OfflineException) {
            return Result.Refused(Reason.OFFLINE)
        } catch (e: ServerException) {
            if (destination == Transport.MODULE && e.status == 404) return Result.Refused(Reason.DESTINATION_UNAVAILABLE)
            throw e
        }

        // Write every row. Only rows that got a full answer are remembered, so a
        // write that failed before the server said its name is not one this code
        // can go and undo.
        val written = mutableListOf<Written>()
        try {
            when (destination) {
                Transport.MODULE -> for (row in rows) {
                    val answer = prm.create(row.kind, row.book, row.contact, Inputs.of(row.kind, row.data.without("id")))
                    val id = answer.text("id")?.takeIf { it.isNotEmpty() }
                        ?: throw UnreadableException("move: create ${row.kind.wire} answered without an id")
                    written += Written(row.localId, row.kind, id, null, answer)
                }
                Transport.FILES -> for (row in rows) {
                    files.makeCollection(root!! + FileLayout.dir(row.kind, row.contact))
                    val etag = files.write(root + FileLayout.path(row), Json.write(fileBody(row)), null, create = false)
                    written += Written(row.localId, row.kind, FileLayout.path(row), etag, fileBody(row))
                }
            }
        } catch (e: OfflineException) {
            return Result.Refused(if (cleanup(destination, prm, files, root, written)) Reason.WRITE_FAILED else Reason.CLEANUP_FAILED)
        } catch (e: ServerException) {
            return Result.Refused(if (cleanup(destination, prm, files, root, written)) Reason.WRITE_FAILED else Reason.CLEANUP_FAILED)
        } catch (e: UnreadableException) {
            return Result.Refused(if (cleanup(destination, prm, files, root, written)) Reason.WRITE_FAILED else Reason.CLEANUP_FAILED)
        }

        // All of them landed. The switch is one transaction so a crash halfway
        // cannot leave a book half on one transport and half on the other: every
        // row's new name, the transport, and the destination's own cursors and
        // directory notes all move together. The cursors and notes are reset so
        // the next sync starts reading the destination from the top instead of
        // believing it already saw it.
        store.transaction {
            for (w in written) {
                store.item(w.localId)?.let { store.upsertItem(it.copy(remoteId = w.remoteId, etag = w.etag, data = w.data)) }
            }
            store.setTransport(book, destination.wire, base)
            store.setCursor(book, 0)
            store.forgetBookDirs(book)
            store.clearUnknown(book)
        }
        return Result.Moved(written.size)
    }

    /**
     * Which book a queued op is about (#328). Only this book's ops can make its
     * local rows differ from what its source holds. An op for the phone's own
     * book is waiting to be moved into an account and is never sent, so
     * counting it asked for a sync that could not clear it, under a Sync
     * screen saying nothing was pending. A create or a delete carries its
     * book. An update or a dismiss does not, and the row's book decides - the
     * same rule `pendingCount` uses.
     */
    private fun opBook(store: LocalStore, op: PendingOp): String? = when (op) {
        is PendingOp.Create -> op.book
        is PendingOp.Delete -> op.book
        else -> store.item(op.localId)?.book
    }

    /**
     * Best-effort removal of exactly the rows this attempt wrote, for a failure
     * halfway. Returns false when any removal failed, which is the caller's cue
     * that the destination now holds a partial copy it did not clean.
     */
    private suspend fun cleanup(
        destination: Transport,
        prm: PrmRemote,
        files: FileRemote,
        root: String?,
        written: List<Written>,
    ): Boolean = try {
        for (w in written) {
            when (destination) {
                Transport.MODULE -> prm.delete(w.kind, w.remoteId)
                Transport.FILES -> files.remove(root + w.remoteId, null)
            }
        }
        true
    } catch (e: ServerException) {
        false
    } catch (e: OfflineException) {
        false
    }
}
