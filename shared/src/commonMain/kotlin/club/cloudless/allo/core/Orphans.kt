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
        val uid = item.contact
        if (uid != null && uid.isNotBlank() && uid !in alive) return true
        return farEndGone(item, aliveAnywhere)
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

    /** The rows to show: everything that still has its person. */
    fun owned(items: List<Item>, alive: Set<String>, aliveAnywhere: Set<String>): List<Item> =
        items.filterNot { isOrphan(it, alive, aliveAnywhere) }

    /** The rows to offer to remove. */
    fun of(items: List<Item>, alive: Set<String>, aliveAnywhere: Set<String>): List<Item> =
        items.filter { isOrphan(it, alive, aliveAnywhere) }
}
