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
    )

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
        for (c in store.contacts(book).filter { it.dirty || it.deleted }) {
            if (c.deleted) {
                if (c.isNew) {
                    store.removeContact(c.href) // never reached the server
                    continue
                }
                try {
                    dav.delete(c.href, c.etag)
                } catch (e: ServerException) {
                    if (e.status != 404 && e.status != 412) throw e
                    // 404: already gone. 412: changed elsewhere; drop the local
                    // tombstone and let the pull bring the newer card back.
                }
                store.removeContact(c.href)
                report = report.copy(sent = report.sent + 1)
                continue
            }
            try {
                val etag = dav.put(c.href, c.vcard, ifMatch = if (c.isNew) null else c.etag, create = c.isNew)
                store.upsertContact(c.copy(etag = etag, dirty = false, isNew = false))
                report = report.copy(sent = report.sent + 1)
            } catch (e: ServerException) {
                when (e.status) {
                    412 -> {
                        val server = dav.multiget(book, listOf(c.href)).firstOrNull()
                        if (server == null) {
                            // Deleted on the server since: write it as new.
                            store.upsertContact(c.copy(isNew = true, etag = null))
                        } else {
                            store.upsertContact(c.copy(vcard = server.vcard, etag = server.etag, dirty = false, isNew = false, conflict = c.vcard))
                            report = report.copy(conflicts = report.conflicts + 1)
                        }
                    }
                    404 -> store.upsertContact(c.copy(isNew = true, etag = null))
                    else -> throw e
                }
            }
        }
        return report
    }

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

        store.transaction {
            for (card in cards) {
                val mine = local[card.href]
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
                val mine = local[href] ?: continue
                if (mine.isNew) continue
                store.removeContact(href)
                removed++
            }
            // The token is only worth keeping when the listing it came with
            // was worth acting on. Storing it after an answer that could not be
            // believed would make the next sync incremental from that point and
            // never look at the whole book again - so the cards kept here would
            // be kept for ever, out of step and unnoticed.
            if (full && !believable) {
                report = report.copy(offline = true)
            } else {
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

    fun edit(href: String, change: (VCard) -> Unit): StoredContact {
        val c = store.contact(href) ?: throw NoSuchElementException(href)
        val card = VCard.parse(c.vcard).also(change)
        return c.copy(vcard = card.write(), dirty = true).also(store::upsertContact)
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
