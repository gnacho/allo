package club.cloudless.allo.core

/**
 * The relationship entities, by the name the server's change log uses, and
 * the REST collection each one is written through.
 *
 * `bookScoped` entities (life events, journal) belong to the address book and
 * are written without a `contact` in the scope; the rest belong to one
 * contact.
 */
enum class Kind(val wire: String, val collection: String, val bookScoped: Boolean = false) {
    NOTE("note", "notes"),
    DATE("date", "dates"),
    REMINDER("reminder", "reminders"),
    ACTIVITY("activity", "activities"),
    TASK("task", "tasks"),
    RELATIONSHIP("relationship", "relationships"),
    GIFT("gift", "gifts"),
    DEBT("debt", "debts"),
    PET("pet", "pets"),
    LIFE_EVENT("life_event", "life-events", bookScoped = true),
    JOURNAL_ENTRY("journal_entry", "journal", bookScoped = true);

    companion object {
        fun fromWire(w: String): Kind? = entries.firstOrNull { it.wire == w }
    }
}

enum class Op { UPSERT, DELETE }

/** One entry of a page of `GET changes`. */
data class Change(val seq: Long, val kind: String, val op: Op, val id: String, val item: JsonValue.Obj?)

data class ChangePage(val changes: List<Change>, val next: Long, val more: Boolean) {
    companion object {
        fun parse(text: String): ChangePage {
            val o = Json.parseObject(text)
            val changes = o.array("changes").orEmpty().map { raw ->
                val c = raw as? JsonValue.Obj ?: throw JsonException("change is not an object")
                Change(
                    seq = c.long("seq") ?: 0,
                    kind = c.string("kind") ?: throw JsonException("change without kind"),
                    op = if (c.string("op") == "delete") Op.DELETE else Op.UPSERT,
                    id = c.text("id")?.takeIf { it.isNotEmpty() } ?: throw JsonException("change without id"),
                    item = c.obj("item"),
                )
            }
            return ChangePage(changes, o.long("next") ?: 0, o.bool("more") ?: false)
        }
    }
}

/**
 * A relationship row as the phone keeps it. [remoteId] is null until the
 * server has accepted it; [localId] is stable from the moment it was created
 * on the phone, so the UI and pending operations can refer to it offline.
 */
data class Item(
    val localId: String,
    /**
     * How the server names this row: the module's numeric id written out, or
     * the path of the file holding it. Text rather than a number because the
     * two transports name rows differently and a row has one name - an id and
     * an href side by side would be two columns that can disagree.
     */
    val remoteId: String?,
    val kind: Kind,
    val book: String,
    /** vCard UID, or null for book-scoped kinds. */
    val contact: String?,
    /** The row in the server's own JSON shape, unknown fields included. */
    val data: JsonValue.Obj,
    val updatedAt: Long,
    /**
     * The version the server had when this row was last read or written.
     * Only the file transport has one: the module versions nothing, so with
     * it this stays null and nothing reads it.
     */
    val etag: String? = null,
    /**
     * When the server refused what this row carried, and what it said (#138).
     *
     * A refusal of the content will be refused again for ever, so the op is
     * dropped and never retried. The row is not: it is what somebody wrote,
     * and the phone is the only place it exists.
     */
    val rejectedAt: Long? = null,
    val rejectedStatus: Int? = null,
    val rejectedReason: String? = null,
    /**
     * What was typed and the server would not take, for a refused edit (#234).
     *
     * Null for a refused create, where [data] is still what somebody wrote -
     * nothing of it ever reached the server. An edit is the other case: the
     * book is read again from the start, so [data] becomes the server's older
     * version, and this is the only copy left of the words that were refused.
     */
    val rejectedInput: JsonValue.Obj? = null,
) {
    /** Whether the server has refused this row's content. */
    val rejected: Boolean get() = rejectedAt != null

    /**
     * Whether this row is still waiting to reach a server.
     *
     * Not simply "has no remote id": a row in the phone's own book has none
     * and never will, because that book is never sent anywhere. Saying it is
     * waiting would be promising something that is not going to happen, in a
     * mode whose own screens read "On this phone only. Nothing here is sent
     * anywhere."
     *
     * `pendingCount` draws the same line in SQL, and did so first; this is
     * that rule where a row is drawn, which is what #112 was.
     *
     * A refused row is not waiting either, and for the same reason: nothing is
     * going to carry it anywhere. Saying "not synced" about a row the server
     * has already turned down reads as "give it a minute", when what it needs
     * is somebody to look at it (#138).
     */
    val waitingToSend: Boolean get() = remoteId == null && !LocalBook.isLocal(book) && !rejected

    /**
     * The row as somebody last wrote it, which is what a form has to open with.
     *
     * The same as [data] everywhere except an edit the server refused: there
     * [data] is the server's older version, read back on purpose so the phone
     * does not show an edit that will never land, and [rejectedInput] is the
     * wording whose author is about to be asked to change it. Opening the form
     * on the server's copy would ask somebody to fix words they did not write,
     * having silently dropped the ones they did (#234).
     *
     * Merged rather than swapped: an edit carries the fields that changed, and
     * the rest of the row is still the row.
     */
    /**
     * Why the server refused it, in words, or `null` if it gave none that can
     * be shown.
     *
     * [rejectedReason] is the response body as it arrived, which has been
     * measured as both a sentence wrapped in JSON and three hundred characters
     * of a proxy's HTML. Every screen reads this instead, so neither of them
     * can print a transcript, and so a body already stored can be read again
     * when the way it is read improves (#236).
     */
    val refusalReason: String? get() = Refusals.readable(rejectedReason)

    val asWritten: JsonValue.Obj
        get() = rejectedInput?.let { JsonValue.Obj(LinkedHashMap(data.fields).also { m -> m.putAll(it.fields) }) } ?: data
}

/** What the phone still has to tell the server. */
sealed interface PendingOp {
    val opId: Long
    val localId: String
    val kind: Kind

    data class Create(override val opId: Long, override val localId: String, override val kind: Kind, val book: String, val contact: String?, val input: JsonValue.Obj) : PendingOp
    data class Update(override val opId: Long, override val localId: String, override val kind: Kind, val input: JsonValue.Obj) : PendingOp
    /** The row is already gone locally, so its name on the server travels with the op. */
    data class Delete(override val opId: Long, override val localId: String, override val kind: Kind, val remoteId: String, val book: String) : PendingOp

    /** Reminders have their own verb on the server: acknowledge and advance. */
    data class Dismiss(override val opId: Long, override val localId: String, override val kind: Kind = Kind.REMINDER) : PendingOp
}

/** A network failure: nothing is lost, the operation stays queued. */
class OfflineException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The server answered and refused. [status] is the HTTP status. */
class ServerException(val status: Int, message: String) : Exception(message)

/**
 * A write could not be placed because the path above it is not there, and
 * making it did not work either.
 *
 * Its own exception because of what it is not. It is not the server refusing
 * the row - the row was never looked at - and it is not the row having been
 * deleted elsewhere. Both of those end with the local row being thrown away,
 * which is the wrong answer to "the folder is missing": that is somebody's
 * note being deleted because of a directory.
 *
 * It stops the run with everything still queued, like a 5xx, because the next
 * attempt may well work.
 */
class PathMissingException(message: String) : Exception(message)

/**
 * The server answered with something this app cannot read: a login page, a
 * proxy's error page, HTML where JSON was asked for.
 *
 * It is a success as far as HTTP is concerned, which is why it needs a name of
 * its own: without one the parser throws from inside sync, and sync runs when
 * the app opens, so the app dies on launch and dies again on the next launch.
 */
class UnreadableException(message: String, cause: Throwable? = null) : Exception(message, cause)
