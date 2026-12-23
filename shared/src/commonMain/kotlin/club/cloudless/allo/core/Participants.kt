package club.cloudless.allo.core

/**
 * The people an activity names, and the rules for reading and writing them.
 *
 * An interaction (`Kind.ACTIVITY`) is one row for several people (#59): the
 * person it is filed under is its owner (`contact`), and everyone else who was
 * there is a guest. The owner is always one of the participants - the server
 * adds it - so the field is the one list that names everybody.
 *
 * A server older than ocapps v0.1.30 accepts `participants` with a 201 and
 * silently drops it, so a row read back may not carry the field at all. Reading
 * through here rather than off the field means an older row reads as its owner
 * alone, which is what it was.
 */
object Participants {
    /** The field the API uses, on input and output. */
    const val FIELD = "participants"

    /**
     * The UIDs of everybody at this activity, owner first.
     *
     * The owner is added even when the field does not name it, which is both
     * the server's own rule and the answer for a row written by an older server
     * that dropped the field.
     */
    fun of(data: JsonValue.Obj, owner: String?): Set<String> {
        val out = linkedSetOf<String>()
        owner?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        data.array(FIELD).orEmpty()
            .mapNotNull { (it as? JsonValue.Str)?.value }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { out.add(it) }
        return out
    }

    /**
     * The guests: everybody the field names besides the owner, in the order it
     * names them. An older row, or one with no guests, reads as empty.
     */
    fun guests(data: JsonValue.Obj, owner: String?): List<String> {
        val own = owner?.trim().orEmpty()
        return data.array(FIELD).orEmpty()
            .mapNotNull { (it as? JsonValue.Str)?.value }
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != own }
    }

    /** True when [uid] was at this activity. */
    fun involves(data: JsonValue.Obj, owner: String?, uid: String): Boolean = uid in of(data, owner)

    /**
     * The participant list as the API takes it: the owner first, then the
     * guests, with blanks dropped and no repeats. The owner is always on the
     * list, as the server keeps it.
     */
    fun list(owner: String?, others: List<String>): List<String> {
        val out = linkedSetOf<String>()
        owner?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        others.forEach { val t = it.trim(); if (t.isNotEmpty()) out.add(t) }
        return out.toList()
    }
}
