package club.cloudless.allo.core

/**
 * Everything held here, as one file that can be put back.
 *
 * The sibling of [Export], and deliberately a different file for a different
 * job: that one is Markdown for a person to read, this one is JSON for the app
 * to restore. One file trying to be both would be bad at both - a format
 * readable in ten years cannot also carry etags and pending operations without
 * becoming unreadable.
 *
 * It exists for the configuration this app allows and most of its rivals do
 * not: no account, no server, nothing synced anywhere. In that configuration
 * the phone holds the only copy of somebody's record of their own
 * relationships, and losing the phone loses the lot.
 *
 * Three decisions, each the reason the format looks like this:
 *
 * - **One JSON file, not an archive.** Everything here is already text -
 *   vCards and the server's own JSON - so a single file can be read with `jq`,
 *   opened in an editor and diffed. An archive would add a format to document
 *   and a zip reader to carry, for nothing.
 * - **The sync bookkeeping goes in**, hrefs and etags and server ids and the
 *   queue of operations not yet pushed. Calling it "internal" and stripping it
 *   would be wrong twice: a phone with an edit it has not uploaded yet is part
 *   of what that phone was, and a restore without server identity re-uploads
 *   everything the server already has.
 * - **The app token does not.** It lives in the Keystore, is revocable from
 *   the web, and belongs to a phone rather than to a backup.
 *
 * A row this version cannot read is dropped rather than failing the file: a
 * backup is read by whatever version is installed on the day the phone was
 * lost, which is not the version that wrote it.
 */
object Backup {
    /** Bumped only for a change this version could not otherwise survive. */
    const val VERSION = 1L

    /** What a file holds, once read. */
    data class Content(
        val exportedAt: Long,
        val contacts: List<StoredContact>,
        val items: List<Item>,
        val pending: List<PendingOp>,
        /** Absent from files written before #232, which reads as "nothing to
         *  put back" rather than as "everything off". */
        val settings: Settings = Settings.NONE,
    )

    /**
     * The phone's own settings, as opposed to data about anybody.
     *
     * None of this goes near the server - it is about one phone - and that is
     * exactly why the backup is the only place it can travel. The hint over
     * this feature says a new phone can be put back "the way this one is", and
     * for a while the file held every person and every row and none of the
     * seven switches that decide what the app actually does: measured on a
     * device, a real file with `['allo', 'exported_at', 'contacts', 'items',
     * 'pending']` written by a phone whose daily reminder and call watching
     * were both on (#232).
     *
     * A phone restored with the reminder off is a phone that stops reminding,
     * without saying so, which is the failure #188 is about.
     *
     * Every field is nullable, and null means "the file does not say". Older
     * files say nothing about any of it, and a platform without a setting -
     * desktop has no mirror - writes nothing rather than writing `false`,
     * which would switch it off on the phone that does have one.
     *
     * What is deliberately **not** here: what has been snoozed, and which
     * reminders have already gone out today. Those are about a day, not about
     * a phone, and the day a backup is restored is not the day it was written.
     */
    data class Settings(
        val accent: String? = null,
        val notify: Boolean? = null,
        val notifyHour: Int? = null,
        val digestWeekday: Int? = null,
        val calls: Boolean? = null,
        val mirror: Boolean? = null,
        val lock: Boolean? = null,
        /** Kept out of screenshots and the recents preview (#340). No
         *  permission is behind it, so a restore always honours it. */
        val hideScreen: Boolean? = null,
    ) {
        companion object {
            /** Nothing said, which is what a file from before #232 says. */
            val NONE = Settings()
        }
    }

    /**
     * Which of the switches the phone being restored onto could honour.
     *
     * Asked of the platform, because three of the seven are not the app's to
     * decide: the mirror needs the address book, the call watching needs the
     * phone state, and the reminder needs notifications. The app lock needs
     * the phone to have a lock at all.
     */
    data class Allowed(
        val notify: Boolean,
        val calls: Boolean,
        val mirror: Boolean,
        val lock: Boolean,
    )

    /** A switch the file wanted on that this phone will not be told to turn on. */
    enum class Held { NOTIFY, CALLS, MIRROR, LOCK }

    /** @param settings what to apply, @param held what was left alone and why it needs saying. */
    data class Restorable(val settings: Settings, val held: List<Held>)

    /**
     * What of [s] this phone can be set to, and what it cannot.
     *
     * The rule is not "apply what the file says". Writing `true` into a switch
     * whose permission has not been granted leaves a switch that says ON and
     * does nothing, which is what #176 and #224 both were, and a restore is
     * the worst moment to manufacture one: nobody is watching that screen,
     * they are watching the counts.
     *
     * So: turning something **off** is always honoured, because nothing can
     * refuse it. Turning something **on** is honoured only where the phone
     * says it is allowed, and the rest comes back as [Held] for the screen to
     * name. The times and the accent are always applied - an hour is harmless
     * on a phone with the reminder off, and it is there for when it is turned
     * on.
     */
    fun restorable(s: Settings, allowed: Allowed): Restorable {
        val held = mutableListOf<Held>()
        fun switch(wanted: Boolean?, may: Boolean, which: Held): Boolean? = when {
            wanted != true -> wanted
            may -> true
            else -> {
                held += which
                // Not null: the file did say, and what it said cannot be done.
                // False is the honest state of a switch nothing is behind.
                false
            }
        }
        return Restorable(
            s.copy(
                notify = switch(s.notify, allowed.notify, Held.NOTIFY),
                calls = switch(s.calls, allowed.calls, Held.CALLS),
                mirror = switch(s.mirror, allowed.mirror, Held.MIRROR),
                lock = switch(s.lock, allowed.lock, Held.LOCK),
            ),
            held,
        )
    }

    /**
     * What restoring a [Content] onto what is already here would do.
     *
     * Worked out before anything is written so the counts can be shown and so
     * the rules are decided in one place rather than in the middle of a
     * transaction.
     */
    data class Plan(
        /** Cards this phone does not have. */
        val contacts: List<StoredContact>,
        /** Rows to write: missing here, or here in an older version. */
        val items: List<Item>,
        /** Uploads to queue again, with their ids reassigned by the store. */
        val pending: List<PendingOp>,
        /** Cards already here, left exactly as they are. */
        val contactsKept: Int,
        /** Rows already here in the same version or newer. */
        val itemsKept: Int,
        /**
         * Rows in [items] that were already here in an older version, and are
         * being written over it rather than added (#296).
         *
         * Counted apart because the dialog before the restore promises that
         * nothing already here changes, and the one after it used to call
         * every row in [items] added.
         */
        val itemsOverwritten: Int = 0,
        /** Rows whose person is on no card, here or in the file. */
        val orphans: Int,
        /** People the file filed under a book this phone does not have, moved
         *  into the phone's own book so that they can be seen at all (#130).
         *  Reported, because it changes where somebody has to go and look. */
        val movedHere: Int = 0,
        /**
         * Hrefs of people already here whom the file has marked and this phone
         * has not (#212).
         *
         * Separate from [contacts] on purpose: marking somebody is adding a
         * fact, while writing their card back would replace a live address
         * with an older one, which is the thing a restore must never do. Their
         * card is left exactly as it is; only the mark is added.
         */
        val markFavorite: List<String> = emptyList(),
        /**
         * How many people [contacts] is, which is not how many cards the file
         * held (#256).
         *
         * A backup is a faithful copy of the rows, and a person who is in an
         * account book and in the phone's own book is two rows - so the file
         * carries both, deliberately ([Export] says why). Restoring them onto
         * a phone that has neither book files both under the same href, and
         * what lands is one row. Counting the cards told somebody "added 13
         * people" over a phone holding 10.
         */
        val people: Int = contacts.size,
    )

    // --- Writing -------------------------------------------------------------

    fun write(content: Content): String = Json.write(
        jsonObj(
            "allo" to VERSION,
            "exported_at" to content.exportedAt,
            "contacts" to JsonValue.Arr(content.contacts.map(::contact)),
            "items" to JsonValue.Arr(content.items.map(::item)),
            "pending" to JsonValue.Arr(content.pending.mapNotNull(::op)),
            // Not a version bump. An older app reading this ignores the key
            // and restores everything else, which is the behaviour wanted on
            // the day a phone is lost; bumping VERSION would make that same
            // app refuse the whole file over seven switches (`version >
            // VERSION` is a refusal, by design).
            "settings" to settings(content.settings),
        )
    )

    private fun settings(s: Settings) = jsonObj(
        "accent" to s.accent,
        "notify" to s.notify,
        "notify_hour" to s.notifyHour?.toLong(),
        "digest_weekday" to s.digestWeekday?.toLong(),
        "calls" to s.calls,
        "mirror" to s.mirror,
        "lock" to s.lock,
        "hide_screen" to s.hideScreen,
    )

    /** `allo-backup-2026-12-20.json`, so a folder of them sorts by date. */
    fun fileName(today: CivilDate): String =
        "allo-backup-${today.year}-${two(today.month)}-${two(today.day)}.json"

    private fun two(n: Int) = if (n < 10) "0$n" else "$n"

    private fun contact(c: StoredContact) = jsonObj(
        "href" to c.href,
        "book" to c.book,
        "etag" to c.etag,
        "vcard" to c.vcard,
        "dirty" to c.dirty,
        "new" to c.isNew,
        "deleted" to c.deleted,
        "conflict" to c.conflict,
        // Somebody's own choice, and the only copy of it: see `StoredContact`.
        "favorite" to c.favorite,
    )

    private fun item(i: Item) = jsonObj(
        "local_id" to i.localId,
        "remote_id" to i.remoteId,
        "kind" to i.kind.wire,
        "book" to i.book,
        "contact" to i.contact,
        "updated_at" to i.updatedAt,
        // The version the server had, so a restored phone does not read back
        // every row it just restored to be told what it already has. Null on
        // the module transport, which versions nothing, and written out anyway
        // rather than conditionally: a field that is sometimes absent and
        // sometimes null is two shapes for one fact (#105).
        "etag" to i.etag,
        "data" to i.data,
        // What the server would not take travels with the row, because a
        // refusal is the plainest case of the "what has not been uploaded yet"
        // this file promises: the row is here, the server does not hold what it
        // says, and nothing is queued to tell it so - a refused row has no op
        // left (#138). Leaving these four out put a row back carrying a remote
        // id, no op and no refusal, which every screen reads as up to date: the
        // count the sync screen shows and the way back an edit offers (#138,
        // #234) both went missing with the backup (#248).
        "rejected_at" to i.rejectedAt,
        "rejected_status" to i.rejectedStatus,
        "rejected_reason" to i.rejectedReason,
        // The text the server refused, rather than what the row shows now, so
        // the sheet can still say what was turned down.
        "rejected_input" to i.rejectedInput,
    )

    private fun op(o: PendingOp): JsonValue.Obj? = when (o) {
        is PendingOp.Create -> jsonObj("op" to "create", "local_id" to o.localId, "kind" to o.kind.wire, "book" to o.book, "contact" to o.contact, "input" to o.input)
        is PendingOp.Update -> jsonObj("op" to "update", "local_id" to o.localId, "kind" to o.kind.wire, "input" to o.input)
        is PendingOp.Delete -> jsonObj("op" to "delete", "local_id" to o.localId, "kind" to o.kind.wire, "book" to o.book, "remote_id" to o.remoteId)
        is PendingOp.Dismiss -> jsonObj("op" to "dismiss", "local_id" to o.localId, "kind" to o.kind.wire)
    }

    // --- Reading -------------------------------------------------------------

    /** What [write] wrote, or null when the file is not one of ours. */
    fun read(text: String): Content? {
        val root = runCatching { Json.parse(text) as? JsonValue.Obj }.getOrNull() ?: return null
        // The marker is the whole check. Restoring an arbitrary JSON file that
        // happens to have a "contacts" key would be a way to lose data to a
        // mis-tap in a file picker.
        val version = root.long("allo") ?: return null
        if (version > VERSION) return null
        return Content(
            exportedAt = root.long("exported_at") ?: 0,
            contacts = root.array("contacts").orEmpty().mapNotNull { readContact(it) },
            items = root.array("items").orEmpty().mapNotNull { readItem(it) },
            pending = root.array("pending").orEmpty().mapNotNull { readOp(it) },
            settings = readSettings(root.obj("settings")),
        )
    }

    private fun readSettings(o: JsonValue.Obj?): Settings {
        if (o == null) return Settings.NONE
        return Settings(
            accent = o.string("accent"),
            notify = o.bool("notify"),
            notifyHour = o.long("notify_hour")?.toInt(),
            digestWeekday = o.long("digest_weekday")?.toInt(),
            calls = o.bool("calls"),
            mirror = o.bool("mirror"),
            lock = o.bool("lock"),
            hideScreen = o.bool("hide_screen"),
        )
    }

    private fun readContact(v: JsonValue): StoredContact? {
        val o = v as? JsonValue.Obj ?: return null
        val href = o.string("href")?.takeIf { it.isNotBlank() } ?: return null
        val vcard = o.string("vcard")?.takeIf { it.isNotBlank() } ?: return null
        return StoredContact(
            href = href,
            book = o.string("book").orEmpty(),
            etag = o.string("etag"),
            vcard = vcard,
            dirty = o.bool("dirty") ?: false,
            isNew = o.bool("new") ?: false,
            deleted = o.bool("deleted") ?: false,
            conflict = o.string("conflict"),
            // Absent in files written before this, which reads as not marked -
            // the same as what those phones could say.
            favorite = o.bool("favorite") ?: false,
        )
    }

    private fun readItem(v: JsonValue): Item? {
        val o = v as? JsonValue.Obj ?: return null
        val localId = o.string("local_id")?.takeIf { it.isNotBlank() } ?: return null
        // Absent in files written before #248, which reads as a row nobody
        // refused - the only thing those files could mean. The date is what
        // every screen tests for a refusal, so the other three are read only
        // when it is there: a file carrying a reason and no date is a row with
        // no refusal, not half of one.
        val rejectedAt = o.long("rejected_at")
        // A kind this version does not have is a row it could not show, let
        // alone sync. Dropped, rather than restored as something it is not.
        val kind = Kind.fromWire(o.string("kind") ?: return null) ?: return null
        return Item(
            localId = localId,
            remoteId = remoteId(o),
            kind = kind,
            book = o.string("book").orEmpty(),
            contact = o.string("contact"),
            data = o.obj("data") ?: JsonValue.Obj(emptyMap()),
            updatedAt = o.long("updated_at") ?: 0,
            // Absent in files written before this was saved, which is right:
            // null means "no version known" and a row read again is the cost
            // of not knowing, never a wrong answer.
            etag = o.string("etag"),
            rejectedAt = rejectedAt,
            rejectedStatus = rejectedAt?.let { o.long("rejected_status")?.toInt() },
            rejectedReason = rejectedAt?.let { o.string("rejected_reason") },
            rejectedInput = rejectedAt?.let { o.obj("rejected_input") },
        )
    }

    /**
     * The name a row has on the server, out of a file that may predate the
     * name being text.
     *
     * Files written before #61 carry `server_id` as a number. They are still
     * read: a backup is a file somebody keeps, and the app that reads it is
     * whichever one they have installed when they need it, which may be a year
     * later. [JsonValue.Obj.text] takes the number as the digits it arrived
     * as, so an id restored from an old file matches the same id arriving from
     * the module today.
     */
    private fun remoteId(o: JsonValue.Obj): String? =
        (o.text("remote_id") ?: o.text("server_id"))?.takeIf { it.isNotEmpty() }

    private fun readOp(v: JsonValue): PendingOp? {
        val o = v as? JsonValue.Obj ?: return null
        val localId = o.string("local_id")?.takeIf { it.isNotBlank() } ?: return null
        val kind = Kind.fromWire(o.string("kind") ?: return null) ?: return null
        val input = o.obj("input") ?: JsonValue.Obj(emptyMap())
        // The ids are assigned by the store that queues them, so they are not
        // in the file: a queue restored onto a phone with a queue of its own
        // must not collide with it.
        return when (o.string("op")) {
            "create" -> PendingOp.Create(0, localId, kind, o.string("book").orEmpty(), o.string("contact"), input)
            "update" -> PendingOp.Update(0, localId, kind, input)
            "delete" -> PendingOp.Delete(0, localId, kind, remoteId(o) ?: return null, o.string("book").orEmpty())
            "dismiss" -> PendingOp.Dismiss(0, localId, kind)
            else -> null
        }
    }

    // --- Restoring -----------------------------------------------------------

    /** [ontoThisPhone]'s answer: the file as it should be written, and how
     *  many people in it had to be moved to get there. */
    data class Rehomed(val content: Content, val people: Int)

    /**
     * Moves whatever belongs to a book this phone does not have into the
     * phone's own book (#130).
     *
     * A backup carries the book each row was filed under, which is right for
     * putting a phone back as it was and wrong for every other restore: a file
     * written while paired to one account, restored onto a phone paired to
     * another, used to go in under the old account's book - a book that is in
     * no picker and that no screen reads. Everything was written, the counts
     * said so, and not one of those people could be looked at. Measured: a
     * card and two rows in, `contactList`, `peopleEverywhere`, `visibleBooks`
     * and the orphan review all empty, and only the daily notification still
     * talking about them.
     *
     * The phone's own book is the honest destination. It is always in
     * [Ocrm.books], nothing in it is ever sent anywhere, and `Move it to the
     * account` already exists for somebody who wants these people uploaded -
     * which is a decision worth taking on purpose rather than by picking a
     * file. Restoring straight into the current account's book would push
     * another address book's people to a server on the strength of a file
     * picker.
     *
     * The sync bookkeeping goes with the book: an etag and a server id from
     * somebody else's account mean nothing here, and leaving them on would
     * have the first sync ask about paths that are not ours. Queued uploads
     * for those rows are dropped for the same reason - they were addressed to
     * a server this phone is not talking to.
     */
    fun ontoThisPhone(content: Content, books: Set<String>): Rehomed {
        if (content.contacts.all { it.book in books } && content.items.all { it.book in books }) {
            return Rehomed(content, 0)
        }
        val moved = mutableSetOf<String>()
        val contacts = content.contacts.map { c ->
            if (c.book in books) c else {
                val uid = runCatching { VCard.parse(c.vcard).uid }.getOrNull()
                moved += c.href
                c.copy(
                    // Keyed the way every local card is: book + uid + ".vcf".
                    // Without a readable uid the href is left alone, because a
                    // made-up key is worse than an ugly one.
                    href = uid?.let { LocalBook.ID + it + ".vcf" } ?: c.href,
                    book = LocalBook.ID,
                    etag = null,
                    dirty = true,
                    isNew = true,
                    conflict = null,
                )
            }
        }
        val rows = content.items.map { i ->
            if (i.book in books) i else i.copy(book = LocalBook.ID, remoteId = null, etag = null)
        }
        val rehomedRows = content.items.filter { it.book !in books }.map { it.localId }.toSet()
        return Rehomed(
            content.copy(
                contacts = contacts,
                items = rows,
                pending = content.pending.filterNot { it.localId in rehomedRows },
            ),
            moved.size,
        )
    }

    /** The UID on a card, or null for one this build cannot read. */
    private fun uidOf(c: StoredContact): String? = runCatching { VCard.parse(c.vcard).uid }.getOrNull()

    /**
     * The one card for somebody the file holds more than once under what is
     * now a single href (#256).
     *
     * Restoring rehomes anything filed under a book this phone does not have
     * into the phone's own book ([ontoThisPhone], #130), and two cards for one
     * person - which is the shape a book moved into an account leaves behind
     * (#160, #254) - come out of that with the same href. Written one after the
     * other they were one row, the last one, and whatever only the other said
     * was gone without a word. Measured on a device: a person whose account
     * card carried her number, address, website and nickname and whose local
     * card was a stub came back as the stub.
     *
     * So the copies are folded instead. The fullest one is the base, because
     * it is the one whose single-valued fields are least likely to be the
     * emptier answer, and the rest are added onto it - only ever added, like
     * [Import.apply]: nothing a copy says is replaced by what another says.
     */
    fun mergeCards(copies: List<StoredContact>): StoredContact {
        copies.singleOrNull()?.let { return it }
        require(copies.isNotEmpty()) { "merge of nobody" }
        val parsed = copies.mapNotNull { c -> runCatching { c to VCard.parse(c.vcard) }.getOrNull() }
        // A card that will not parse cannot be folded into or out of. Rather
        // than lose it, the first copy is kept whole: a restore that writes an
        // unreadable card back is recoverable, one that drops it is not.
        if (parsed.isEmpty()) return copies.first()
        // The row the fold is written back as. The card itself is folded by
        // [Cards.fold], which is shared with the importer and the reads that
        // answer questions about a person (#258, #260) - one fold, so that
        // "only ever add" is decided in one place.
        val fullest = Cards.fullest(parsed.map { it.second })
        val base = parsed.first { it.second === fullest }
        return base.first.copy(
            vcard = Cards.fold(parsed.map { it.second }).write(),
            // Marked on either copy is marked: the mark is somebody's answer
            // about a person, not about a row (#212).
            favorite = copies.any { it.favorite },
            // The merged card matches neither copy on the server, so it is the
            // phone's own version until something syncs it.
            etag = null,
            dirty = true,
            conflict = null,
        )
    }
    /**
     * What to write, given what is already here.
     *
     * One rule above all the others: **a restore can only put things back,
     * never take things away.** A file from last month restored onto a phone
     * used since cannot wipe the weeks in between - a backup that can destroy
     * data is worse than no backup at all, because it is used in the moment
     * somebody is already panicking.
     */
    fun plan(content: Content, here: List<StoredContact>, items: List<Item>, queued: List<PendingOp> = emptyList()): Plan {
        val hrefs = here.map { it.href }.toSet()
        val mine = items.associateBy { it.localId }

        // A card the phone had deleted is kept as a tombstone, because that
        // tombstone is the only record that anybody asked for the deletion -
        // and restoring one is asking for it again, on a phone that may never
        // have been told. Measured: a backup with one, restored onto a phone
        // with nothing on it, and the next sync deleted the card from a server
        // that still had it (#104).
        //
        // So a tombstone is not put back. Nothing is lost either way: if the
        // server still has the card the next pull brings it, and if it does not
        // there was nothing to put back. The same rule as the one below for a
        // queued delete, which this was the hole in.
        val restorable = content.contacts.filterNot { it.deleted }

        // Cards are matched on href, and one already here is left alone: the
        // address book is the live copy and syncs on its own, so the backup's
        // idea of somebody's phone number is older by definition.
        //
        // Already here means by UID too, which is how the rest of the app
        // decides whether somebody is here, because the href is not stable:
        // moving the phone's own book into an account changes every one of
        // them. A backup taken before that move used to come back as a second
        // card for each person under the old href: shown only when the book
        // picker is switched to this phone, with none of their rows, while
        // `localCounts` went back to offering to move a book whose one card is
        // somebody already in the account - and deleting that person from the
        // account left the second card behind, in the list, with nothing of
        // theirs left (#160).
        val hereUids = here.mapNotNull { uidOf(it) }.toSet()
        val (arriving, keptCards) = restorable.partition { it.href !in hrefs && uidOf(it) !in hereUids }

        // Two cards that are now one href are one row, and writing them one
        // after the other made that row the last of them - with whatever only
        // the other said thrown away (#256). They are folded instead.
        //
        // Grouped by href rather than by uid, which is the narrower rule and
        // the right one: cards with different hrefs are rows this phone can
        // hold side by side, exactly as the phone the backup came from held
        // them, and collapsing those would be the restore deleting a row -
        // the one thing `restore_confirm_body` promises it never does.
        val newCards = arriving.groupBy { it.href }.values.map(::mergeCards)

        // Rows are matched on local_id, and the newer version wins, so
        // restoring the same file twice changes nothing the second time.
        //
        // And on what the server calls the row, which is the match that was
        // missing (#296). `local_id` is this phone's own name for a row, and a
        // row read back from a server is given a fresh one - `existing?.localId
        // ?: newLocalId()` - so on a phone that has synced, which is every
        // phone a backup is restored onto, the file's name for a row the server
        // sent is a name this database has never held. Each of them read as
        // missing here, and `upsertItem` writes with `INSERT OR REPLACE`
        // against `UNIQUE INDEX item_remote ON item(kind, remote_id)`, so the
        // row that was here was deleted and the file's older version took its
        // place - without the comparison below ever running. Measured on a
        // device: a row saying `LO QUE ESCRIBI HOY` replaced by the file's
        // `Incoming call` from before it, counted as added, under a dialog
        // promising that a backup from before today cannot undo what was
        // written since.
        //
        // Matched on the pair, because that is what the index is unique on: the
        // same numeric id under a different kind is a different row.
        val byRemote = items.filter { it.remoteId != null }.associateBy { it.kind to it.remoteId }
        fun here(row: Item): Item? = mine[row.localId] ?: byRemote[row.kind to row.remoteId]
        val (write, keep) = content.items.partition { row ->
            val existing = here(row)
            existing == null || row.updatedAt > existing.updatedAt
        }
            // Written under the name this phone already gave it, so the row is
            // updated rather than deleted and replaced. `INSERT OR REPLACE`
            // takes the etag and anything marked about a refusal with it, and
            // leaves a queued upload pointing at a `local_id` that is gone.
            .let { (w, k) -> w.map { row -> here(row)?.localId?.let { row.copy(localId = it) } ?: row } to k }

        // Only what will be in the database can be uploaded, and a delete is
        // never queued again: the row it would delete may be alive on this
        // phone, and a restore that deletes from the server is the one thing
        // this feature must not do.
        //
        // The other two rules are about not sending the same thing twice, and
        // both were found by restoring the same file twice on a device: an
        // upload queued again is an upload the server carries out again, and
        // for a create that means a second copy of the row.
        val present = mine.keys + write.map { it.localId }
        val already = queued.map { it.localId to it::class }.toSet()
        val uploaded = (mine.values + write).filter { it.remoteId != null }.map { it.localId }.toSet()
        // An upload follows its row to the name the row has here, and an
        // edit older than the row kept here is left out: sent, it would put the
        // older text on the server and the next sync would bring it back.
        val hereFor = content.items.mapNotNull { row -> here(row)?.let { row.localId to it } }.toMap()
        val outdated = content.items.filter { row -> hereFor[row.localId]?.let { it.updatedAt > row.updatedAt } == true }
            .map { it.localId }.toSet()
        val queue = content.pending.filterNot { it is PendingOp.Update && it.localId in outdated }.map { op ->
            val id = hereFor[op.localId]?.localId ?: op.localId
            when (op) {
                is PendingOp.Create -> op.copy(localId = id)
                is PendingOp.Update -> op.copy(localId = id)
                is PendingOp.Delete -> op.copy(localId = id)
                is PendingOp.Dismiss -> op.copy(localId = id)
            }
        }.filter {
            it.localId in present &&
                it !is PendingOp.Delete &&
                (it.localId to it::class) !in already &&
                !(it is PendingOp.Create && it.localId in uploaded)
        }

        // Somebody already here whom the file has marked. Matched the same two
        // ways cards are - href, then UID, because an href changes when a book
        // is moved into an account - and never the other way round: a file
        // that does not mark them leaves this phone's answer alone.
        val fileFavorites = restorable.filter { it.favorite }
        val favoriteHrefs = fileFavorites.map { it.href }.toSet()
        val favoriteUids = fileFavorites.mapNotNull(::uidOf).toSet()
        val markFavorite = here
            .filterNot { it.favorite }
            .filter { it.href in favoriteHrefs || uidOf(it) in favoriteUids }
            .map { it.href }

        // Counted, not dropped: an entry whose person is on no card is what
        // the orphans screen is for, and a silent loss is how an export stops
        // being believed.
        //
        // Who is gone is asked of [Orphans], not decided here a second time
        // (#282). Counting it here meant three different answers from the same
        // app about the same rows. Measured on a device: a person deleted on
        // this phone, a backup from before that restored, and the dialog said
        // "Added 0 people and 2 entries" while the home screen said "2 things
        // belong to somebody who is gone" - because `here` is every card
        // including tombstones, so the tombstone counted as somebody and the
        // rows it owns counted as nobody's problem. The other two: a phone
        // with nothing alive in it got told about rows its orphan screen
        // refuses to list, and a relationship whose far end is gone was never
        // counted at all.
        //
        // A count that disagrees with the list it is a door to is worse than
        // either of them being wrong alone - the rule #112 drew for notes,
        // #180 for people and #186 for tasks.
        val alive = (here.filterNot { it.deleted } + newCards).mapNotNull(::uidOf).toSet()
        val orphans = write.count { Orphans.isOrphan(it, alive, alive) }

        return Plan(
            contacts = newCards,
            items = write,
            pending = queue,
            contactsKept = keptCards.size,
            itemsKept = keep.size,
            // Not added: put back over a row that was here in an older
            // version. Saying "added" of those is the confusion #288 was, one
            // screen over - and here it is the sentence that asked for
            // permission that it contradicts (#296).
            itemsOverwritten = write.count { row -> mine[row.localId] != null },
            orphans = orphans,
            markFavorite = markFavorite,
            // People, not cards. A card with no readable uid is still somebody,
            // so it counts as one of its own rather than as nobody.
            people = newCards.count { uidOf(it) == null } + newCards.mapNotNull(::uidOf).distinct().size,
        )
    }
}
