package club.cloudless.allo.core

/**
 * Rows whose person is not in the address book any more.
 *
 * A row is stored against a contact's vCard UID, and a UID is all the link
 * there is. Delete the card - here, or in another client, with the deletion
 * arriving by sync - and the row stays behind pointing at nobody. The phone
 * keeps no tombstone once a deletion has been sent or received, so there is
 * not even a name left to show: that is why an orphan used to appear on the
 * home screen as a `?` with an empty line where the person goes.
 *
 * Both halves of the answer live here so they cannot disagree: the screens ask
 * for rows that belong to somebody, and the one notice about orphans asks for
 * the rest.
 */
object Orphans {

    /**
     * Whether [item] belongs to nobody.
     *
     * A row with no contact at all is not an orphan - a task or a journal entry
     * can be about the day rather than about a person, and those belong to the
     * book itself.
     *
     * An empty [alive] means nothing is an orphan, which is the same refusal
     * the module makes: `orphans/scan` rejects an empty list of contacts
     * outright, so a read of the address book that came back with nothing can
     * never cascade into offering to delete everything stored against it.
     *
     * [aliveAnywhere] is every book's UIDs and is asked about the far end of a
     * relationship, which is always judged across books even when the rest of
     * the question is about one (#133): the row is about two people, and which
     * book it sits in is not something either of them chose. Judged against one
     * book, a perfectly good relationship crossing two of them would be called
     * an orphan and offered for deletion.
     */
    fun isOrphan(item: Item, alive: Set<String>, aliveAnywhere: Set<String>): Boolean {
        if (alive.isEmpty() || aliveAnywhere.isEmpty()) return false
        // An activity belongs to every participant, not to its owner alone
        // (#59): deleting the owner leaves it for the guests, the way a life
        // event outlives the last of its people. Judged by the list rather
        // than by the `contact` column.
        if (item.kind == Kind.ACTIVITY) return nobodyLeftAtActivity(item, aliveAnywhere)
        val uid = item.contact
        if (uid != null && uid.isNotBlank() && uid !in alive) return true
        if (farEndGone(item, aliveAnywhere)) return true
        return nobodyLeftAt(item, aliveAnywhere)
    }

    /**
     * Whether a relationship points at somebody who is not here any more
     * (#146).
     *
     * A relationship is read from both of its ends - that was #133 - so it is
     * left over when either of them goes, not only when the one it happens to
     * be filed under does. The server says the same about its own scan: *both
     * ends of a relationship count as a contact with state, or deleting the
     * contact that was only ever somebody else's "other" would go unseen*.
     *
     * Nor can the row be repaired into saying what it used to: the module takes
     * `other` or `other_name` and refuses both at once, so once the UID stops
     * resolving there is no name to fall back to. Removing it is the only
     * answer there is, and an orphan is how this app offers that.
     *
     * A row that does carry a name as well is left alone. The module cannot
     * produce one, but a row that arrived with both is still a row somebody can
     * read, and reading it is the point.
     */
    private fun farEndGone(item: Item, aliveAnywhere: Set<String>): Boolean {
        if (item.kind != Kind.RELATIONSHIP) return false
        val other = item.data.string("other")?.trim().orEmpty()
        if (other.isEmpty() || other in aliveAnywhere) return false
        return item.data.string("other_name").isNullOrBlank()
    }

    /**
     * Whether a life event has nobody left at it (#147).
     *
     * An event belongs to the book and names the people inside the row, so it
     * has no sheet of its own: who was there is the only way to reach it. Lose
     * the last of them and the row is reachable by its id and nothing else -
     * which is the same thing the module says by refusing to store an event
     * with an empty guest list, and by deleting an event whose last participant
     * a purge has just taken.
     *
     * Somebody written in by name is there: a name is not a reference to a card
     * and cannot go stale. Judged across books for the reason the far end of a
     * relationship is - the row is about people, and which book it sits in is
     * not something any of them chose.
     *
     * The row is offered rather than swept, unlike the mend below: an event is
     * something somebody wrote, and the one thing this screen is for is saying
     * what is about to be lost before losing it.
     */
    private fun nobodyLeftAt(item: Item, aliveAnywhere: Set<String>): Boolean {
        if (item.kind != Kind.LIFE_EVENT) return false
        return LifeEvents.participantsOf(item.data).none { stillThere(it, aliveAnywhere) }
    }

    /**
     * Whether a shared activity has nobody left at it (#59).
     *
     * The owner is one of the participants, so "nobody left" covers the owner
     * alone: an owner-only activity whose owner has gone, and a shared one
     * whose owner and guests have all gone, are both orphans. While any
     * participant is alive the row is somebody's and is not offered.
     */
    private fun nobodyLeftAtActivity(item: Item, aliveAnywhere: Set<String>): Boolean {
        val people = Participants.of(item.data, item.contact)
        // No people at all is a row with no person, not a row whose person is
        // gone: it is not offered, the way a book-scoped row is not.
        return people.isNotEmpty() && people.none { it in aliveAnywhere }
    }

    private fun stillThere(p: LifeEvents.Participant, alive: Set<String>): Boolean {
        val uid = p.contact?.trim().orEmpty()
        return uid.isEmpty() || uid in alive
    }

    /**
     * What a row that names somebody who is gone should say instead, or null
     * when it has nothing to take out (#147).
     *
     * A life event's guest list and a journal entry's mentions are references
     * like any other, and the module counts them: a UID deleted from CardDAV
     * leaves them pointing at nothing, and `orphans/scan` reports the book as
     * holding state for a contact that is not there. The phone cannot see any
     * of it - both screens drop a UID that resolves to nobody - so a book could
     * read as clean on the phone and dirty on the server for ever, with no way
     * from here to tidy it.
     *
     * Unlike an orphan this is mended rather than offered, and the two part
     * company for the reason the module gives when its purge does the same:
     *
     * - A life event that still has somebody at it stays, with one fewer name.
     *   The wedding happened and the guest list is now shorter.
     * - A journal entry needs nobody at all. Losing a mention loses the link to
     *   that contact's timeline and nothing else: the entry is somebody's
     *   writing about a day, and deleting it because the person it named is
     *   gone would be destroying a diary to tidy up an index.
     *
     * Nothing anybody can read changes, which is why this needs no asking: the
     * name was never on the screen to begin with. An event with nobody left at
     * it is not mended into an empty guest list the module would refuse - it is
     * an orphan, and [isOrphan] says so.
     *
     * Returns the field to write, not the whole row: a row with a queued create
     * carries its input to the server, and merging the phone's own bookkeeping
     * into that input would send fields the module never gave.
     */
    fun mend(item: Item, alive: Set<String>): JsonValue.Obj? {
        if (alive.isEmpty()) return null
        return when (item.kind) {
            Kind.LIFE_EVENT -> {
                val all = LifeEvents.participantsOf(item.data)
                val left = all.filter { stillThere(it, alive) }
                // Nobody left is the orphan's case, not this one.
                if (left.size == all.size || left.isEmpty()) null
                else jsonObj("participants" to LifeEvents.participantsJson(left))
            }
            Kind.JOURNAL_ENTRY -> {
                val all = Journal.mentionsOf(item.data)
                val left = all.filter { it in alive }
                if (left.size == all.size) null else jsonObj("mentions" to left)
            }
            Kind.ACTIVITY -> {
                // Only the guests are taken out: the owner is the row's
                // `contact` and stays even when gone, which is when the row is
                // an orphan and [isOrphan] says so (#59). Nothing to take out,
                // or nobody left at all, is the same no-mend as a life event.
                val all = Participants.guests(item.data, item.contact)
                val left = all.filter { it in alive }
                val ownerAlive = item.contact?.let { it in alive } == true
                if (left.size == all.size || (left.isEmpty() && !ownerAlive)) null
                else jsonObj(Participants.FIELD to Participants.list(item.contact, left))
            }
            else -> null
        }
    }

    /** The rows to show: everything that still has its person. */
    fun owned(items: List<Item>, alive: Set<String>, aliveAnywhere: Set<String>): List<Item> =
        items.filterNot { isOrphan(it, alive, aliveAnywhere) }

    /** The rows to offer to remove. */
    fun of(items: List<Item>, alive: Set<String>, aliveAnywhere: Set<String>): List<Item> =
        items.filter { isOrphan(it, alive, aliveAnywhere) }
}
