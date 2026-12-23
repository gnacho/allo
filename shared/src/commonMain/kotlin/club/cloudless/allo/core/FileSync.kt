package club.cloudless.allo.core

/**
 * Synchronises the relationship rows of one address book with plain files on
 * the server, for servers that do not have the ocapps `prm` module.
 *
 * The same job as [PrmSync] against a different kind of server, and the parts
 * that are about the app rather than about the transport are shared with it:
 * sending the queue is [Outbox], where a row should be written is
 * [FileLayout], and the report is [PrmSync.Report] so the screens do not need
 * to know which transport ran.
 *
 * ### Reading, without a change feed
 *
 * There is no cursor to ask for. Measured against a real server (#61):
 * `REPORT sync-collection` answers 400 on a files collection and
 * `supported-report-set` is not published at all, so RFC 6578 is out. What
 * does work is that **a directory's etag changes when a file anywhere below it
 * is written** - verified, including through a level of nesting. So:
 *
 * 1. Ask for the root's etag alone. Unchanged means nothing under it changed:
 *    stop. This is every sync of every ordinary day, and it costs one request
 *    of about 350 bytes.
 * 2. Changed: list the root's children and compare their etags, which says
 *    which contacts were touched.
 * 3. Descend only into those, and read only the files whose own etag moved.
 *
 * A full listing of a flat collection measured 308 bytes per entry, so the
 * alternative - list everything, every time - would be around 600 KB a sync
 * for a couple of thousand rows. That is the whole argument for one directory
 * per contact.
 *
 * ### What this does not do
 *
 * Nothing here versions a write. A PUT replaces what is there, which is
 * exactly what the module's PUT does; two phones editing the same row between
 * syncs means the later one wins, with or without files. Being cleverer here
 * than the module would mean the same app behaving differently depending on
 * what the server has installed, which is worse than the shortcoming.
 *
 * One difference is unavoidable, and it falls on the safe side. An edit sent
 * to the module for a row somebody else deleted meets a 404, and the module
 * transport then drops the local row and reports the edit as lost. A PUT to a
 * path nobody is using does not fail - it writes the file. So here that edit
 * brings the row back instead of losing it. The alternative would be sending
 * the edit with `If-Match`, which turns every ordinary race between two phones
 * into a refusal and throws away what somebody typed. Resurrecting a row is
 * recoverable by deleting it again; the other way round is not recoverable at
 * all.
 */
class FileSync(
    private val remote: FileRemote,
    private val store: LocalStore,
    /** The app's own folder on the server, with a trailing slash. */
    private val base: String,
    private val now: () -> Long,
) {
    private val outbox = Outbox(store, { book ->
        // Both halves, and the second one is the one that matters. Forgetting
        // the directories only makes the next pass *look*; the rows' own etags
        // are what it compares against, and a refused edit never changed
        // those - so the pass would list everything, find every etag matching,
        // read nothing, and leave the phone showing an edit that the server
        // has refused for good. Measured as a failing test before it was a
        // line of code.
        store.forgetBookDirs(book)
        for (row in store.items(book)) store.upsertItem(row.copy(etag = null))
    }, now)

    suspend fun sync(book: String): PrmSync.Report {
        var report = PrmSync.Report()
        try {
            report = outbox.push(book, report) { op, item -> send(book, op, item) }
            report = pull(book, report)
        } catch (e: OfflineException) {
            report = report.copy(offline = true)
        } catch (e: PathMissingException) {
            // Reported as an unfinished run, which is what the screens need to
            // know: there is still something waiting to go up. The one thing it
            // must not be is a row quietly disappearing - and, measured, the
            // one thing it must not be either is the whole run stopping here:
            // this used to say `offline`, and every book after this one was
            // then asked nothing at all (#268).
            report = report.copy(unfinished = true)
        } catch (e: ServerException) {
            if (e.status >= 500) report = report.copy(offline = true) else throw e
        }
        return report
    }

    private fun root(book: String) = base + FileLayout.bookDir(book) + "/"

    // --- Sending -------------------------------------------------------------

    private suspend fun send(book: String, op: PendingOp, item: Item?) {
        when (op) {
            is PendingOp.Create -> {
                val row = item ?: return store.removeOp(op.opId)
                val etag = put(book, row)
                store.transaction {
                    val current = store.item(op.localId)
                    if (current != null) {
                        store.upsertItem(current.copy(remoteId = FileLayout.path(current), etag = etag, updatedAt = now()))
                    }
                    store.removeOp(op.opId)
                }
            }
            // An update and a dismiss are the same request here. A dismiss on
            // the module is its own verb because the server works out the next
            // occurrence; the phone already did that itself before queueing
            // this (`Crm.dismissReminder`, against rules pinned to the
            // server's by 1200 generated cases), so what is left to send is
            // the row as it now stands.
            is PendingOp.Update, is PendingOp.Dismiss -> {
                val row = item ?: return store.removeOp(op.opId)
                if (row.remoteId == null) return store.removeOp(op.opId)
                val etag = put(book, row)
                store.transaction {
                    if (outbox.isLatest(op)) {
                        store.item(op.localId)?.let { store.upsertItem(it.copy(etag = etag, updatedAt = now())) }
                    }
                    store.removeOp(op.opId)
                }
            }
            is PendingOp.Delete -> {
                try {
                    remote.remove(root(book) + op.remoteId, null)
                } catch (e: ServerException) {
                    // Not there: which is what was asked for. Said here rather
                    // than in [Outbox], because on this transport a 404 is
                    // about a path and only the caller knows what the path
                    // was for.
                    if (e.status != 404) throw e
                }
                store.removeOp(op.opId)
            }
        }
    }

    /**
     * Writes one row, making its directory first.
     *
     * The directory is made every time rather than remembered: MKCOL on
     * something that is already there answers 405, the implementation treats
     * that as done, and one extra request on a write is not worth a second
     * piece of state that can be wrong.
     */
    private suspend fun put(book: String, row: Item): String? {
        val dir = root(book) + FileLayout.dir(row.kind, row.contact)
        try {
            remote.makeCollection(dir)
            return remote.write(root(book) + FileLayout.path(row), Json.write(body(row)), null, create = false)
        } catch (e: ServerException) {
            // The path is not there and could not be made. Not a refusal of
            // the row, which has not been read by anybody: see
            // [PathMissingException] for why that distinction is the whole
            // reason this catch exists.
            if (e.status == 404 || e.status == 409) throw PathMissingException("$dir: ${e.message}")
            throw e
        }
    }

    /**
     * The row as it goes in the file.
     *
     * Its own JSON plus who it belongs to, so the file says what it is without
     * its path having to be read. The path is a convenience for whoever opens
     * the folder; this is what the app reads back.
     *
     * No `id`: the file is the id. A row carrying one would be carrying the
     * module's name for it, which on this server means nothing.
     */
    private fun body(row: Item): JsonValue.Obj {
        var out = row.data.with("book", row.book)
        out = if (row.contact.isNullOrEmpty()) JsonValue.Obj(out.fields - "contact") else out.with("contact", row.contact)
        return JsonValue.Obj(out.fields - "id")
    }

    // --- Reading -------------------------------------------------------------

    private suspend fun pull(book: String, start: PrmSync.Report): PrmSync.Report {
        var report = start
        val root = root(book)
        rewindToUnknown(book)

        // Nothing has ever been written for this book: no folder, nothing to
        // read. Not an error - it is what a first sync of an empty book looks
        // like, and the first write will make the folder.
        val rootRefs = try {
            remote.list(root, children = false)
        } catch (e: ServerException) {
            if (e.status == 404) return report else throw e
        }
        val rootEtag = rootRefs.refs.firstOrNull()?.etag
        if (rootEtag != null && rootEtag == store.dirEtag(book, "")) return report

        val listing = remote.list(root, children = true)
        // Depth 1 includes the collection itself; it is not one of its own
        // children and descending into it would read the whole book.
        val dirs = listing.refs.filter { it.collection && !same(it.href, root) }
        val mine = store.items(book).groupBy { FileLayout.dir(it.kind, it.contact) }

        for (dir in dirs) {
            val name = FileLayout.canonical(dir.href.trimEnd('/').substringAfterLast('/'))
            if (dir.etag != null && dir.etag == store.dirEtag(book, name)) continue
            report = try {
                descend(book, root, name, dir.etag, mine[name].orEmpty(), report)
            } catch (e: ServerException) {
                // The folder was there a request ago - the root listing named
                // it - and is not there now, so somebody cleared this person's
                // history while the sync was running. Nothing to read and
                // nothing to decide: the run is left unfinished, and the next
                // one lists the root, does not find the folder, and forgets its
                // rows through the one path that does that (#103). Before this
                // the 404 came out of `sync` as `server 404` and took the rest
                // of the book's folders down with it.
                if (e.status != 404) throw e
                report.copy(unfinished = true)
            }
        }

        // A directory the phone has rows under that the server no longer lists.
        // Deleting a contact's whole folder is a legitimate way to clear their
        // history, and the rows have to go with it.
        //
        // Only when the listing is worth subtracting from, though. Two ways it
        // is not, and both of them used to delete the book (#93):
        //
        // - it refused part of itself, so what is missing from it is not
        //   evidence of anything;
        // - it came back with no folders at all while the phone holds rows
        //   under several. A book really being emptied looks exactly like this,
        //   and it is the rarer of the two by a long way: the other one is any
        //   server that answers a 207 of refusals, or a proxy in a bad mood.
        //   Showing rows that are no longer there is recoverable; deleting the
        //   only copy of what somebody wrote is not.
        val listed = dirs.map { FileLayout.canonical(it.href.trimEnd('/').substringAfterLast('/')) }.toSet()
        val trustworthy = listing.refused == 0 && (dirs.isNotEmpty() || mine.isEmpty())
        if (trustworthy) {
            for ((name, rows) in mine) {
                if (name in listed) continue
                report = forget(book, name, rows, report)
            }
        } else {
            // The run must not look finished, or the next one would skip it on
            // the root etag and never look again. Said on screen about this
            // book, rather than as the phone being offline: there may be
            // nothing wrong with the server, and there is certainly a network -
            // this run has just had a PUT accepted (#268).
            report = report.copy(unfinished = true)
        }

        // Last, and only once everything below it went in: a crash halfway
        // leaves the root looking changed and the next sync descends again,
        // which is the cheap mistake. The expensive one is the other way.
        //
        // And not at all when the listing could not be believed. The root etag
        // is the phone's note that it has seen this version of the book; taking
        // that note on an answer it decided to ignore would make every later
        // sync stop at the cheap Depth 0 check and never look inside again. The
        // rows would be kept - which was the point - and then kept for ever,
        // out of step with the server and nobody any the wiser.
        // `report.unfinished` is the descent saying the same thing about a
        // folder: it did not believe a listing, or found one gone mid-run.
        // Nothing else can have set it by here - `push` throws rather than
        // reports - so it means exactly "this run did not finish", and a note
        // that the book has been seen at this version would be a note that is
        // not true.
        if (trustworthy && !report.unfinished) store.setDirEtag(book, "", rootEtag)
        return report
    }

    /**
     * Forgets this book's directory etags, so the next listing descends
     * everywhere, now that this build knows a name an earlier run met and
     * could not place (#144).
     *
     * There is no cursor here to rewind: what keeps a sync from reading a
     * directory is the etag of the directory, and an unread file does not
     * change it. So the whole book is read again, which is why the number
     * written down is [Unknown.WHOLE_BOOK] rather than a position in a log.
     */
    private fun rewindToUnknown(book: String) {
        val unknown = store.unknown(book) ?: return
        if (unknown.kinds.none { Kind.fromWire(it) != null }) return
        store.transaction {
            store.forgetBookDirs(book)
            store.clearUnknown(book)
        }
    }

    private suspend fun descend(
        book: String,
        root: String,
        name: String,
        etag: String?,
        rows: List<Item>,
        start: PrmSync.Report,
    ): PrmSync.Report {
        var report = start
        val listing = remote.list(root + name + "/", children = true)
        val present = listing.refs
        val plan = FileLayout.plan(present, rows)

        // Written down before anything is read, because the etag of this
        // directory is about to be stored and that is what stops the next sync
        // from coming back in here at all (#144).
        for (ref in present) {
            if (ref.collection) continue
            FileLayout.unknownKind(ref.href.substringAfterLast('/'))?.let {
                store.noteUnknown(book, Unknown.WHOLE_BOOK, it)
            }
        }

        for (file in plan.fetch) {
            val ref = FileLayout.parse(file) ?: continue
            // A queued edit of this row is the newer truth and is going out on
            // the next push; reading the server's older version over it would
            // undo something somebody typed.
            if (store.pendingOps().any { it.localId == ref.localId }) continue
            val href = root + name + "/" + file
            val body = remote.read(href) ?: continue
            val data = runCatching { Json.parseObject(body) }.getOrNull() ?: continue
            val fileEtag = present.firstOrNull { same(it.href, href) }?.etag
            store.transaction {
                // Read back from the server, so it says nothing about a refusal
                // and must not claim there was never one (#270).
                store.upsertItemFromServer(
                    Item(
                        localId = ref.localId,
                        // The row's name on the server is its path under the
                        // book's root, which is what `FileLayout.path` builds
                        // for a row going the other way.
                        remoteId = "$name/$file",
                        kind = ref.kind,
                        book = data.string("book")?.takeIf { it.isNotEmpty() } ?: book,
                        contact = data.string("contact")?.takeIf { it.isNotEmpty() },
                        data = data,
                        updatedAt = now(),
                        etag = fileEtag,
                    ),
                )
            }
            report = report.copy(received = report.received + 1)
        }

        // A row of ours whose file was not in the listing is a row somebody
        // deleted - or a row the listing did not mention, which is not the same
        // thing and used to be indistinguishable. #93 taught the top of [pull]
        // that much; this is the same lesson one level down, where it was
        // missing, and the rows under one person's folder are no less theirs
        // than the whole book is (#102).
        //
        // Asked instead of guessed, as a 404 to a write is (#96): one request
        // each, only for the files that are about to be deleted, so an ordinary
        // sync pays nothing and a real deletion pays as much as the deletion.
        // That beats the heuristic the root uses, which cannot tell "this
        // person's history was cleared" - an everyday thing - from "the server
        // did not list it", and so would have to keep the rows for ever.
        val absent = mutableListOf<String>()
        var keptBack = false
        for (id in plan.remove) {
            val row = rows.firstOrNull { it.localId == id } ?: continue
            if (remote.read(root + name + "/" + FileLayout.name(row.kind, row.localId)) == null) {
                absent += id
            } else {
                keptBack = true
            }
        }
        report = drop(absent, report)

        // Not believed means not written down. The folder's etag is the phone's
        // note that it has seen this version of it, and a listing that hid a
        // file - or refused one, which reaches here as a file that is missing
        // and still readable - is not a version of anything. Refusals over
        // files the phone does not hold are counted for the same reason: a row
        // written elsewhere that this listing would not name must not be shut
        // out by an etag saying there is nothing new to see.
        if (keptBack || listing.refused > 0) return report.copy(unfinished = true)
        store.setDirEtag(book, name, etag)
        return report
    }

    /** A whole directory gone from the server. */
    private fun forget(book: String, name: String, rows: List<Item>, start: PrmSync.Report): PrmSync.Report {
        val report = drop(rows.map { it.localId }, start)
        store.forgetDir(book, name)
        return report
    }

    /**
     * Rows the server no longer has.
     *
     * A delete up there wins over a row with nothing queued against it. It does
     * not win over an unsent edit: that row is offered again as a create, which
     * is what a PUT to a missing path already did here anyway, and what the
     * module now does too (#142). The report used to count those instead and
     * call them lost, with no screen reading the count.
     */
    private fun drop(localIds: List<String>, start: PrmSync.Report): PrmSync.Report {
        var report = start
        store.transaction {
            for (id in localIds) {
                val queued = store.pendingOps().filter { it.localId == id }
                if (queued.any { it !is PendingOp.Delete }) {
                    store.offerAgainAfterRemoteDelete(id)
                    continue
                }
                queued.forEach { store.removeOp(it.opId) }
                store.deleteItem(id)
                report = report.copy(received = report.received + 1)
            }
        }
        return report
    }

    /** Two hrefs for the same thing, which may differ by a trailing slash. */
    private fun same(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')
}
