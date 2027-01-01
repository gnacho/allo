package club.cloudless.allo.data

import club.cloudless.allo.core.Names
import club.cloudless.allo.core.Phones
import club.cloudless.allo.core.Backup
import club.cloudless.allo.core.Calls
import club.cloudless.allo.core.CardPhoto
import club.cloudless.allo.core.Cards
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.CodeResult
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.ContactSync
import club.cloudless.allo.core.Contacts
import club.cloudless.allo.core.Crm
import club.cloudless.allo.core.Duplicates
import club.cloudless.allo.core.Inputs
import club.cloudless.allo.core.without
import club.cloudless.allo.core.Export
import club.cloudless.allo.core.FileBase
import club.cloudless.allo.core.FileSync
import club.cloudless.allo.core.Groups
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Import
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Json
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LifeEvents
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Notify
import club.cloudless.allo.core.PendingOp
import club.cloudless.allo.core.OfflineException
import club.cloudless.allo.core.Orphans
import club.cloudless.allo.core.Participants
import club.cloudless.allo.core.PrmSync
import club.cloudless.allo.core.Relationships
import club.cloudless.allo.core.ServerException
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.Transport
import club.cloudless.allo.core.TransportMove
import club.cloudless.allo.core.Transports
import club.cloudless.allo.core.UnreadableException
import club.cloudless.allo.core.Cadence
import club.cloudless.allo.core.VCard
import club.cloudless.allo.core.Zone
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.ExperimentalTime
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** Where the connection secret lives: the Android Keystore on a phone. */
interface SecretStore {
    fun load(): String?
    fun save(value: String)
    fun clear()
}

data class SyncState(
    val running: Boolean = false,
    val lastSyncAt: Long? = null,
    val pending: Long = 0,
    val offline: Boolean = false,
    /**
     * How the account's rows are stored on the server, once a sync has worked
     * it out. Null while nothing has been synced, or in a local book.
     *
     * This used to be `crmAvailable: Boolean?`, and three screens read it to
     * decide whether to show anything at all: without the module there were no
     * tabs on a contact, no reminders, no pets and no journal. A server that
     * does not have an optional module is not a reason to take somebody's
     * notebook away from them, and since #61 it is not even a reason to stop
     * syncing. It is now shown, in one place, as what it is: where the rows
     * are kept.
     */
    val transport: Transport? = null,
    val conflicts: Int = 0,
    val error: String? = null,
    /**
     * The books the server does not have, named rather than counted.
     *
     * One screen says a book is missing, and with more than one paired it used
     * to say "that address book" about one it could not name. By the time this
     * is known the app knows exactly which path answered 404, so it says so
     * (#262).
     */
    val missingBooks: List<String> = emptyList(),
    /**
     * The books that answered without listing what they hold, so the phone
     * kept its cards rather than believing them (#93).
     *
     * Named for the same reason as [missingBooks], and said at all because the
     * alternative was saying the phone was offline - during a run in which the
     * server had just accepted a card (#266).
     */
    val doubtedBooks: List<String> = emptyList(),
    /**
     * The books whose notes and tasks did not all get through, while the
     * server was answering: a folder listing that could not be believed, a
     * folder that could not be made, a folder gone mid-run, a file held back.
     *
     * [doubtedBooks] is the same thing one transport over - that one is about
     * the cards. Both are named for the reason [missingBooks] is, and both
     * exist because the alternative was calling the phone offline and stopping
     * the run, which cost every book after this one (#268).
     */
    val unfinishedBooks: List<String> = emptyList(),
)

/**
 * The app's single entry point: local reads and writes for the screens, the
 * connection, and sync. Screens never wait on the network; they read the
 * database and observe [version], which moves after every local write and
 * every sync that changed something.
 */
@OptIn(ExperimentalUuidApi::class, ExperimentalTime::class)
class Ocrm(
    db: OcrmDatabase,
    private val secrets: SecretStore,
    private val httpClient: HttpClient,
    private val allowHttp: Boolean = false,
) {
    val store = SqlStore(db)
    private val q = db.ocrmQueries
    private fun now() = Clock.System.now().epochSeconds
    private fun newId() = Uuid.random().toString()

    /**
     * The phone's time zone, asked again for every instant.
     *
     * Read here and nowhere else: the core takes it as a [Zone] so that its
     * tests can state a zone instead of inheriting the one the build machine
     * happens to be in, and so that it keeps compiling with the standard
     * library alone. `currentSystemDefault()` is not cached because somebody
     * can fly, and because a cached offset is wrong for an hour twice a year.
     */
    private val zone = Zone { s -> TimeZone.currentSystemDefault().offsetAt(Instant.fromEpochSeconds(s)).totalSeconds }

    private val client = Http.client(httpClient)

    val crm = Crm(store, ::newId, ::now, zone)
    val contacts = Contacts(store, ::newId)

    private val _connection = MutableStateFlow(secrets.load()?.let { (ConnectionCode.decode(it, allowHttp = true) as? CodeResult.Ok)?.connection })
    val connection: StateFlow<Connection?> = _connection.asStateFlow()

    private val _sync = MutableStateFlow(
        SyncState(
            pending = store.waitingToSendCount(),
            lastSyncAt = _connection.value?.books?.mapNotNull { store.lastSync(it) }?.maxOrNull(),
        ),
    )
    val sync: StateFlow<SyncState> = _sync.asStateFlow()

    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()
    private fun changed() { _version.update { it + 1 }; _sync.update { it.copy(pending = store.waitingToSendCount()) } }

    /**
     * The book the screens read and write.
     *
     * With no account that is this phone's own book, not an empty string: the
     * app is a personal CRM that can be connected to OpenCloud, so there is
     * always somewhere for a contact or a note to go. An account's first book
     * takes over once one is connected, because that is what somebody who just
     * paired a phone expects to see.
     *
     * What somebody last had open outranks both, because it is the only one of
     * the three they actually asked for. Before this it was worked out afresh
     * on every launch, so a choice lasted as long as the process - and so did
     * the one #111 makes on somebody's behalf, keeping them on their own book
     * after pairing. Measured on a device: "This phone · Marta Offline" right
     * after pairing, "/carddav/u/work/" with Marta nowhere on screen after a
     * force-stop, the rows untouched in the table throughout. Issue #119.
     *
     * Checked against [books] because a remembered book can stop existing: the
     * account was disconnected, the pairing code named different books. Then
     * the rule below takes over, rather than the app opening onto a book
     * nothing can be read from.
     */
    private val _book = MutableStateFlow(
        store.lastOpenedBook()?.takeIf { it in books() }
            ?: _connection.value?.books?.firstOrNull()
            ?: LocalBook.ID,
    )
    val book: StateFlow<String> = _book.asStateFlow()

    init {
        // The cards written before the search box had a column of its own
        // (#190). On the first run after the update this parses each one; on
        // every run after it, the query comes back empty.
        store.fillSearchText()
    }

    /**
     * Opens a book and remembers that it was chosen.
     *
     * Written down on choosing rather than on rendering: a book gets shown
     * without anybody having asked for it - at startup, after connecting,
     * after disconnecting - and those are the cases where the last real choice
     * is what should win.
     */
    fun selectBook(b: String) {
        openAndRemember(b)
        changed()
    }

    /**
     * Opens [b] and writes down that this is where the app should come back to.
     *
     * Used by every path that settles on a book, not only by the picker: the
     * ones that pick on somebody's behalf - starting without an account,
     * connecting one, disconnecting it, moving a book into an account - are
     * decisions too, and leaving them unwritten would make the app reopen
     * somewhere nobody asked for the first time it is closed.
     */
    private fun openAndRemember(b: String) {
        _book.value = b
        store.markOpened(b)
    }

    /** Every book the app can show: the phone's own, then the account's. */
    fun books(): List<String> = listOf(LocalBook.ID) + (_connection.value?.books ?: emptyList())

    /**
     * Every book this phone holds anything in: every one the pairing names and
     * every one there is anything filed under, the open one first.
     *
     * This is the question a read should ask. It was written for the importer
     * (#218) and named after it; it is asked by everything that promises to
     * look everywhere (#219), because a book with rows in it is a book
     * somebody's card and somebody's notes are in, whatever the pairing says.
     *
     * The open book first so that somebody who is in two books is completed
     * where the app already is, rather than in a book nobody is looking at.
     *
     * Not [books], which is what the database and the pairing agree on. A book
     * this phone has rows in and the pairing no longer names is still a book
     * somebody's card is in, and treating it as absent means copying them in
     * again under a second uid (#218).
     */
    internal fun everyBookHere(): List<String> =
        (books() + q.booksWithRows().executeAsList()).distinct().sortedByDescending { it == _book.value }

    /**
     * The books a screen should offer a choice between, which is [books]
     * without the phone's own when nobody would gain anything by reading it.
     */
    fun visibleBooks(): List<String> =
        LocalBook.listed(books(), _book.value, localCounts().let { (c, i) -> c > 0 || i > 0 })

    /**
     * Whether the app opens on itself rather than on the pairing screen.
     *
     * True once somebody has either connected an account or chosen to use the
     * app on its own - and it stays true after disconnecting, because by then
     * they have a notebook here and being sent back to a QR scanner to reach
     * it would be absurd.
     */
    private val _standalone = MutableStateFlow(store.hasBook(LocalBook.ID))
    val standalone: StateFlow<Boolean> = _standalone.asStateFlow()

    /** Starts using the app with no account. Nothing is contacted. */
    fun useWithoutAccount() {
        store.openBook(LocalBook.ID)
        openAndRemember(LocalBook.ID)
        _standalone.value = true
        changed()
    }

    // --- Connection ----------------------------------------------------------

    sealed interface ConnectResult {
        data object Ok : ConnectResult
        data class BadCode(val reason: CodeResult.Reason) : ConnectResult
        data object Unauthorized : ConnectResult
        data object Unreachable : ConnectResult
        data object NoBooks : ConnectResult
    }

    /** Checks the code against the server before keeping anything. */
    suspend fun connect(code: String): ConnectResult {
        val c = when (val r = ConnectionCode.decode(code, allowHttp)) {
            is CodeResult.Invalid -> return ConnectResult.BadCode(r.reason)
            is CodeResult.Ok -> r.connection
        }
        val first = c.books.firstOrNull() ?: return ConnectResult.NoBooks
        try {
            KtorDavRemote(Http(client, c)).check(first)
        } catch (e: ServerException) {
            return if (e.status == 401 || e.status == 403) ConnectResult.Unauthorized else ConnectResult.Unreachable
        } catch (e: OfflineException) {
            return ConnectResult.Unreachable
        }
        secrets.save(ConnectionCode.encode(c))
        _connection.value = c
        // Somebody who has been writing without an account keeps looking at
        // what they wrote. Every screen is book-scoped, so moving them to the
        // account's book the moment a code is accepted empties the app in
        // front of them: no contacts, no timeline, and an empty state telling
        // them to wait for the first sync - of rows that are all still here,
        // in the other book, with nothing pointing at it (#111).
        //
        // [disconnect] already states the rule from the other side: the
        // phone's own book was written here, by somebody who may never have
        // had an account, and signing out keeps them looking at it. Signing
        // in has no better claim to take it away. The books are one tap apart
        // in the picker, and `Move it to the account` on the settings screen
        // is the deliberate way to merge the two.
        openAndRemember(if (localCounts().let { (contacts, items) -> contacts > 0L || items > 0L }) LocalBook.ID else first)
        changed()
        return ConnectResult.Ok
    }

    /**
     * How many changes disconnecting will actually lose (#168).
     *
     * Not [SyncState.pending]: most of what is queued is a row the server never
     * accepted, and since #168 those are kept rather than deleted. What is left
     * is a change to a row the server already has - the row goes with the
     * account because it is a copy of something there, and the change goes with
     * it. The dialog says what will be lost, so it has to count that and not
     * the queue.
     */
    fun unsentLostOnDisconnect(): Long = store.unsentLostOnDisconnect()
    /**
     * Forgets the token and wipes the copy of what the account holds. Unsent
     * changes to it are lost, which the settings screen says before asking.
     *
     * What is **not** wiped is this phone's own book: those rows were written
     * here, by somebody who may never have had an account at all, so deleting
     * them because a different thing was signed out of would be deleting the
     * user's own notebook. The app falls back to that book, which is also where
     * it starts when there has never been an account.
     */
    fun disconnect() {
        secrets.clear()
        // Before the wipe: a sync still waiting for an answer reads this to
        // know that the answer is nobody's any more.
        _connection.value = null
        store.wipe()
        store.openBook(LocalBook.ID)
        // What the server never had stayed behind, in the phone's own book
        // (#168): a person created here and not yet sent, a row still queued, a
        // row the server refused. `store.wipe` moves them before it deletes,
        // because they are not a copy of the account - they are what somebody
        // wrote while it could not be reached, and this is the last moment
        // anybody could have kept them.
        //
        // The names those rows hold, for people whose cards have just gone with
        // the account (#154). The same decision as after a whole sync and for
        // the same reason - the cards that are left are all of them - except
        // that here it is also the last chance anybody will get: no card was
        // deleted, so nothing else triggers this, and there is no account left
        // to sync with. Left alone, the references ride into the account on the
        // next pairing, if the phone's own book is ever moved into one, and the
        // book is then reported as holding state for somebody who is not there.
        mendRefs()
        openAndRemember(LocalBook.ID)
        _standalone.value = true
        _sync.value = SyncState()
        changed()
    }

    // --- Sync ----------------------------------------------------------------

    private val syncLock = Mutex()

    suspend fun syncNow(): SyncState = syncLock.withLock {
        val c = _connection.value ?: return _sync.value
        _sync.update { it.copy(running = true, error = null) }
        val http = Http(client, c) { _connection.value === c }
        val prm = KtorPrmRemote(http, c)
        val files = KtorFileRemote(http)
        val contactSync = ContactSync(KtorDavRemote(http), store)
        val prmSync = PrmSync(prm, store, ::newId, ::now)
        var offline = false
        var conflicts = 0
        var transport: Transport? = null
        var error: String? = null
        val missing = mutableListOf<String>()
        val doubted = mutableListOf<String>()
        val unfinished = mutableListOf<String>()
        for (b in c.books) {
            try {
                val cr = contactSync.sync(b)
                offline = offline || cr.offline
                conflicts += cr.conflicts
                if (cr.offline) break
                // An address book that is not on the server is not a server
                // error, it is a thing to go and look at: the book was deleted
                // in the web app, or the pairing code named one that never
                // existed. It used to arrive here as `server 404`, which says
                // nothing about what to do.
                //
                // And on to the next book, rather than out of the loop. With
                // the missing one named first, leaving meant the other books
                // were not asked a single question - not their cards, not the
                // module, not the files - so a book deleted in the web app
                // froze every other book's sync until somebody re-paired the
                // phone, and nothing said that was what it needed. Measured:
                // the same server and the same fault synced the healthy book
                // or not, depending only on the order the pairing code listed
                // them in (#262). No `setLastSync` and no transport probe for
                // this one: there is nothing there to have synced with.
                if (cr.missingBook) {
                    missing += b
                    continue
                }
                // An answer that could not be believed, which is #93 keeping
                // the cards. On to this book's notes and tasks all the same,
                // and on to the next book after that: the server is answering,
                // so neither of those is a question it cannot be asked. This
                // used to arrive as `offline` and stop the run where it stood
                // (#266). No `setLastSync` either - nothing here finished.
                if (cr.doubted) doubted += b
                val pr = when (val t = transportFor(b, prm, files, c.user)) {
                    Transport.MODULE -> prmSync.sync(b)
                    Transport.FILES -> FileSync(files, store, store.fileBase(b)!!, ::now).sync(b)
                    // Neither: the module is not there and no WebDAV root
                    // answered either. The rows stay on the phone, which is
                    // where they were written, and nothing is hidden from
                    // anybody - the next sync asks again.
                    null -> null
                }.also { transport = transport ?: Transport.of(store.transport(b)) }
                if (pr != null) {
                    offline = offline || pr.offline
                    // This book's rows did not all go up or all come down,
                    // while the server was answering: a folder listing that
                    // could not be believed and whose rows are kept (#93), a
                    // folder that could not be made, a folder gone between
                    // being listed and being read, a file held back.
                    //
                    // On to the next book, and no `setLastSync` for this one.
                    // This used to arrive as `offline` and stop the run where
                    // it stood: measured, two paired books with a note waiting
                    // in each and the first one's folder listing coming back
                    // with no folders at all - the run put that book's note up,
                    // got a 201 for it, and then asked the second book nothing
                    // at all, run after run, while the screen said the phone
                    // was offline (#268).
                    if (pr.unfinished) unfinished += b
                    // What was refused is not counted here any more. The count
                    // was in memory and the next run started it at zero, about
                    // rows that had been deleted - so a refusal that happened
                    // while nobody was looking left nothing behind. The rows
                    // stay marked instead, and the screen reads them from the
                    // database (#138).
                    if (pr.offline) break
                }
                if (b !in doubted && b !in unfinished) store.setLastSync(b, now())
            } catch (e: OfflineException) {
                offline = true
                break
            } catch (e: ServerException) {
                // 401: the token was revoked from the web app.
                error = if (e.status == 401) "unauthorized" else "server ${e.status}"
                break
            } catch (e: UnreadableException) {
                // A body that is not what was asked for: a proxy's error page, a
                // login page, HTML where JSON belongs. It is still a server
                // problem, and the app keeps working on what it already has -
                // before this it was an uncaught throw from a coroutine that
                // runs when the app opens, so the app died on every launch.
                error = "unreadable"
                break
            }
        }
        // Disconnected meanwhile: [disconnect] has already said how things are.
        if (_connection.value !== c) return _sync.value
        // Only after a sync that got all the way through every book. A
        // deletion that arrived in this one has landed, and - this is the part
        // that needs the whole run - every book's cards have been read, so
        // somebody named in one book and filed in another is not mistaken for
        // gone (#147).
        // A book the server does not have is still something to go and look at,
        // so it is an error on the screen - but only if nothing worse happened
        // first: a revoked token is the thing to say about a sync, not which
        // book was missing on the way there.
        if (missing.isNotEmpty() && error == null) error = "missing-book"
        // After the missing book, which is the more useful thing to say: one
        // can be gone from the server for good, the other is most often a
        // proxy having an opinion and is gone by the next run.
        //
        // An error rather than a quiet note, because the two things it buys are
        // the two things this needs: no `mendRefs` over a book whose cards were
        // not all read - a contact the listing did not name is not a contact
        // that is gone, which is #147 - and `lastSyncAt` left as it was, so no
        // screen says the phone is up to date with a book it was not told about.
        if (doubted.isNotEmpty() && error == null) error = "doubted-book"
        // And the same about a book's notes and tasks rather than its cards,
        // for the same two reasons: no `mendRefs` over a book that was not all
        // read, and no screen saying the phone is up to date with it (#268).
        if (unfinished.isNotEmpty() && error == null) error = "unfinished-book"
        if (!offline && error == null) mendRefs()
        _sync.update {
            it.copy(
                running = false, offline = offline, transport = transport, conflicts = conflicts,
                error = error, pending = store.waitingToSendCount(),
                lastSyncAt = if (!offline && error == null) now() else it.lastSyncAt,
                missingBooks = missing.toList(),
                doubtedBooks = doubted.toList(),
                unfinishedBooks = unfinished.toList(),
            )
        }
        changed()
        return _sync.value
    }

    /**
     * Which transport this book uses, deciding and recording it the first time.
     *
     * The module is asked about only when there is no record and the book has
     * never synced - see [Transports.pick] for why a book keeps what it starts
     * with. So the usual sync asks nothing extra: one database read.
     *
     * Returns null when files were picked and no WebDAV root answered, in
     * which case nothing is recorded and the next sync tries again.
     */
    private suspend fun transportFor(book: String, prm: KtorPrmRemote, files: KtorFileRemote, user: String): Transport? {
        val saved = store.transport(book)
        val picked = Transports.pick(
            saved = saved,
            syncedBefore = store.lastSync(book) != null,
            // Only asked when the answer can still change anything.
            moduleAvailable = saved == null && store.lastSync(book) == null && prm.available(book),
        )
        if (saved != null) return picked
        if (picked == Transport.MODULE) {
            store.setTransport(book, picked.wire, null)
            return picked
        }
        val root = FileBase.candidates(user).firstNotNullOfOrNull { candidate ->
            try {
                files.list(candidate, children = false)
                candidate
            } catch (e: ServerException) {
                // 404 is this root not being one this server has; 401 and the
                // rest are not about the root at all and are left to the
                // caller, which knows what to do with them.
                if (e.status == 404 || e.status == 405) null else throw e
            } catch (e: UnreadableException) {
                // A login page where a multistatus belongs: not a root either.
                null
            }
        } ?: return null
        store.setTransport(book, picked.wire, FileBase.under(root))
        return picked
    }

    // --- Moving a book between transports (#89) ------------------------------

    /**
     * Move a book from one transport to the other, after the screen has warned
     * somebody and they asked. The decision and the writes are [TransportMove]'s;
     * this hands it the live remotes, the file root when one is needed, and the
     * conflicts a card edit can be carrying.
     *
     * The move itself is not a sync, so on success the "last synced" note is
     * cleared rather than left claiming the book is up to date with a place it
     * has never synced from. The screen triggers a normal sync right after,
     * which reads the destination and sets that note again.
     */
    suspend fun moveTransport(book: String): TransportMove.Result {
        if (_sync.value.running) return TransportMove.Result.Refused(TransportMove.Reason.SYNC_RUNNING)
        return syncLock.withLock {
            val c = _connection.value ?: return@withLock TransportMove.Result.Refused(TransportMove.Reason.OFFLINE)
            val source = Transport.of(store.transport(book))
                ?: return@withLock TransportMove.Result.Refused(TransportMove.Reason.DESTINATION_UNAVAILABLE)
            val destination = if (source == Transport.MODULE) Transport.FILES else Transport.MODULE
            val http = Http(client, c) { _connection.value === c }
            val prm = KtorPrmRemote(http, c)
            val files = KtorFileRemote(http)
            val base = if (destination == Transport.FILES) {
                FileBase.candidates(c.user).firstNotNullOfOrNull { candidate ->
                    try {
                        files.list(candidate, children = false)
                        candidate
                    } catch (e: ServerException) {
                        if (e.status == 404 || e.status == 405) null else throw e
                    } catch (e: UnreadableException) {
                        null
                    }
                }?.let { FileBase.under(it) }
                    ?: return@withLock TransportMove.Result.Refused(TransportMove.Reason.DESTINATION_UNAVAILABLE)
            } else null
            val result = TransportMove.move(
                store, prm, files, base, book, destination,
                conflicts = conflictedCards().isNotEmpty(),
            )
            if (result is TransportMove.Result.Moved) {
                store.setLastSync(book, null)
                _sync.update { it.copy(lastSyncAt = null) }
            }
            changed()
            result
        }
    }

    /** Where this book's rows are kept, or null before its first sync. */
    fun transportOf(book: String): Transport? = Transport.of(store.transport(book))

    // --- Reads for the screens ----------------------------------------------

    /** @param book which address book this card is in, because a screen that
     *    reaches across books has to be able to say where it is filing (#121). */
    data class ContactRow(val href: String, val uid: String, val name: String, val favorite: Boolean, val card: VCard, val conflict: Boolean, val book: String)

    private fun club.cloudless.allo.db.Contact.row() = ContactRow(href, uid, name, favorite == 1L, VCard.parse(vcard), conflict != null, book)

    fun contactList(query: String = ""): List<ContactRow> = inBook(_book.value, query).map { it.row() }

    /**
     * The groups used in [book], for suggesting one on somebody's sheet
     * (#337).
     *
     * Asked by book rather than of the open one, and of that book only: a
     * group is a word written on the cards of one address book, and a work
     * account's `Clients` offered on a card in the phone's own book would be a
     * suggestion from somewhere the card is not.
     */
    fun groupsIn(book: String): List<String> =
        Groups.inBook(q.visibleContacts(book).executeAsList().map { VCard.parse(it.vcard) })

    /** Puts somebody in exactly [groups], and leaves the card alone when that
     *  is where they already are: an edit rewrites the card and sends it. */
    fun setGroups(href: String, groups: List<String>) {
        val c = contact(href) ?: return
        if (!Groups.differs(c.card, groups)) return
        editContact(href) { Groups.put(it, groups) }
    }

    /**
     * The cards holding an edit the server would not take, from every book.
     *
     * The same read `rejectedRows` is, and for the same reason (#138, #272):
     * the count of conflicts came out of the run's report, so one more sync
     * with nothing new in it said there were none while the edit was still
     * sitting there. Measured, with the card in a book that was not the open
     * one: no list had it, no icon was drawn anywhere, the count said zero, and
     * `contact.conflict` was holding the only copy of what somebody typed.
     *
     * Every book on purpose. Which book a card is in is not what makes a
     * conflict worth showing, and the screens that reach across books already
     * do it this way (#127, #192).
     */
    fun conflictedCards(): List<ContactRow> =
        // Mapped by hand into the table's own type so `row()` stays the one
        // place a card becomes a row: `conflict IS NOT NULL` tells SQLDelight
        // the column cannot be null here, so the query gets a type of its own
        // rather than `Contact`, and `row()` does not take it.
        q.contactsInConflict { href, book, etag, vcard, uid, name, sortKey, isGroup, dirty, isNew, deleted, conflict, favorite, lastViewedAt, searchText ->
            club.cloudless.allo.db.Contact(
                href, book, etag, vcard, uid, name, sortKey, isGroup, dirty, isNew, deleted,
                conflict, favorite, lastViewedAt, searchText,
            ).row()
        }.executeAsList()

    private fun inBook(book: String, query: String): List<club.cloudless.allo.db.Contact> =
        if (query.isBlank()) {
            q.visibleContacts(book).executeAsList()
        } else {
            // Escaped once and folded afterwards: folding does not touch the
            // backslashes, and escaping the folded form separately would let
            // the two disagree about what was typed.
            val like = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            q.searchContacts(book, like, Names.fold(like), Phones.digitsTyped(query)).executeAsList()
        }

    /**
     * The same search, across every book (#121).
     *
     * For the one screen where the person is handed in from outside instead of
     * chosen inside a book: text shared from another app is about whoever that
     * person was just reading about, and which address book that card happens
     * to live in is not something they are thinking about. Measured before
     * this existed: on a phone left on its own book after pairing, sharing a
     * link and typing the name of somebody in the account answered "Try
     * another part of the name", about somebody who was in the database.
     *
     * Everywhere else the scoping is right: a list of contacts is a list of
     * one address book, and this is not that.
     *
     * Deduplicated by UID like the export is, keeping the copy in the open
     * book when there is one, so filing stays where somebody already is when
     * that is possible at all.
     */
    fun contactListEverywhere(query: String = ""): List<ContactRow> {
        val open = _book.value
        return everyBookHere().flatMap { b -> inBook(b, query) }
            .map { it.row() }
            .sortedByDescending { it.book == open }
            .distinctBy { it.uid }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.uid }))
    }

    /**
     * Somebody matching [query] who is in one of the other books (#192).
     *
     * For the moment the open book has no answer and the screen is about to
     * say "try another part of the name" about a person the phone is holding -
     * which is the same thing #121 fixed for the screen that files shared
     * text, in the same words.
     *
     * Only the other books, and only when something was typed: with an empty
     * query this is the whole address book twice over, and the list with
     * nothing typed in it is the open book on purpose - that is what choosing
     * a book means.
     *
     * Whoever is in the open book too is already gone from this, because
     * [contactListEverywhere] keeps the open book's copy of a person and that
     * copy is filtered out here. Somebody in two books is found by the search
     * that just came back empty, so they cannot reach this at all.
     */
    fun contactsInOtherBooks(query: String): List<ContactRow> =
        if (query.isBlank()) emptyList()
        else contactListEverywhere(query).filter { it.book != _book.value }

    fun favorites() = q.favoriteContacts(_book.value).executeAsList().map { it.row() }
    fun recents() = q.recentContacts(_book.value).executeAsList().map { it.row() }

    /**
     * One row per person when the book is not the question: the copy in the
     * open book when there is one, and the order left alone.
     *
     * Not `distinctBy` after a sort, which is how [contactListEverywhere] does
     * it, because these lists are ordered by something other than the name -
     * recency, for one - and moving the open book's copies to the front to
     * deduplicate would quietly reorder them.
     */
    private fun List<ContactRow>.onePerPerson(): List<ContactRow> {
        val open = _book.value
        return groupBy { it.uid }.values.map { copies -> copies.firstOrNull { it.book == open } ?: copies.first() }
    }

    /** Recently viewed people from every book, for the share screen (#121) and
     *  the home screen (#127): who somebody looked at last is about the person,
     *  not about which address book they are filed in.
     *
     *  Every book there is anything filed under, which is what "every book" had
     *  been claiming while asking the pairing's list (#219). The last two of
     *  the twelve, and the two that needed deciding rather than fixing: the
     *  home screen is a door into the open book, so widening these changes what
     *  it is for. Decided to widen, because the sentence above is the argument -
     *  looking somebody up is about the person - and because by then the sheet,
     *  the search and the reminders could all reach a book the pairing stopped
     *  naming, so the only thing left hiding somebody was their own front
     *  page. */
    fun recentsEverywhere(): List<ContactRow> =
        everyBookHere().flatMap { b -> q.recentContacts(b).executeAsList() }.map { it.row() }.onePerPerson()

    /** Starred people from every book (#127), for the same reason: starring is
     *  something done to a person.
     *
     *  And the stronger half of #219's last decision: a favourite is somebody
     *  saying "this one matters", the one piece of this that is a choice rather
     *  than a record. Losing it because a server stopped listing the book the
     *  person is filed in loses the choice, not the filing - which is the
     *  argument #212 made about a favourite surviving a new phone. */
    fun favoritesEverywhere(): List<ContactRow> =
        everyBookHere().flatMap { b -> q.favoriteContacts(b).executeAsList() }.map { it.row() }.onePerPerson()

    /**
     * Opens the book the person being shown is in (#127).
     *
     * A card is read by href and so loads from any book, but everything around
     * it - the rows, the names the relationships point at - is the open book's.
     * Measured before this, phone on its own book and Ada in the account with
     * a note and a task on her: `contact(href)` returned her, `itemsOf(uid)`
     * returned nothing. The sheet opened empty.
     *
     * Here rather than in each caller because the sheet is reached from
     * everywhere - the home screen, what is coming, a search, a shared link, a
     * deep link out of a notification - and the ones that span books are
     * exactly the ones that would forget. The book travelling with the person
     * is the shape #121 settled on.
     */
    fun showBookOf(href: String) {
        contact(href)?.book?.let { if (it != _book.value) selectBook(it) }
    }
    fun contact(href: String) = q.contactByHref(href).executeAsOneOrNull()?.takeIf { it.deleted == 0L }?.row()
    fun storedContact(href: String): StoredContact? = store.contact(href)

    fun viewed(href: String) { q.markViewed(now(), href) }
    fun setFavorite(href: String, on: Boolean) { q.setFavorite(if (on) 1L else 0L, href); changed() }


    /**
     * Everything on a contact's sheet: the rows stored against it, plus the
     * relationships stored against somebody else that point at it, turned
     * round.
     *
     * A relationship is one row for two people and the change feed hands it
     * over as stored, so reading only the `contact` column shows it on one of
     * the two sheets and nowhere else. The server's own list endpoint unions
     * the same two halves ([Relationships.flip] is its `flip()`); the phone
     * has to do it here because it reads the feed, not that endpoint.
     *
     * The far half is read with a query over the book rather than one per
     * contact: there is no index on a field inside `data`, and a filter in
     * SQL would mean `json_extract`, which is not something to rely on across
     * the Android versions this runs on.
     */
    fun itemsOf(uid: String): List<Item> {
        // Filtered like every other read, not raw: a person's own rows cannot
        // be left over by the old rule - they are filed under somebody who is
        // right here, that is whose sheet this is - but a relationship can, by
        // the end it points at (#146), and this is the sheet that was showing
        // it as `Unnamed`.
        //
        // Which set the far end is judged against makes no difference here, and
        // it is worth saying so because no test can tell: `elsewhere` below
        // reads the same rows with the sets already right and puts back
        // anything this dropped by mistake. The sets are passed correctly all
        // the same, because a read that is right only because of what the next
        // line does is a read waiting for that line to move.
        val own = Orphans.owned(
            q.itemsOfContact(_book.value, uid).executeAsList().mapNotNull { it.toItem() },
            aliveUids(),
            aliveUidsEverywhere(),
        )
        // Relationships are read across every book this phone shows, not just
        // the open one: a relationship is about two people, and which book the
        // row happens to sit in is not something either of them chose. Filed
        // under somebody in the account and pointing at somebody in the
        // phone's own book, it used to appear on the first sheet and nowhere
        // else - so the sheet that could have fixed it said there was nothing
        // to fix (#133). The `own` half above stays one book's, because that
        // is where a person's own rows live.
        val relationships = itemsOfKindEverywhere(Kind.RELATIONSHIP)
        val far = relationships
            .filter { it.contact != uid && it.data.string("other") == uid }
            .map(Relationships::flip)
        val elsewhere = relationships.filter { it.contact == uid && own.none { o -> o.localId == it.localId } }
        // A life event belongs to the book, not to a sheet: who was there is a
        // list inside the row, and two people at the same wedding read the
        // same row with the same id, so an edit from either sheet is an edit
        // of the wedding. Hence no copy per participant here either.
        val wasThere = itemsOfKind(Kind.LIFE_EVENT).filter { LifeEvents.involves(it.data, uid) }
        // A journal entry that names somebody is part of what happened with
        // them, which is the whole point of mentioning them in it.
        val named = itemsOfKind(Kind.JOURNAL_ENTRY).filter { Journal.mentions(it.data, uid) }
        // An activity is one row for everyone who was there (#59): a guest's
        // sheet shows it too, once, with the owner and the other guests named.
        // The owner's own copy is already in `own`, so only rows filed under
        // somebody else are added here, the way the relationship's `elsewhere`
        // does.
        val shared = itemsOfKind(Kind.ACTIVITY).filter { it.contact != uid && Participants.involves(it.data, it.contact, uid) }
        return own + elsewhere + far + wasThere + named + shared
    }
    /**
     * Rows of one kind in the open book that still belong to somebody.
     *
     * Everything on screen comes through here, so an orphan cannot reach a
     * screen that would present it as a person's: the filter is in one place
     * rather than in each caller, the way the upcoming rule is.
     */
    fun itemsOfKind(kind: Kind) = Orphans.owned(
        q.itemsOfKind(_book.value, kind.wire).executeAsList().mapNotNull { it.toItem() },
        aliveUids(),
        aliveUidsEverywhere(),
    )

    fun allItems() = Kind.entries.flatMap(::itemsOfKind)

    /**
     * The same, across every book, for the screens that answer "what do I have
     * to do" (#127).
     *
     * [dueToday] already reads every book and says why: what is due does not
     * depend on what somebody was last looking at. The home screen and the
     * upcoming list answer that same question, and they read one book -
     * measured, a task due yesterday on somebody in the account with the phone
     * sitting on its own book: the notification announced it, both screens
     * showed nothing.
     *
     * The lists that stay one book's are the ones that are about an address
     * book rather than about the day: contacts, and the count that opens them.
     */
    fun itemsOfKindEverywhere(kind: Kind): List<Item> = aliveUidsEverywhere().let { alive ->
        Orphans.owned(
            everyBookHere().flatMap { b -> q.itemsOfKind(b, kind.wire).executeAsList() }.mapNotNull { it.toItem() },
            alive,
            alive,
        )
    }

    fun allItemsEverywhere(): List<Item> = Kind.entries.flatMap(::itemsOfKindEverywhere)

    private fun aliveUids(): Set<String> = q.contactUids(_book.value).executeAsList().toSet()

    /**
     * Whose cards are still here, in any book.
     *
     * Paired with the reads above on purpose: with one book's UIDs, a row in
     * one book about somebody in another counts as an orphan - hidden from
     * every screen and offered for deletion - when the person it belongs to is
     * right there in the next book along.
     */
    private fun aliveUidsEverywhere(): Set<String> =
        // Asked of every book there is, not of the pairing's list, and asked
        // that way first of the three questions widened in #219: a narrower
        // answer here does not hide a row, it declares its owner missing, and
        // a row whose owner is declared missing is a row offered for deletion.
        everyBookHere().flatMap { b -> q.contactUids(b).executeAsList() }.toSet()

    /**
     * Rows left pointing at a contact this phone no longer has.
     *
     * Deleting a contact from this app takes its rows along, so these come from
     * a deletion made somewhere else and brought in by sync. They are offered
     * rather than removed on sight: somebody typed them, and a card deleted by
     * mistake in another client should not quietly take the notes written
     * against it too.
     */
    fun orphans(): List<Item> = Orphans.of(
        q.itemsOfBook(_book.value).executeAsList().mapNotNull { it.toItem() },
        aliveUids(),
        aliveUidsEverywhere(),
    )

    /** The same, across every book (#127), so the home screen's review offers
     *  the rows that are genuinely left over rather than the ones that belong
     *  to somebody in a book that is not open.
     *
     *  Every book there is anything filed under, and last of the three widened
     *  in #219 because this is the one with teeth: [removeOrphans] deletes what
     *  this lists, so a row that was merely invisible becomes a row somebody is
     *  invited to delete. It is safe in this order and only in this order -
     *  [aliveUidsEverywhere] was widened first, so a row filed under a dropped
     *  book alongside the person it belongs to has an owner here and is not
     *  offered. What is offered is a row whose person is in no book at all,
     *  which is what the notice says it is offering, and which used to sit
     *  there unreachable: not on any screen, not tidied by the tap that claims
     *  to tidy everything, and still copied into every backup. */
    fun orphansEverywhere(): List<Item> = aliveUidsEverywhere().let { alive ->
        Orphans.of(
            everyBookHere().flatMap { b -> q.itemsOfBook(b).executeAsList() }.mapNotNull { it.toItem() },
            alive,
            alive,
        )
    }

    /**
     * Everything the phone holds, for writing it out as a file.
     *
     * Every book, not the one on screen, for the reason [backup] gives about
     * itself: a phone with an account also keeps its own book, and a file
     * called "Export everything" that holds one of them is one somebody only
     * finds out was half a file when they come to read it. Nothing in it says
     * a book was left out either - the counts under `Contents` add up, to the
     * wrong total. Issue #116.
     *
     * Deliberately not [allItems], which hides orphans because the screens
     * that use it are about people who are here. An export is the one place
     * where a row pointing at a card this phone no longer has still has to
     * appear: somebody typed it, and a file that quietly leaves it out is
     * worse than no file, because it will be trusted.
     *
     * People are deduplicated by UID: the same person can be in two books -
     * a card adopted into an account, a card shared into one - and listing
     * them twice would make the export look wrong in the direction that gets
     * it mistrusted. Their rows still gather under them, from both books,
     * because [Export.markdown] groups by UID as well.
     */
    fun everything(): Pair<List<Export.Person>, List<Item>> {
        // Asked of the database, not of the pairing, for the reason `backup`
        // is (#140, #166): `books()` is the books this pairing names, and a row
        // outlives that list - a share pulled, a book removed on the server, a
        // code pasted by hand with one book fewer. Measured before the fix: a
        // contact and a note under a dropped book stayed in SQLite, came out of
        // a JSON backup, and were in no readable file at all. Since #164 that
        // file is the archive, so it cannot be the one list that forgets them.
        //
        // The queries still filter: `visibleContacts` leaves out tombstones and
        // groups, which a readable document should not carry even though a
        // backup must.
        val every = q.booksWithRows().executeAsList()
        // Grouped rather than `distinctBy`: the same person in two books is one
        // person in the document, but their cards are two cards, and keeping
        // the first one dropped every field only the other one had - measured
        // on a device as a person with nine fields exported with one (#238).
        val people = every.flatMap { b -> q.visibleContacts(b).executeAsList() }
            .map { row ->
                val card = runCatching { VCard.parse(row.vcard) }.getOrNull()
                Export.Person(
                    uid = row.uid,
                    name = row.name,
                    phones = card?.phones.orEmpty(),
                    emails = card?.emails.orEmpty(),
                    organization = card?.organization,
                    note = card?.note,
                    birthday = card?.birthday,
                    cadence = card?.let(Cadence::of),
                    addresses = card?.addresses.orEmpty(),
                    websites = card?.websites.orEmpty(),
                    nickname = card?.nickname,
                    groups = card?.let(Groups::of).orEmpty(),
                )
            }
            .groupBy { it.uid }
            .map { (_, copies) -> Export.merge(copies) }
        val items = every.flatMap { b -> q.itemsOfBook(b).executeAsList().mapNotNull { it.toItem() } }
        return people to items
    }

    /**
     * Everything the phone holds, for the file that can put it back.
     *
     * Every book there is anything filed under - not the one on screen, and
     * not only the ones this pairing names. A backup of whichever book
     * happened to be open is a backup somebody only finds out was half a
     * backup when they need it, and the same was true one level up: the
     * pairing's list is not every book either (#140).
     *
     * Tombstones and dirty cards included, verbatim. A card deleted here and
     * not yet deleted on the server is part of what this phone was, and
     * dropping it would make the restore bring the person back.
     */
    fun backup(settings: Backup.Settings = Backup.Settings.NONE): Backup.Content {
        // Asked of the database, not of the pairing (#140). `books()` is the
        // books this pairing names, and a row can outlive that list: re-pairing
        // with a code whose books differ, an address book renamed or removed,
        // or the server filing a row under a path that differs by a trailing
        // slash. Measured: one contact and one note in a book dropped from the
        // pairing left `books()` without it, nothing on any screen, the rows
        // still in SQLite, and `backup items = 0`. Somebody moving to a new
        // phone would have found out afterwards.
        //
        // `restore` already knows what to do with the other half: rows under a
        // book this phone does not have go into its own book.
        //
        // Only the database. Adding `books()` to this list was measured to
        // change nothing - a paired book with nothing filed under it
        // contributes nothing to a backup - and the union already answers each
        // book once, so there is nothing to deduplicate either.
        val every = q.booksWithRows().executeAsList()
        return Backup.Content(
            exportedAt = nowSeconds(),
            contacts = every.flatMap { store.contacts(it) },
            items = every.flatMap { b -> q.itemsOfBook(b).executeAsList().mapNotNull { it.toItem() } },
            pending = store.pendingOps(),
            // Handed in rather than read here: the switches belong to the
            // phone, not to the database, and this layer has no platform to
            // ask (#232).
            settings = settings,
        )
    }

    /**
     * Puts a backup back, and says what it did.
     *
     * The rules are [Backup.plan]'s; this only writes what it decided, in one
     * transaction, so a restore interrupted halfway does not leave the rows of
     * one person without the person. Queued uploads are given ids from this
     * phone's own sequence rather than the ones in the file, which belonged to
     * a queue that no longer exists.
     */
    fun restore(content: Backup.Content): Backup.Plan {
        // Anything filed under a book this phone does not have goes into the
        // phone's own book first, so that what the counts below promise can
        // actually be looked at (#130). Done before the plan rather than after
        // the write, so that somebody already here under their own name is
        // matched and kept instead of arriving a second time.
        // Which books this phone has, asked of the database as well as of the
        // pairing (#172). The third time this difference has cost something:
        // #140 for the backup, #166 for the readable file, and here on the way
        // back in. `books()` alone meant that somebody filed under a book the
        // pairing stopped naming was invisible to the question "is she already
        // here", so the card from the file arrived as a second person and took
        // everything written about her into the phone's own book, leaving the
        // card that syncs with an empty sheet. Measured: two cards for one uid,
        // `sheet family = []`, `sheet phone = [the note]`, and the next backup
        // carrying both.
        //
        // The pairing's list stays in the union because a paired book with
        // nothing in it is still somewhere a restore may file people - it is in
        // every picker - and leaving it out would send them to the phone's own
        // book instead.
        //
        // This does not make her visible, and is not meant to: #140 and #166
        // settled that a dropped book belongs in the files, not that it belongs
        // on a screen. What it does is stop a restore from splitting her in
        // two.
        val here = (books() + q.booksWithRows().executeAsList()).distinct()
        val rehomed = Backup.ontoThisPhone(content, here.toSet())
        val plan = Backup.plan(
            rehomed.content,
            here.flatMap { store.contacts(it) },
            here.flatMap { b -> q.itemsOfBook(b).executeAsList().mapNotNull { it.toItem() } },
            store.pendingOps(),
        ).let { if (rehomed.people > 0) it.copy(movedHere = rehomed.people) else it }
        store.transaction {
            plan.contacts.forEach { store.upsertContact(it) }
            // Somebody already here whom the file has marked. Their card is
            // not rewritten - that would put an older address back - so the
            // mark is set on its own (#212).
            plan.markFavorite.forEach { q.setFavorite(1L, it) }
            plan.items.forEach { store.upsertItem(it) }
            var id = store.nextOpId()
            plan.pending.forEach { op ->
                store.enqueue(
                    when (op) {
                        is PendingOp.Create -> op.copy(opId = id)
                        is PendingOp.Update -> op.copy(opId = id)
                        is PendingOp.Dismiss -> op.copy(opId = id)
                        is PendingOp.Delete -> return@forEach
                    }
                )
                id++
            }
        }
        changed()
        return plan
    }

    /** Removes the rows in [orphans], each the way deleting it by hand would. */
    fun removeOrphans() {
        // Everywhere, like the notice that offers this: read one book, the tap
        // tidied part of what it had just listed and the notice came straight
        // back about a row the person had been told was gone (#150).
        orphansEverywhere().forEach { crm.delete(it.localId) }
        changed()
    }

    /** Everybody in the open book, each with the rhythm written on their card.
     *  The pickers that use this do not care about the cadence, but a person
     *  built without it reads as "never chase me", and a caller that fed these
     *  to [Feed.attention] would get a list that is always empty. */
    fun people(): List<Feed.Person> = contactList().map { person(it.uid, it.name, it.card) }

    /**
     * The one way a card becomes a [Feed.Person].
     *
     * Built in one place because the two things it reads off the card - the
     * rhythm and the birthday - are both invisible when they are missing. A
     * screen that assembled its own people got no birthdays and looked exactly
     * like a screen with no birthdays to show, which is how #98 survived the
     * first attempt at fixing it.
     */
    private fun person(uid: String, name: String, card: VCard) =
        Feed.Person(uid, name, Cadence.of(card), card.birthday)

    /**
     * Every relationship already recorded between [uid] and somebody else,
     * read from [uid]'s side: rows stored on this contact as they are, rows
     * stored on the other end inverted.
     *
     * The far end is in here because the server's duplicate rule looks at both
     * directions. Recording "Ada is Byron's child" when the server already
     * holds "Byron is Ada's parent" comes back a 400, and a rejected create is
     * deleted rather than parked, so asking locally is the difference between
     * a greyed-out Save and typing that disappears a sync later.
     *
     * Every book, not the open one. A pair is a pair wherever the row sits,
     * and the duplicate rule that cannot see the row it is checking against is
     * no rule at all (#133).
     */
    fun relationshipsAbout(uid: String): List<Relationships.Existing> =
        itemsOfKindEverywhere(Kind.RELATIONSHIP).mapNotNull { i ->
            val type = i.data.string("type").orEmpty()
            val other = i.data.string("other")
            when {
                i.contact == uid -> Relationships.Existing(other, type)
                other == uid -> Relationships.Existing(i.contact, Relationships.inverseOf(type))
                else -> null
            }
        }

    /**
     * What today's notification should say, across every book.
     *
     * Not `itemsOfKind`, which answers for the book on screen: what is due
     * does not depend on what somebody was last looking at, and a phone with
     * an account also keeps its own book, so one book is never the answer.
     *
     * And every book there is anything filed under, which is not the pairing's
     * list either - it said "across every book" while asking for one of the
     * two (#226). Measured before this, a task filed against somebody under a
     * book with rows and no pairing naming it: `dueToday = 0`, so a task with
     * a date on it went by without the notification it exists for.
     */
    fun dueToday(): List<Notify.Due> = Notify.due(
        aliveUidsEverywhere().let { alive ->
            Orphans.owned(
                everyBookHere().flatMap { b ->
                    q.itemsOfKind3(b, Kind.REMINDER.wire, Kind.TASK.wire, Kind.DATE.wire).executeAsList()
                }.mapNotNull { it.toItem() },
                alive,
                alive,
            )
        },
        // Every book, like the rows above: whose birthday it is today has
        // nothing to do with which book happens to be open.
        peopleEverywhere(),
        today(),
    )

    /**
     * Everybody in every book, with the rhythm and the birthday on their card.
     * Shared by the daily notification, the weekly digest and the home screen
     * (#127), which all work across books.
     *
     * One entry per person: the same card can be in two books - a card moved
     * into an account, a card the phone kept a copy of - and two entries would
     * announce one birthday twice and count one person as two.
     *
     * Folded rather than deduplicated, which is what it was until #258. It
     * ended in `distinctBy { it.uid }`, and `everyBookHere` puts the open book
     * first, so of a person's two cards this read the one in whatever book the
     * app was sitting on and dropped the other. Measured on a device: a rhythm
     * and a birthday on the phone's own card, both gone from `Needs attention`
     * and `Upcoming` as soon as the account book was selected, with nothing on
     * screen saying a card was being ignored. [Feed.onePerson] says which
     * answer wins when the cards disagree.
     */
    fun peopleEverywhere(): List<Feed.Person> = everyBookHere().flatMap { b ->
        store.contacts(b).filter { !it.deleted }.mapNotNull { c ->
            val card = runCatching { VCard.parse(c.vcard) }.getOrNull() ?: return@mapNotNull null
            val uid = card.uid ?: return@mapNotNull null
            person(uid, card.formattedName, card)
        }
    }.groupBy { it.uid }.values.map(Feed::onePerson)

    /**
     * Every card the app holds, in every book, as it is stored.
     *
     * For the address-book mirror, which wants the vCard rather than the
     * app's own view of a person: the mirror writes names, numbers and
     * birthdays, and those live in the card, including the ones this app has
     * no screen for.
     *
     * Read from the database rather than walked book by book through [books],
     * because [books] is the *live connection's* books and the mirror deletes
     * by absence. A phone whose keystore key is gone - a restored backup, a
     * device reset, the case `KeystoreSecretStore.load` returns null for - has
     * no connection and every one of these rows, and asking the session would
     * have answered that the account's people are not the app's people. The
     * mirror then took them out of the phone's address book. Issue #108.
     *
     * A disconnect is not that: it wipes the account's cards outright, so they
     * are genuinely not here and the mirror is right to take them away.
     */
    fun allVCards(): List<String> = store.allContacts().map { it.vcard }

    /**
     * Who has not been heard from for longer than the rhythm they were given,
     * in every book rather than the one on screen: which book happens to be
     * open is a thing about the screen, not about whether somebody has been
     * quiet for four months (like [dueToday], and for the same reason).
     *
     * Both halves of the same width, which they were not until #226: the
     * people came from `peopleEverywhere` and the activities from the books
     * the pairing names, and [Feed.overdue] reads "no activity on record" as
     * "no activity at all" -
     *
     *     val at = last[p.uid] ?: return@mapNotNull Attention.Stale(p, null)
     *
     * so somebody was chased as never heard from **on the day she was
     * called**. Measured: her card and an activity from today, both under a
     * book with rows and no pairing naming it, `overduePeople = 1`.
     *
     * Wrong in the direction that costs something: not a row missing from a
     * list, but the app telling somebody they have neglected a person they
     * have just spoken to. A notification nobody can trust is worse than one
     * that is not sent (#188).
     */
    fun overduePeople(): List<Feed.Attention.Stale> {
        val people = peopleEverywhere()
        val items = everyBookHere().flatMap { b -> q.itemsOfBook(b).executeAsList().mapNotNull { it.toItem() } }
        return Feed.overdue(items, people, nowSeconds())
    }

    fun nameAnywhere(uid: String?): String = uid?.let { q.contactNameByUid(it).executeAsOneOrNull() } ?: ""

    /**
     * The photo somebody's card carries, from whichever book has one (#336).
     *
     * By UID across books, like [nameAnywhere], because the circles are drawn
     * on screens about the phone - Today, the call log - as well as inside the
     * open book, and the same person must not have a face on one screen and
     * an initial on the next. A person in two books with a photo in only one
     * of them gets that one.
     */
    fun photoAnywhere(uid: String): ByteArray? =
        q.cardsByUid(uid).executeAsList().firstNotNullOfOrNull { v -> runCatching { CardPhoto.of(VCard.parse(v)) }.getOrNull() }

    /**
     * Somebody and what is known about them, whichever book they are in (#123).
     *
     * One function rather than three call sites each deciding again. The call
     * path asked three separate questions - who has this number, what is on
     * their sheet, what does their card say - and `nameAnywhere` answered a
     * fourth one across every book while the other three answered within the
     * open book, so a call from somebody in the account was unrecognised on a
     * phone sitting on its own book while the notification would have been
     * able to print their name.
     *
     * Measured before this, two books and one card with a number, open book
     * `local:default/`: `cardsForCalls = []`, `match(+34600111222) = null`,
     * `itemsOf(uid-ada) = 0`, and `nameAnywhere(uid-ada) = 'Ada Lovelace'`.
     *
     * @param who the card, which is what filing needs: a row goes in the book
     *   of the person it is about, never the one on screen.
     */
    data class Known(val who: ContactRow, val person: Feed.Person, val items: List<Item>)

    fun knownAnywhere(uid: String): Known? {
        val who = personAnywhere(uid) ?: return null
        return Known(who, person(who.uid, who.name, who.card), itemsOfAnywhere(uid))
    }

    /**
     * A card by UID from any book, preferring the open one when somebody is in
     * two, so that filing on them stays where the app already is.
     */
    fun personAnywhere(uid: String): ContactRow? {
        val open = _book.value
        return everyBookHere().asSequence()
            .sortedByDescending { it == open }
            .mapNotNull { b -> q.visibleContacts(b).executeAsList().firstOrNull { it.uid == uid }?.row() }
            .firstOrNull()
    }

    /**
     * Everything filed about somebody, in every book.
     *
     * Not [itemsOf], which is a sheet inside a book and right to be: this
     * answers "what do I know about the person who is ringing", and a phone
     * that is ringing has no open book.
     */
    fun itemsOfAnywhere(uid: String): List<Item> = aliveUidsEverywhere().let { alive ->
        Orphans.owned(
            everyBookHere().flatMap { b -> q.itemsOfContact(b, uid).executeAsList().mapNotNull { it.toItem() } },
            alive,
            alive,
        ) + sharedAnywhere(uid)
    }

    /**
     * Interactions filed under somebody else that [uid] was a guest at, in
     * every book (#326). The briefing says how long since the last interaction
     * with whoever is ringing, and the sheet and the cadence both count a lunch
     * they were a guest at (#59): leaving it out here made the one screen seen
     * while the phone rings say "months" about somebody seen yesterday.
     * Only rows filed under somebody else, so the caller's own are not doubled.
     */
    private fun sharedAnywhere(uid: String): List<Item> =
        itemsOfKindEverywhere(Kind.ACTIVITY).filter { it.contact != uid && Participants.involves(it.data, it.contact, uid) }

    /**
     * The civil day it is where the phone is, which is what every screen that
     * says "today", "tomorrow" or "3 days" counts from, and the day a new
     * journal entry is filed under.
     *
     * Not the day in UTC, which is what this used to be: in Spain that made
     * the app's today *yesterday* between midnight and two in the morning, so
     * an entry written late was filed under the day before - the one case here
     * that writes a wrong fact into the database rather than onto a screen.
     */
    fun today(): CivilDate = now().let { CivilDate.ofEpochSecond(it, zone.offsetSeconds(it)) }
    fun nowSeconds() = now()

    /**
     * The day [i] is dated, for a screen that prints it.
     *
     * Two kinds of number are kept in the same field. A journal entry and a
     * life event carry a civil day, written as its midnight in UTC, and are
     * read back the same way; everything else carries a moment, and which day
     * that was depends on where the phone is. Reading both one way puts either
     * a call made after midnight or a diary page on the day before.
     */
    fun dayOf(i: Item, at: Long = Feed.readAt(i)): CivilDate =
        if (Feed.ownDate(i) != null) CivilDate.ofEpochSecond(at) else CivilDate.ofEpochSecond(at, zone.offsetSeconds(at))

    // --- Writes from the screens (local first) ------------------------------

    fun add(kind: Kind, contactUid: String?, input: JsonValue.Obj): Item =
        crm.create(kind, _book.value, contactUid, input).also { changed() }

    /**
     * Files a row about somebody in *their* book, opening it if it is not the
     * one on screen (#121).
     *
     * Not simply `crm.create(kind, theirBook, …)`, because a row in one book
     * about a card in another is an orphan the moment it is written - the
     * screens would not show it under them and `Orphans` would offer to clean
     * it up - and because `itemsOf` reads the open book, so the person's own
     * sheet would not show what was just filed on it.
     *
     * Opening their book is the honest consequence rather than a side effect:
     * filing something about Ada and then being shown Ada is a reason to be
     * looking at Ada's book. It is remembered, like any other choice (#119),
     * and the picker undoes it in one tap.
     *
     * @param openTheirBook false for anything filed without somebody watching.
     *   A call recorded from a notification happens in a receiver, and moving
     *   the app to another book because a phone rang would be a change nobody
     *   asked for, found later with no idea what caused it. The row still goes
     *   in their book - that part is not a preference - it is only the screen
     *   that stays where it was. Issue #123.
     */
    fun addAbout(who: ContactRow, kind: Kind, input: JsonValue.Obj, openTheirBook: Boolean = true): Item {
        if (openTheirBook && who.book != _book.value) openAndRemember(who.book)
        return crm.create(kind, who.book, who.uid, input).also { changed() }
    }

    /**
     * The rows the server refused, newest first, from every book (#138).
     *
     * Read from the database rather than from the last sync's report, which
     * was the whole bug: the report lives in memory and the next run starts it
     * at zero, so a sync that ran in the background could refuse a row and
     * leave nothing behind by the time anybody looked.
     *
     * No orphan filter here, deliberately. This list is about rows that need
     * somebody to decide something, and a refused row whose person has since
     * gone still needs deciding - hiding it would be deleting it slowly.
     */
    fun rejectedRows(): List<Item> = store.rejectedItems()

    fun edit(localId: String, input: JsonValue.Obj): Item = crm.update(localId, input).also { changed() }
    fun remove(localId: String) { crm.delete(localId); changed() }
    fun dismiss(localId: String) { crm.dismissReminder(localId, today()); changed() }

    /** How much is waiting in the phone's own book, for a screen that offers to
     *  move it into a connected account. */
    fun localCounts(): Pair<Long, Long> = store.localCounts(LocalBook.ID)

    /**
     * Move what was written before there was an account into one of its books,
     * and show that book. The rows are sent by the ordinary sync afterwards;
     * nothing is uploaded from here, so this works offline and the upload
     * happens whenever the network next does.
     */
    fun adoptLocal(into: String): SqlStore.Adoption {
        require(!LocalBook.isLocal(into)) { "a local book cannot adopt itself" }
        require(_connection.value?.books?.contains(into) == true) { "not a book of this account" }
        return store.adoptLocalInto(LocalBook.ID, into).also {
            openAndRemember(into)
            changed()
        }
    }

    fun newContact(name: String): StoredContact = contacts.create(_book.value, name).also { changed() }

    /**
     * Every card reduced to its phone numbers, for deciding whose call this
     * is. Read in one go for the same reason as [knownForImport]: matching is
     * by number, so every card has to be parsed anyway, and a call lasts about
     * as long as it takes to get this wrong.
     *
     * Every book there is anything filed under, not the ones this pairing
     * names (#226). #123 widened the rest of this path for exactly this shape
     * of defect - the uid is handed straight to [knownAnywhere], which does
     * look everywhere - so a narrow answer here means the uid never arrives
     * and the wide half is never reached. Measured before this, one card with
     * a number under a book with rows and no pairing naming it:
     * `cardsForCalls = []`, so the phone rang and the screen said nothing
     * about somebody whose name and number are in the same file.
     */
    fun cardsForCalls(): List<Calls.Card> =
        // Every card they have, not one of them (#258). This was
        // `distinctBy { it.uid }`, and `everyBookHere` puts the open book
        // first, so a person in two books was known by the numbers on the card
        // in whichever book the app was sitting on. Measured on a device, one
        // number on the phone's own card and an account card without it: with
        // the phone's book open the ringing phone said "Ada Lovelace" and what
        // was owed and due; with the account book open Allo said nothing at
        // all, about the same number on the same card.
        everyBookHere().flatMap { b -> q.visibleContacts(b).executeAsList() }
            .groupBy { it.uid }
            .mapNotNull { (uid, rows) ->
                val numbers = rows
                    .mapNotNull { runCatching { VCard.parse(it.vcard) }.getOrNull() }
                    .flatMap { card -> card.all("TEL").map { it.value } }
                    .filter { it.isNotBlank() }
                    .distinct()
                if (numbers.isEmpty()) null else Calls.Card(uid, numbers)
            }

    /**
     * Every card the app holds, in every book, for deciding who is already
     * here (#125).
     *
     * "Already here" is a question about the app, not about the book somebody
     * happens to be looking at. Measured before this, two books and the same
     * person in the account: with her book open the plan matched her card,
     * with the phone's own book open the same person came back `isNew` and a
     * second card was written - with a new UID, so her history divided, the
     * export listed her twice and the mirror put a second copy of her in the
     * phone's own address book.
     *
     * Nobody is matched by name here, on purpose, so the number match is the
     * one thing that catches a duplicate, and it was looking in one book.
     *
     * The new cards still go in the open book: importing happens with somebody
     * looking at a book they chose, and that part is not a scoping mistake.
     */
    fun knownForImport(): List<Import.Known> =
        // Every book there is anything filed under, not the ones the pairing
        // still names. The fourth time this difference has cost something:
        // #140 for the backup, #166 for the readable file, #172 for the way
        // back in, and here on the way in from the phone's address book.
        // Measured: a card filed under a book the pairing stopped naming was
        // invisible to the question "is she already here", so the person came
        // in a second time with a second uid, and whatever was written against
        // one of them was not on the other (#218).
        // And all of a person's cards folded, not one of them (#260). This was
        // `distinctBy { it.uid }`, and `everyBookHere` puts the open book
        // first, so the card offered to the duplicate check was the one in
        // whatever book was open. Measured, real SQLite, her number on the card
        // in the phone's own book and the account book open:
        //
        //     knownForImport() = [uid-ada: []]   ← her card, without her number
        //     Import.plan(…)   = match=null      ← "she is not here"
        //
        // so ticking her wrote a second card under a second uid. The same
        // answer as #218 above, for the other half of the same question.
        everyBookHere().flatMap { b -> q.visibleContacts(b).executeAsList() }
            .groupBy { it.uid }
            .let { byUid ->
                // The dates already filed against each of them, so a wedding
                // read off the phone is offered once and not again on every
                // import after that (#304). Read here rather than per person
                // because this is asked once for a whole address book, and a
                // query per card is a query per card.
                val datesByUid = itemsOfKindEverywhere(Kind.DATE).groupBy { it.contact }
                byUid.mapNotNull { (uid, rows) ->
                    val cards = rows.mapNotNull { runCatching { VCard.parse(it.vcard) }.getOrNull() }
                    if (cards.isEmpty()) {
                        null
                    } else {
                        Import.Known(uid, Cards.fold(cards), datesByUid[uid].orEmpty().map { it.asOccasion() })
                    }
                }
            }

    /**
     * A date already filed against somebody, in the shape the importer
     * compares against.
     *
     * An unnamed kind reads as a birthday, which is what `Titles` and the form
     * both do with one: the server's default, and the overwhelming majority.
     */
    private fun Item.asOccasion(): Import.Occasion = Import.Occasion(
        kind = data.string("kind")?.ifBlank { null } ?: "birthday",
        year = data.long("year")?.toInt(),
        month = data.long("month")?.toInt() ?: 0,
        day = data.long("day")?.toInt() ?: 0,
        label = data.string("label").orEmpty(),
    )

    /**
     * Carries out [plans]: a new card for each person this app did not have,
     * and the missing fields added to the cards it did.
     *
     * One transaction and one redraw, because importing is one action from
     * where somebody is standing, however many people it touches. Returns how
     * many cards were written, which is not the number of plans: a plan with
     * nothing to add writes nothing.
     */
    fun importPeople(plans: List<Import.Plan>): Import.Written {
        if (plans.isEmpty()) return Import.Written()
        // Across books for the same reason the recognition is (#125): a plan
        // that matched somebody in another book used to find no href here and
        // `continue` past it without a word, so a ticked "add this number to
        // the card I already have" did nothing and was not even counted.
        //
        // The open book first, so somebody who is in two books is completed
        // where the app already is.
        val found = everyBookHere()
            .flatMap { b -> q.visibleContacts(b).executeAsList() }
            .distinctBy { it.uid }
        val hrefByUid = found.associate { it.uid to it.href }
        // Which book each of them is in, because a date read off the phone is
        // filed beside the card and a row in one book about a card in another
        // is an orphan the moment it is written (#121, and #304 brought the
        // first rows an import writes that are not the card). Read off the row
        // rather than from the book it was asked for, so the line above stays
        // the one `check-the-questions-about-every-book` reads.
        val bookByUid = found.associate { it.uid to it.book }
        // Two tallies, not one: a card completed in place is not a contact
        // copied, and saying so was false in the only sense that matters to
        // somebody who then goes looking for a new name (#288).
        var created = 0
        var completed = 0
        store.transaction {
            for (p in plans) {
                if (p.isNew) {
                    val made = contacts.create(_book.value, p.person)
                    // Read back off the card, the way everything else here
                    // gets a uid out of a stored contact: the href's shape is
                    // the store's business, and `UID` is written by the same
                    // call that just made this one.
                    VCard.parse(made.vcard).uid?.let { fileDates(_book.value, it, p.occasions) }
                    created++
                } else {
                    if (p.additions == 0) continue
                    val uid = p.match ?: continue
                    val href = hrefByUid[uid] ?: continue
                    // Only when there is something for the card. A plan can now
                    // have nothing but a date to add, and editing a card to
                    // write nothing into it would queue an unchanged card for
                    // the server (#304).
                    if (p.cardAdditions > 0) contacts.edit(href) { card -> Import.apply(card, p) }
                    fileDates(bookByUid[uid] ?: _book.value, uid, p.occasions)
                    completed++
                }
            }
        }
        changed()
        return Import.Written(created, completed)
    }
    /**
     * Writes the dates an import brought in, as rows beside the card.
     *
     * The only part of a plan that is not a card field: this app has no
     * `ANNIVERSARY` line, it has a row of kind [Kind.DATE], which is the same
     * row the form writes and the reminders read. The label is the phone's
     * own, kept only when somebody typed one - a blank label is a date named
     * by its kind, everywhere it is shown.
     *
     * Inside the caller's transaction, so an import is still one action.
     */
    private fun fileDates(book: String, uid: String, occasions: List<Import.Occasion>) {
        for (o in occasions) {
            crm.create(
                Kind.DATE,
                book,
                uid,
                jsonObj("label" to o.label, "kind" to o.kind, "year" to o.year, "month" to o.month, "day" to o.day),
            )
        }
    }

    fun editContact(href: String, change: (VCard) -> Unit) { contacts.edit(href, change); changed() }
    /**
     * Deletes a contact and everything stored against them.
     *
     * The rows go first and go properly - each one the way deleting it by hand
     * would, so a row the server knows about is queued for deletion and a row
     * it has never seen takes its queued create down with it. Leaving them
     * behind meant a reminder being created on the server in the same sync that
     * deleted the person it was for.
     *
     * Somebody who deletes a person is not asking to keep their birthdays, so
     * this needs no confirmation of its own beyond the one already asked.
     */
    fun deleteContact(href: String) {
        deleteOne(href)
        mendRefs()
        changed()
    }

    /** One person and their rows, without the redraw, so that deleting several
     *  is the same work done more than once rather than a second way of doing
     *  it: the tombstones and the pending operations are the ones the sync
     *  already knows how to send, and the mirror reads [allVCards] and so needs
     *  no telling either. */
    private fun deleteOne(href: String): Boolean {
        // Tombstones do not count: a card deleted here and not yet deleted on
        // the server is still in the table, and deleting it again would both
        // claim work that was already done and report a number nobody can see
        // on the screen.
        val row = q.contactByHref(href).executeAsOneOrNull()?.takeIf { it.deleted == 0L } ?: return false
        // The card goes first, so that the question below has an answer: the
        // same UID can be a card in two books, and whether this was the last
        // of them is a question about what is left, not about what was here.
        contacts.delete(href)
        // Their rows in any book, not only the one their card was in (#148).
        // A row is filed under a book and a UID, and the two come apart: a card
        // that stayed in the phone's own book while its rows left for the
        // account, or the reverse, which is the shape #133 was about. Left
        // behind, the orphan review would offer them - so nothing was lost for
        // ever - but the confirmation had already said *everything stored
        // against them goes too*, and then the phone asks about the leftovers
        // as though somebody else had caused them.
        //
        // Only when this was their last card. Somebody with a card in two books
        // is still here after one of them goes, and their rows in the other one
        // still have their person: taking those would be deleting the history
        // of somebody the app would go on showing.
        //
        // Every book there is anything filed under, not the ones this pairing
        // names (#226). #148 widened this from her own book to the pairing's
        // list, which was the whole of the difference then. Measured since, one
        // card and three rows under a book with rows and no pairing naming it:
        // the card went and `int-1`, `task-1` and `rel-1` stayed, with the
        // orphan review offering none of them, because it refuses while the
        // open book has nobody in it (#222). The confirmation had already said
        // everything stored against her goes too.
        val alive = aliveUidsEverywhere()
        val lastCard = row.uid !in alive
        val mine = (if (lastCard) everyBookHere() else listOf(row.book))
            .flatMap { b -> q.itemsOfContact(b, row.uid).executeAsList() }
            .mapNotNull { it.toItem() }
            // A shared activity is not theirs alone (#59): deleting its owner
            // leaves it on the guests' sheets, the way a life event outlives
            // the last of its people. Only an activity with no guest left
            // anywhere is the owner's to take.
            .filterNot { it.kind == Kind.ACTIVITY && Participants.guests(it.data, it.contact).any { g -> g in alive } }
        // And the relationships filed under somebody else that point at them
        // (#146). Every book, not this one: the row is about two people and
        // sits in whichever book it sits in, which is the same reason it is
        // read from both sheets. Left behind it would show as `Unnamed` on a
        // sheet for ever - there is no name to fall back to, because the
        // module refuses `other` and `other_name` together - and the orphan
        // review would not offer it, because until now a row belonged to
        // whoever it was filed under.
        val theirs = everyBookHere().flatMap { b -> q.itemsOfKind(b, Kind.RELATIONSHIP.wire).executeAsList() }
            .mapNotNull { it.toItem() }
            .filter { it.data.string("other") == row.uid }
        // The two lists cannot hold the same row - a relationship filed under
        // somebody and pointing at them is a relationship with itself, which
        // the module refuses - and `crm.delete` is a no-op on a row already
        // gone, so this needs no guard against saying it twice.
        (mine + theirs).forEach { crm.delete(it.localId) }
        return true
    }

    /**
     * Deletes several people and everything stored against them (#118).
     *
     * One transaction and one redraw, because deleting twenty people is one
     * action from where somebody is standing - and because a list that redraws
     * between each deletion is a list whose rows move under the finger that is
     * still on it.
     *
     * Returns how many were deleted, which can be fewer than were asked for: a
     * card can have gone in a sync between the selection and the confirmation,
     * and that is not an error worth stopping for.
     */
    fun deleteContacts(hrefs: Collection<String>): Int {
        if (hrefs.isEmpty()) return 0
        var done = 0
        store.transaction { for (href in hrefs) if (deleteOne(href)) done++ }
        mendRefs()
        changed()
        return done
    }

    /**
     * Takes the people who are gone out of the rows that name them (#147).
     *
     * A life event's guest list and a journal entry's mentions hold UIDs, and
     * neither row belongs to a sheet, so deleting the person leaves the
     * reference behind where nothing on this phone can see it: both screens
     * drop a UID that resolves to nobody. The module does see it - its scan
     * counts a participant and a mention as state held for a contact - so the
     * book would be reported as holding something for somebody who is not
     * there, and nothing on the phone could ever tidy it.
     *
     * A shared activity's guest list is the same reference (#59): deleting a
     * guest leaves their UID on the row, and the row stays, so the UID has to
     * be taken out the same way.
     *
     * Run on every deletion from here and after every sync that finished, and
     * not only when a card has just gone: a phone that has been through a
     * version without this carries the references already, and the sync is the
     * only moment it is known that the address book has really been read.
     *
     * Every book there is anything filed under, because the mend is judged
     * across books and a row in one can name somebody in another - and because
     * the pairing's list is not every book, which is what it was asking until
     * #226. Returns how many rows were rewritten, which is what the tests
     * read.
     */
    fun mendRefs(): Int {
        val alive = aliveUidsEverywhere()
        // The same refusal [Orphans] makes: an address book that came back
        // empty must never cascade into rewriting every row that names
        // anybody.
        if (alive.isEmpty()) return 0
        var mended = 0
        for (b in everyBookHere()) {
            for (kind in listOf(Kind.LIFE_EVENT, Kind.JOURNAL_ENTRY, Kind.ACTIVITY)) {
                for (row in q.itemsOfKind(b, kind.wire).executeAsList().mapNotNull { it.toItem() }) {
                    val patch = Orphans.mend(row, alive) ?: continue
                    crm.update(row.localId, patch)
                    mended++
                }
            }
        }
        if (mended > 0) changed()
        return mended
    }

    // --- Duplicates (#338) ---------------------------------------------------

    /**
     * Pairs of cards in the open book that share a number or an email, for
     * somebody to look at and decide about (#338).
     *
     * The open book and nothing else, unlike almost every other read here:
     * merging two cards in two books is a move as well, and that is not
     * offered. Groups are left out by `visibleContacts`, since a group sharing
     * an email with a person is not a person twice.
     */
    fun duplicates(): List<Duplicates.Pair> = Duplicates.find(
        q.visibleContacts(_book.value).executeAsList().map { Duplicates.Candidate(it.href, it.uid, it.name, VCard.parse(it.vcard)) },
    )

    /**
     * What merging [lose] into [keep] would do, for the screen that asks
     * before doing it: the details the surviving card gains, how many rows
     * move to it, how many are dropped as saying nothing any more, and - when
     * it cannot be done - why, so the screen can say so before the button is
     * pressed rather than after.
     */
    data class MergePreview(
        val keep: ContactRow,
        val lose: ContactRow,
        val added: List<String>,
        val moving: Int,
        val dropped: Int,
        val refusal: Duplicates.Refusal?,
    )

    fun mergePreview(keep: String, lose: String): MergePreview? {
        val k = q.contactByHref(keep).executeAsOneOrNull()?.takeIf { it.deleted == 0L } ?: return null
        val l = q.contactByHref(lose).executeAsOneOrNull()?.takeIf { it.deleted == 0L } ?: return null
        val kc = VCard.parse(k.vcard)
        val lc = VCard.parse(l.vcard)
        val merged = Duplicates.mergeCards(kc, lc)
        val added = merged.phones.filter { p -> kc.phones.none { Import.sameNumber(it, p) } } +
            merged.emails.filter { e -> kc.emails.none { Import.sameEmail(it, e) } } +
            merged.addresses.filter { a -> kc.addresses.none { Import.sameAddress(it, a) } } +
            merged.websites.filter { w -> kc.websites.none { Import.sameWebsite(it, w) } }
        val plan = if (k.uid == l.uid) emptyList() else Duplicates.plan(rowsAbout(l), k.uid, l.uid)
        return MergePreview(
            k.row(), l.row(), added,
            moving = plan.count { it.second !is Duplicates.Rewrite.Drop },
            dropped = plan.count { it.second is Duplicates.Rewrite.Drop },
            refusal = mergeRefusal(k, l, plan),
        )
    }

    /**
     * Every row that could name the loser, the survivor's included.
     *
     * Their own book always. Every book when this card is the last one under
     * that UID, which is [deleteOne]'s rule for the same reason: a row filed
     * under another book about somebody whose only card is going is a row that
     * would be left pointing at nobody. When the loser's UID lives on in
     * another book, the rows there are still that card's, and stay.
     */
    private fun rowsAbout(lose: club.cloudless.allo.db.Contact): List<Item> {
        val elsewhere = q.allContacts().executeAsList().any { it.uid == lose.uid && it.href != lose.href }
        val books = if (elsewhere) listOf(lose.book) else everyBookHere()
        return books.flatMap { b -> q.itemsOfBook(b).executeAsList() }.mapNotNull { it.toItem() }
    }

    private fun mergeRefusal(
        k: club.cloudless.allo.db.Contact,
        l: club.cloudless.allo.db.Contact,
        plan: List<Pair<Item, Duplicates.Rewrite>>,
    ): Duplicates.Refusal? {
        if (k.href == l.href) return Duplicates.Refusal.GONE
        if (k.book != l.book) return Duplicates.Refusal.OTHER_BOOK
        if (k.conflict != null || l.conflict != null) return Duplicates.Refusal.CONFLICT
        // A card in the phone's own book is always "dirty" and its rows always
        // have a create queued: they are waiting to be moved into an account,
        // not to be sent, which is `pendingCount`'s rule. Only an account's
        // book can have something in flight.
        if (l.dirty == 1L && !LocalBook.isLocal(l.book)) return Duplicates.Refusal.PENDING
        val queued = store.pendingOps().map { it.localId }.toSet()
        for ((row, _) in plan) {
            if (row.rejected) return Duplicates.Refusal.PENDING
            if (!LocalBook.isLocal(row.book) && row.localId in queued) return Duplicates.Refusal.PENDING
        }
        return null
    }

    /**
     * Makes [lose] and everything about it part of [keep], in one step (#338).
     *
     * One transaction, so a crash halfway cannot leave the history split
     * between a card that is gone and one that does not have it yet:
     *
     * - the surviving card gets [Duplicates.mergeCards] of the two and is
     *   marked to be sent, the way an edit is;
     * - every row about the loser follows [Duplicates.plan]: a change of owner
     *   goes as a delete of the old row and a create of the new one, a name
     *   changed inside a row goes as an edit, and a relationship between the
     *   two is deleted;
     * - the losing card is deleted the way deleting it by hand would, so the
     *   next sync removes it from the server.
     *
     * Everything it queues is what the sync already sends - a dirty card, a
     * tombstone, creates, edits, deletes - so neither the CardDAV half nor
     * either transport for rows needs to know a merge happened.
     *
     * Checked before anything is written, against the same refusals the
     * preview showed, because a sync can run between the two. Merging the
     * same pair again is refused as [Duplicates.Refusal.GONE] and changes
     * nothing.
     */
    fun mergeDuplicates(keep: String, lose: String): Duplicates.Result {
        val result = store.transaction {
            val k = q.contactByHref(keep).executeAsOneOrNull()?.takeIf { it.deleted == 0L }
                ?: return@transaction Duplicates.Result.Refused(Duplicates.Refusal.GONE)
            val l = q.contactByHref(lose).executeAsOneOrNull()?.takeIf { it.deleted == 0L }
                ?: return@transaction Duplicates.Result.Refused(Duplicates.Refusal.GONE)
            // Two cards under one UID are one person already: their rows are
            // shared, so there is nothing to move, only the card to fold.
            val plan = if (k.uid == l.uid) emptyList() else Duplicates.plan(rowsAbout(l), k.uid, l.uid)
            mergeRefusal(k, l, plan)?.let { return@transaction Duplicates.Result.Refused(it) }

            val kept = store.contact(keep)!!
            val gone = store.contact(lose)!!
            val card = Duplicates.mergeCards(VCard.parse(kept.vcard), VCard.parse(gone.vcard))
            store.upsertContact(kept.copy(vcard = card.write(), dirty = true, favorite = kept.favorite || gone.favorite))

            var moved = 0
            var rewritten = 0
            var dropped = 0
            for ((row, rewrite) in plan) when (rewrite) {
                Duplicates.Rewrite.Drop -> { crm.delete(row.localId); dropped++ }
                is Duplicates.Rewrite.Patch -> { crm.update(row.localId, rewrite.input); rewritten++ }
                is Duplicates.Rewrite.Move -> { moveRow(row, rewrite); moved++ }
            }
            contacts.delete(lose)
            Duplicates.Result.Merged(moved, rewritten, dropped)
        }
        if (result is Duplicates.Result.Merged) changed()
        return result
    }

    /**
     * One row, under its new owner.
     *
     * A row no server has seen is changed where it is and its queued create
     * follows it, which is all a row in the phone's own book ever is. A row a
     * server has is deleted there and created again under a new id: on the
     * file transport the owner decides which folder the file is in, and an
     * edit would write the new file and leave the old one behind, to be read
     * back under the loser on the next sync. A new local id rather than the
     * old one, because the delete just queued carries the old one, and
     * anything later done to the new row - an edit, a delete - must not reach
     * the queued delete as well.
     */
    private fun moveRow(row: Item, to: Duplicates.Rewrite.Move) {
        if (row.remoteId == null) {
            store.pendingOps().filter { it.localId == row.localId }.forEach { store.removeOp(it.opId) }
            store.upsertItem(row.copy(contact = to.contact, data = to.data, updatedAt = now()))
            store.enqueue(
                PendingOp.Create(store.nextOpId(), row.localId, row.kind, row.book, to.contact, Inputs.of(row.kind, to.data.without("id"))),
            )
            return
        }
        crm.delete(row.localId)
        val id = newId()
        val data = to.data.without("id")
        store.upsertItem(Item(id, null, row.kind, row.book, to.contact, data, now()))
        store.enqueue(PendingOp.Create(store.nextOpId(), id, row.kind, row.book, to.contact, Inputs.of(row.kind, data)))
    }

    fun keepMine(href: String) { contacts.keepMine(href); changed() }
    fun keepServer(href: String) { contacts.keepServer(href); changed() }
}
