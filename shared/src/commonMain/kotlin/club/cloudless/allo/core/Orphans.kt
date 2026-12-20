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
     */
    fun isOrphan(item: Item, alive: Set<String>): Boolean {
        if (alive.isEmpty()) return false
        val uid = item.contact
        return uid != null && uid.isNotBlank() && uid !in alive
    }

    /** The rows to show: everything that still has its person. */
    fun owned(items: List<Item>, alive: Set<String>): List<Item> = items.filterNot { isOrphan(it, alive) }

    /** The rows to offer to remove. */
    fun of(items: List<Item>, alive: Set<String>): List<Item> = items.filter { isOrphan(it, alive) }
}
