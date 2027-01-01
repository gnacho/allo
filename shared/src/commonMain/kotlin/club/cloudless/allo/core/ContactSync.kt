package club.cloudless.allo.core

/**
 * Synchronises the contacts of one address book over CardDAV.
 *
 * Send first, then receive, as for the relationship rows:
 * - Every write is conditional (`If-Match` with the ETag the phone last saw,
 *   `If-None-Match: *` for a new card), so the phone never overwrites an edit
 *   it has not seen.
 * - When the server refuses an edit because the card changed there, the
 *   server's version is kept and the phone's version is stored beside it as a
 *   conflict, for the person to pick. Nothing typed on the phone is thrown
 *   away silently.
 * - A delete refused for the same reason is dropped: the card was edited
 *   elsewhere after the phone last saw it, and keeping it is the safe side.
 * - Receiving uses RFC 6578 sync-collection; when the server no longer accepts
 *   the stored token the whole book is listed again and the phone's copy is
 *   pruned to it.
 */
class ContactSync(
    private val dav: DavRemote,
    private val store: ContactStore,
) {
    data class Report(
        val sent: Int = 0,
        val received: Int = 0,
        val removed: Int = 0,
        val conflicts: Int = 0,
        val offline: Boolean = false,
        /**
         * The address book itself is not on the server - deleted there, or
         * named by a pairing code that was never right. Not an error to throw:
         * nothing on the phone is wrong, there is simply nowhere to put it, and
         * saying which thing is missing is more use than `server 404`.
         */
        val missingBook: Boolean = false,
        /**
         * The server answered about this book, and the answer could not be
         * believed - a 207 of refusals, or a listing that came back empty
         * while the phone holds cards (#93). Nothing was deleted and no token
         * was kept, so the book is listed afresh next time.
         *
         * Reported apart from [offline] because the two mean different things
         * to the run. Offline is the phone having nothing to talk to, and
         * everything after it would fail the same way, so the run stops. A
         * doubtful listing is a server that is answering: this book's notes and
         * tasks can still be sent, every other book can still be synced, and
         * saying the phone is offline about it is simply not true (#266).
         */
        val doubted: Boolean = false,
    )

    suspend fun sync(book: String): Report {
        var report = Report()
        try {
            report = push(book, report)
            report = pull(book, report)
        } catch (e: OfflineException) {
            report = report.copy(offline = true)
        } catch (e: ServerException) {
            when {
                e.status >= 500 -> report = report.copy(offline = true)
                // The one place a collection-level 404 is read, and every 404
                // that gets this far is one. The requests addressed to a card
                // - the PUTs and DELETEs - have their 404s read inside [push],
                // which lets none of them through; everything else, here and
                // in `push`, is a sync-collection or a multiget addressed to
                // the collection itself, and a 404 to one of those means the
                // address book is not there.
                e.status == 404 -> report = report.copy(missingBook = true)
                else -> throw e
            }
        }
        return report
    }

    private suspend fun push(book: String, start: Report): Report {
        var report = start
        for (queued in store.contacts(book).filter { it.dirty || it.deleted }) {
            // Read again: an earlier request in this same run took time, and
            // this card may have been edited or deleted meanwhile.
            val c = store.contact(queued.href)?.takeIf { it.dirty || it.deleted } ?: continue
            if (c.deleted) {
                if (c.isNew) {
                    store.removeContact(c.href) // never reached the server
                    continue
                }
                try {
                    dav.delete(c.href, c.etag)
                } catch (e: ServerException) {
                    when {
                        // Changed elsewhere: drop the local tombstone and let
                        // the pull bring the newer card back.
                        e.status == 412 -> {}
                        // "Already gone" is only one of the things a 404 can
                        // be, so it is worth asking which - the tombstone is
                        // the only record that somebody deleted this. A card
                        // the server still has is left as a tombstone and
                        // asked about again next time, rather than forgotten.
                        e.status == 404 -> if (!gone(book, c.href)) continue
                        else -> throw e
                    }
                }
                store.removeContact(c.href)
                report = report.copy(sent = report.sent + 1)
                continue
            }
            try {
                val etag = dav.put(c.href, c.vcard, ifMatch = if (c.isNew) null else c.etag, create = c.isNew)
                landed(c.href) { now ->
                    now.copy(etag = etag, isNew = false, dirty = now.dirty && now.vcard != c.vcard)
                }
                report = report.copy(sent = report.sent + 1)
            } catch (e: ServerException) {
                when (e.status) {
                    412 -> {
                        val server = dav.multiget(book, listOf(c.href)).firstOrNull()
                        if (server == null) {
                            // Deleted on the server since: write it as new.
                            landed(c.href) { it.copy(isNew = true, etag = null) }
                        } else {
                            landed(c.href) { now ->
                                // Deleted here meanwhile: the next push asks
                                // about the delete and gets its own 412.
                                if (now.deleted) now
                                else now.copy(vcard = server.vcard, etag = server.etag, dirty = false, isNew = false, conflict = now.vcard)
                            }
                            report = report.copy(conflicts = report.conflicts + 1)
                        }
                    }
                    // Deleted on the server since the phone last saw it:
                    // writing it again as new is the answer to that, and it
                    // was the only answer this branch had. With the book
                    // missing instead, it put the card straight back into the
                    // state that produced the 404, so every dirty card spent a
                    // request every sync, for ever, with `sent` never moving
                    // (#96).
                    //
                    // A card the server still has, refused anyway, is left
                    // queued: writing it as new would be refused too, for
                    // existing, and a write that might yet work is worth
                    // repeating - unlike one that cannot.
                    404 -> if (gone(book, c.href)) landed(c.href) { it.copy(isNew = true, etag = null) }
                    else -> throw e
                }
            }
        }
        return report
    }

    /**
     * Writes the answer to a request onto the card as it is now, not as it was
     * when the request left: somebody can edit or delete it while it is out. A
     * card that is not here any more is left that way.
     */
    private fun landed(href: String, change: (StoredContact) -> StoredContact) {
        store.transaction { store.contact(href)?.let { store.upsertContact(change(it)) } }
    }

    /**
     * Whether the card a write got a 404 for really is not on the server.
     *
     * One extra request, and only on a 404, which the 412 branch above already
     * spends for the same reason: the status alone cannot tell a card that is
     * gone from a book that is gone, and those call for opposite answers.
     *
     * The third answer is the one not returned here. A multiget is addressed
     * to the collection, so a 404 to *it* is the book being absent - and it is
     * left to fly, because [sync] already has the one place that reads a
     * collection-level 404 and says so. Catching it to return a third state
     * was the same conclusion reached twice, with two early returns and an
     * enum to carry it.
     *
     * Asked by both branches rather than reasoned about. A create-`PUT` names
     * no version, so in theory a 404 to one can only be the collection - but
     * that is an argument about what servers ought to do, and one request
     * turns it into something the server has actually said. It also answers on
     * the first card instead of the second, which is the difference between a
     * sync wasting one write and a sync wasting one per dirty card.
     */
    private suspend fun gone(book: String, href: String): Boolean =
        dav.multiget(book, listOf(href)).isEmpty()

    /**
     * Whether a refused sync-collection is the token having expired, which is
     * the only reading of it that leads to a full listing.
     *
     * The body carries `valid-sync-token` when that is what happened (RFC 6578
     * 3.2). [ServerException] keeps the first 300 characters of it, which is
     * enough: it is an error document whose point is that element, not a page
     * with it buried at the bottom. A 409 is taken at its word - it is not a
     * status this server family uses for permissions.
     */
    private fun expiredToken(e: ServerException): Boolean =
        e.status == 409 || (e.status == 403 && e.message?.contains("valid-sync-token") == true)

    private suspend fun pull(book: String, start: Report): Report {
        var report = start
        val token = store.syncToken(book)
        val result = try {
            dav.syncCollection(book, token)
        } catch (e: ServerException) {
            // A 403 or 409 here is meant to be "that sync-token is too old,
            // ask for everything instead" - and asking for everything is the
            // one mode that deletes by absence, so it is worth being sure
            // that is what the server said.
            //
            // RFC 6578 says it says it with a `valid-sync-token` element in
            // the body. A 403 without one is about permission: a share pulled,
            // an ACL changed, an auth gateway in the way. Those used to take
            // the same branch, and then an address book the phone could no
            // longer read was an address book to delete. Issue #93.
            if (token == null || !expiredToken(e)) throw e
            null
        }
        val sync = result ?: dav.syncCollection(book, null)
        val full = result == null || token == null

        val local = store.contacts(book).associateBy { it.href }
        val wanted = sync.changed.filter { ref ->
            val mine = local[ref.href]
            // A card with unsent changes is left alone: the next push resolves it.
            mine == null || (!mine.dirty && !mine.deleted && (ref.etag == null || ref.etag != mine.etag))
        }
        val cards = if (wanted.isEmpty()) emptyList() else wanted.chunked(50).flatMap { dav.multiget(book, it.map(DavRef::href)) }
        // A multiget answers per href, so a card can be listed and still not
        // come back from it: a 403 or 404 for that one response, a card the
        // server fails to read, a proxy cutting a large multistatus short.
        // Asked for by href rather than counted, because a server is free to
        // answer with something nobody asked about. Issue #114.
        val handedOver = cards.mapTo(mutableSetOf()) { it.href }
        val short = wanted.any { it.href !in handedOver }

        store.transaction {
            for (card in cards) {
                val mine = store.contact(card.href)
                // Changed here while the cards were on their way: left alone,
                // like the ones that already had unsent changes above.
                if (mine != null && (mine.dirty || mine.deleted)) continue
                store.upsertContact(
                    StoredContact(card.href, book, card.etag, card.vcard, conflict = mine?.conflict),
                )
            }
            var removed = 0
            // A full listing says what the server has, so everything else is
            // deleted - as long as the listing can be believed. It cannot when
            // part of it was refused, and it should not be when it came back
            // empty while the phone holds cards: that is what a 207 of
            // refusals looks like, and also what a proxy's idea of an answer
            // looks like. An address book that really was emptied looks the
            // same and is far rarer, so the phone keeps the cards and says
            // nothing was finished. Issue #93.
            val believable = sync.refused == 0 && (sync.changed.isNotEmpty() || local.isEmpty())
            val gone = if (full && believable) {
                val listed = sync.changed.map { it.href }.toSet()
                local.values.filter { it.href !in listed && !it.isNew }.map { it.href }
            } else if (full) {
                emptyList()
            } else {
                sync.removed
            }
            for (href in gone) {
                val mine = store.contact(href) ?: continue
                if (mine.isNew) continue
                // An unsent edit wins over a delete up there, as it does when
                // the write finds the card gone: it goes again as a new one.
                if (mine.dirty && !mine.deleted) {
                    store.upsertContact(mine.copy(isNew = true, etag = null))
                    continue
                }
                store.removeContact(href)
                removed++
            }
            // The token is only worth keeping when the listing it came with
            // was worth acting on. Storing it after an answer that could not be
            // believed would make the next sync incremental from that point and
            // never look at the whole book again - so the cards kept here would
            // be kept for ever, out of step and unnoticed.
            //
            // A multiget that came back short is the same debt one level down:
            // the listing was acted on, but not all of it, and a token saying
            // otherwise means the card that did not arrive is never asked for
            // again. So the token is not kept and the next run lists the book
            // afresh. A card genuinely deleted between the listing and the
            // multiget stops being listed, so this settles rather than loops.
            //
            // What it deliberately does not do is call the run offline. That
            // breaks out of the book in `syncNow` before the notes and tasks
            // are synced at all, and trading one card for every row is the
            // trade #103 was about.
            //
            // And the line below used to do exactly that. Measured, two paired
            // books with a note waiting in each and a server that answered a
            // 207 with nothing in it for the first one: the whole run was one
            // `REPORT`, the module was never asked, both notes stayed waiting,
            // the second book was asked nothing at all, and every later run
            // did the same. All of it reported as being offline, in a run that
            // had just had a card accepted by PUT (#266).
            if (full && !believable) {
                report = report.copy(doubted = true)
            } else if (!short) {
                store.setSyncToken(book, sync.token)
            }
            report = report.copy(received = report.received + cards.size, removed = report.removed + removed)
        }
        return report
    }
}

/** What the contact screens call; every change is local first. */
class Contacts(private val store: ContactStore, private val newUid: () -> String) {
    fun create(book: String, name: String): StoredContact {
        val uid = newUid()
        val c = StoredContact(book + uid + ".vcf", book, null, VCard.create(uid, name).write(), dirty = true, isNew = true)
        store.upsertContact(c)
        return c
    }

    /**
     * Adds somebody copied from the phone's address book, with everything the
     * phone had: numbers, addresses, birthday, organisation, note.
     *
     * Separate from [create] above, which takes a name because that is all a
     * person typing into this app can give it.
     */
    fun create(book: String, person: Import.Person): StoredContact {
        val uid = newUid()
        val c = StoredContact(book + uid + ".vcf", book, null, Import.card(uid, person).write(), dirty = true, isNew = true)
        store.upsertContact(c)
        return c
    }

    /**
     * Changes a card here.
     *
     * An open conflict is closed by this, because editing is already the
     * decision it was asking for: the change is made on top of the server's
     * version, with the notice in sight. Left open, [keepMine] would still be
     * offering to put back a version that is now older than what is on screen,
     * and pressing it - which reads as "put my version back" - took away the
     * number somebody had just typed (#158).
     */
    fun edit(href: String, change: (VCard) -> Unit): StoredContact {
        val c = store.contact(href) ?: throw NoSuchElementException(href)
        val card = VCard.parse(c.vcard).also(change)
        return c.copy(vcard = card.write(), dirty = true, conflict = null).also(store::upsertContact)
    }

    fun delete(href: String) {
        val c = store.contact(href) ?: return
        store.upsertContact(c.copy(deleted = true))
    }

    /** Keep the phone's version that lost a conflict: it is sent next sync,
     *  over the server version the phone has now seen. */
    fun keepMine(href: String) {
        val c = store.contact(href) ?: return
        val mine = c.conflict ?: return
        store.upsertContact(c.copy(vcard = mine, dirty = true, conflict = null))
    }

    fun keepServer(href: String) {
        val c = store.contact(href) ?: return
        store.upsertContact(c.copy(conflict = null))
    }
}
