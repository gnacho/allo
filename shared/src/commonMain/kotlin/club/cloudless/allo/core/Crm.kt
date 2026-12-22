package club.cloudless.allo.core

/**
 * Writes made on the phone. Each one changes the local row at once (the UI
 * never waits for the network) and queues what the server has to be told.
 *
 * The queue is compacted as it is written, so a phone that was offline for a
 * week sends what is true now rather than a replay of every keystroke:
 * - an update to a row the server has not seen yet folds into its create;
 * - two updates to the same row keep the last;
 * - deleting a row the server has not seen cancels its create, and nothing is
 *   sent at all.
 */
/**
 * The row as the server's input for that kind.
 *
 * They are the same fields except where the server derives one: a task is
 * written with `completed` and read back with `completed_at`, so a full-row
 * PUT that left it out would reopen a finished task.
 *
 * Out here rather than inside [Crm] because the outbox needs the same answer:
 * a row the server has deleted under an unsent edit is offered again as a
 * create, and it has to be offered in the same shape (#142). Two copies of
 * "the row as the server wants it" would drift, which is a thing that has
 * already happened once in this app, one layer down.
 */
internal object Inputs {
    fun of(kind: Kind, row: JsonValue.Obj): JsonValue.Obj = when (kind) {
        Kind.TASK -> if (row["completed"] != null) row else row.with("completed", row.long("completed_at") != null)
        else -> row
    }
}

class Crm(
    private val store: LocalStore,
    private val newLocalId: () -> String,
    private val now: () -> Long,
    /**
     * Where the phone is. A reminder's first occurrence is counted from today,
     * and "today" in UTC is yesterday for anybody east of Greenwich in the
     * small hours - which would file the next birthday a year early.
     */
    private val zone: Zone,
) {
    /** The civil day it is where the phone is. */
    private fun today(): CivilDate = now().let { CivilDate.ofEpochSecond(it, zone.offsetSeconds(it)) }

    fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj): Item {
        require(kind.bookScoped || !contact.isNullOrBlank()) { "${kind.wire} needs a contact" }
        // A life event or a journal entry belongs to the book and names the
        // people inside the row, so the sheet it was written from is not its
        // owner. Dropping it here rather than at every caller keeps the row
        // from being read twice on that sheet - once by the column, once by
        // the list of people in it.
        val owner = contact?.takeIf { !kind.bookScoped }
        val localId = newLocalId()
        val data = local(kind, input.with("book", book).let { if (owner != null) it.with("contact", owner) else it }.with("created_at", now()))
        val item = Item(localId, null, kind, book, owner, data, now())
        store.transaction {
            store.upsertItem(item)
            store.enqueue(PendingOp.Create(store.nextOpId(), localId, kind, book, owner, input))
        }
        return item
    }

    fun update(localId: String, input: JsonValue.Obj): Item {
        val current = store.item(localId) ?: throw NoSuchElementException(localId)
        val merged = toInput(current.kind, JsonValue.Obj(LinkedHashMap(current.data.fields).also { it.putAll(input.fields) }))
        // Editing clears the refusal, because the refusal was about what the
        // row said and the row has just stopped saying it (#138).
        val item = current.copy(
            data = local(current.kind, merged), updatedAt = now(),
            rejectedAt = null, rejectedStatus = null, rejectedReason = null, rejectedInput = null,
        )
        store.transaction {
            store.upsertItem(item)
            val pending = store.pendingOps().filter { it.localId == localId }
            val create = pending.filterIsInstance<PendingOp.Create>().firstOrNull()
            val update = pending.filterIsInstance<PendingOp.Update>().lastOrNull()
            when {
                create != null -> store.replaceOp(create.copy(input = mergeInput(create.input, input)))
                // The server's PUT replaces the row (an absent field is
                // cleared), so an update carries the whole row; the server
                // ignores the read-only fields (id, timestamps) in it.
                update != null -> store.replaceOp(update.copy(input = merged))
                // A refused row has no op left, so there is nothing to amend
                // - only something to offer again. This is the way back from a
                // refusal: change what the server would not take, and it goes
                // once more (#138).
                //
                // Which op it goes as is the server's own answer, not a guess:
                // a refused create never landed and has no remote id, so it is
                // a create again, while a refused edit is a row the server
                // does hold and offering it as a create would ask for a second
                // copy of somebody who is already up there (#234).
                current.rejected && current.remoteId == null -> store.enqueue(
                    PendingOp.Create(store.nextOpId(), localId, current.kind, current.book, current.contact, merged),
                )
                current.rejected -> store.enqueue(PendingOp.Update(store.nextOpId(), localId, current.kind, merged))
                else -> store.enqueue(PendingOp.Update(store.nextOpId(), localId, current.kind, merged))
            }
        }
        return item
    }

    fun delete(localId: String) {
        val current = store.item(localId) ?: return
        store.transaction {
            val pending = store.pendingOps().filter { it.localId == localId }
            pending.forEach { store.removeOp(it.opId) }
            store.deleteItem(localId)
            // Known to the server: it has to hear about the delete. Never sent:
            // dropping the create above was all there was to do.
            if (current.remoteId != null) {
                store.enqueue(PendingOp.Delete(store.nextOpId(), localId, current.kind, current.remoteId, current.book))
            }
        }
    }

    /**
     * Mark a reminder done. The local row advances to its next occurrence
     * straight away, by the same rule the server applies, so the reminders
     * screen is right while offline; the server's answer replaces it later.
     */
    fun dismissReminder(localId: String, today: CivilDate): Item {
        val current = store.item(localId) ?: throw NoSuchElementException(localId)
        require(current.kind == Kind.REMINDER) { "not a reminder" }
        val next = Reminders.nextAfterDismiss(current.data, today)
        val data = current.data.with("next_at", next?.let { it.toEpochDay() * 86_400L })
            .with("last_fired_at", now())
        val item = current.copy(data = data, updatedAt = now())
        store.transaction {
            store.upsertItem(item)
            store.enqueue(PendingOp.Dismiss(store.nextOpId(), localId))
        }
        return item
    }

    private fun toInput(kind: Kind, row: JsonValue.Obj): JsonValue.Obj = Inputs.of(kind, row)

    /** What the server would add to the row, worked out here so the screens
     *  are right before it syncs. */
    private fun local(kind: Kind, row: JsonValue.Obj): JsonValue.Obj = when (kind) {
        Kind.TASK -> when (row.bool("completed")) {
            true -> if (row.long("completed_at") == null) row.with("completed_at", now()) else row
            false -> row.with("completed_at", null)
            null -> row
        }
        Kind.REMINDER -> {
            val freq = Reminders.Frequency.fromWire(row.string("frequency"))
            val month = row.long("month")?.toInt()
            val day = row.long("day")?.toInt()
            val next = if (freq == null || month == null || day == null) null else runCatching {
                Reminders.nextOccurrence(freq, (row.long("recur_every") ?: 1).toInt().coerceAtLeast(1), row.long("year")?.toInt(), month, day, today())
            }.getOrNull()
            row.with("next_at", next?.let { it.toEpochDay() * 86_400L })
        }
        else -> row
    }

    private fun mergeInput(a: JsonValue.Obj, b: JsonValue.Obj) =
        JsonValue.Obj(LinkedHashMap(a.fields).also { it.putAll(b.fields) })
}
