package club.cloudless.allo.core

/**
 * The relationship catalogue, and the rules a row has to satisfy before it is
 * worth queueing.
 *
 * Both are copies of the server's, which needs saying out loud. The server
 * keeps the catalogue in Go rather than in a table because `type` holds a slug
 * and not a foreign key, and it **refuses** a slug it does not know. A phone
 * writes while offline, so it cannot ask first: either it knows the catalogue
 * or it writes rows that come back rejected. And a rejected create is not
 * parked for later, it is deleted ([PrmSync.push] drops the row on any status
 * under 500 that is not a 404), so the cost of guessing is the user's typing.
 *
 * The same goes for the other rules. They are checked here, before the row
 * exists, rather than discovered a sync later.
 *
 * What a copy cannot do is notice that the original moved, so that is checked
 * outside the code: `tools/check-relationship-catalogue.py` compares the table
 * below with the server's on every pull request. Adding a type here without
 * adding it there - or the other way round - fails the build rather than
 * reaching somebody's phone, which is the only way a drift here would ever be
 * found: a wrong inverse is not an error, it is a cousin shown as a sibling.
 */
object Relationships {
    /**
     * One entry: the slug stored in `type`, the slug the same row reads as
     * from the other end, and the group a picker orders by.
     *
     * A type whose [inverse] is its own [slug] is symmetric - "sibling" reads
     * the same from both ends - and there is no flag for it so that the rule
     * lives in one place, exactly as on the server.
     */
    data class Type(val slug: String, val inverse: String, val group: String)

    const val FAMILY = "family"
    const val ROMANTIC = "romantic"
    const val FRIENDSHIP = "friendship"
    const val WORK = "work"
    const val OTHER = "other"

    /** The order the server sorts its answer by, so a picker reads the same. */
    val groups = listOf(FAMILY, ROMANTIC, FRIENDSHIP, WORK, OTHER)

    /**
     * Sorted by group and then by slug, which is how `GET relationship-types`
     * answers. Kept in that order here too so that a screen built from this
     * list and a screen built from the server's would agree.
     */
    val catalogue: List<Type> = listOf(
        Type("child", "parent", FAMILY),
        Type("cousin", "cousin", FAMILY),
        Type("godchild", "godparent", FAMILY),
        Type("godparent", "godchild", FAMILY),
        Type("grandchild", "grandparent", FAMILY),
        Type("grandparent", "grandchild", FAMILY),
        Type("nephew_niece", "uncle_aunt", FAMILY),
        Type("parent", "child", FAMILY),
        Type("sibling", "sibling", FAMILY),
        Type("uncle_aunt", "nephew_niece", FAMILY),

        Type("ex_spouse", "ex_spouse", ROMANTIC),
        Type("partner", "partner", ROMANTIC),
        Type("spouse", "spouse", ROMANTIC),

        Type("best_friend", "best_friend", FRIENDSHIP),
        Type("friend", "friend", FRIENDSHIP),

        Type("boss", "subordinate", WORK),
        Type("colleague", "colleague", WORK),
        Type("mentee", "mentor", WORK),
        Type("mentor", "mentee", WORK),
        Type("subordinate", "boss", WORK),

        Type("neighbour", "neighbour", OTHER),
        Type("student", "teacher", OTHER),
        Type("teacher", "student", OTHER),
    )

    private val bySlug = catalogue.associateBy { it.slug }

    fun type(slug: String?): Type? = bySlug[slug?.trim()]

    /**
     * The slug a row reads as from the other end. An unknown slug comes back
     * unchanged: it can only come from a row written by a newer server, and
     * showing it as it is beats hiding the relationship.
     */
    fun inverseOf(slug: String): String = bySlug[slug]?.inverse ?: slug

    /** True for a row this phone turned round rather than read as stored. */
    fun isFlipped(data: JsonValue.Obj): Boolean = data.bool("reverse") == true

    /**
     * The same row read from its other end: the two ends swap, the type turns
     * into its inverse, and `reverse` says it is being read backwards.
     *
     * This is the server's own `flip()` (`store/relationships.go`) written
     * again here, down to dropping `other_name`: the far end of a flipped row
     * is by definition a contact, since a free-text name has no sheet to read
     * the row from. The server does the same work in `ListRelationships`,
     * which the phone does not use - it reads the change feed, and that hands
     * over rows exactly as stored, "the client ... renders both ends itself".
     *
     * The ids are left alone on purpose. A flipped row is not a second row: it
     * is one server row seen from the other side, so editing or deleting it
     * has to reach the same `server_id`, and deleting from either end removes
     * the relationship for both.
     */
    fun flip(item: Item): Item {
        val d = item.data
        val fields = LinkedHashMap(d.fields)
        val far = d.string("other")
        if (item.contact != null) fields["other"] = JsonValue.Str(item.contact) else fields.remove("other")
        fields.remove("other_name")
        fields["type"] = JsonValue.Str(inverseOf(d.string("type").orEmpty()))
        fields["contact"] = far?.let(JsonValue::Str) ?: JsonValue.Null
        fields["reverse"] = JsonValue.Bool(!isFlipped(d))
        return item.copy(contact = far, data = JsonValue.Obj(fields))
    }

    /**
     * The input for an edit of an existing row.
     *
     * Only the type and the note are in it, because those are the only columns
     * the server's PUT writes (`UpdateRelationship`). Sending the ends back
     * would move them on the phone and leave the server where it was, which is
     * a disagreement that only shows up on another device.
     *
     * On a [flipped] row the type goes out in the **stored** direction, the
     * inverse of the one on screen: the phone holds one row for the pair, and
     * writing the screen's direction into it would turn the relationship round
     * for the other person.
     *
     * The note is always present, empty included, so that clearing it clears
     * it: a key left out of a merge keeps the old value.
     */
    fun edit(type: String, note: String, flipped: Boolean): JsonValue.Obj = jsonObj(
        "type" to (type.trim().let { if (flipped) inverseOf(it) else it }),
        "note" to note.trim(),
    )

    /** What is wrong with a row, named so a screen can say which. */
    enum class Problem { UNKNOWN_TYPE, NO_OTHER_END, BOTH_ENDS, SELF, DUPLICATE }

    /** The part of an existing row the duplicate rule looks at. */
    data class Existing(val other: String?, val type: String)

    /**
     * Null when the server would accept this row.
     *
     * [existing] are the relationships already recorded for [contact]. Only
     * the ones that point at a contact can collide: two rows to the same free
     * text name are two different people as far as anyone can tell, and the
     * server's unique index agrees, since `other_contact` is null for both.
     */
    fun check(
        type: String,
        other: String?,
        otherName: String?,
        contact: String,
        existing: List<Existing> = emptyList(),
    ): Problem? {
        val uid = other?.trim().orEmpty()
        val name = otherName?.trim().orEmpty()
        return when {
            bySlug[type.trim()] == null -> Problem.UNKNOWN_TYPE
            uid.isEmpty() && name.isEmpty() -> Problem.NO_OTHER_END
            uid.isNotEmpty() && name.isNotEmpty() -> Problem.BOTH_ENDS
            uid == contact -> Problem.SELF
            uid.isNotEmpty() && existing.any { it.other == uid && it.type == type.trim() } -> Problem.DUPLICATE
            else -> null
        }
    }

    /**
     * The input the API takes.
     *
     * A field that is not used is **left out**, not sent as null, which is
     * what the web app does and the one reading of "exactly one of the two"
     * that needs no agreement about what a null means on the way in.
     */
    fun input(type: String, other: String?, otherName: String?, note: String): JsonValue.Obj {
        val uid = other?.trim().orEmpty()
        val raw = jsonObj(
            "type" to type.trim(),
            "other" to uid.ifEmpty { null },
            "other_name" to if (uid.isEmpty()) otherName?.trim()?.ifEmpty { null } else null,
            "note" to note.trim().ifEmpty { null },
        )
        return JsonValue.Obj(raw.fields.filterValues { it != JsonValue.Null })
    }

    /**
     * Who a relationship row is about, as far as this phone can tell.
     *
     * The other end is named either by UID, when that person has a contact
     * sheet, or by free text when they do not. A UID is resolved against the
     * address book when the row is read, and that resolution can come back with
     * nothing for three reasons: the contact was deleted, it lives in another
     * address book, or this phone has not synced it yet.
     *
     * Those three are **indistinguishable here**, and no amount of care makes
     * them distinguishable: a deleted contact keeps its row only until the
     * deletion reaches the server, at which point `ContactSync` drops the
     * tombstone, so there is no name left to tell a deletion from an absence.
     * Hence one answer for all three, saying what is true - this phone cannot
     * name them - rather than guessing which of the three happened.
     */
    sealed interface OtherEnd {
        /** Somebody this phone can name: a resolved UID, or a free text name. */
        data class Named(val name: String) : OtherEnd

        /**
         * A UID that resolves to nobody. The row is still about a person, and
         * saying so is the point: dropping to the relationship type alone makes
         * a sibling read as if the sibling were the subject.
         */
        data object Unnamed : OtherEnd

        /** Neither end recorded. The server refuses this, so only a broken row arrives here. */
        data object Missing : OtherEnd
    }

    /**
     * Resolve [data]'s other end with [nameOf], the address book lookup.
     *
     * Free text wins over an unresolvable UID rather than being ignored: the
     * server refuses a row carrying both, but a row that somehow has both says
     * more with the name than without it.
     */
    fun otherEnd(data: JsonValue.Obj, nameOf: (String) -> String?): OtherEnd {
        val uid = data.string("other")?.trim().orEmpty()
        val resolved = if (uid.isEmpty()) "" else nameOf(uid)?.trim().orEmpty()
        if (resolved.isNotEmpty()) return OtherEnd.Named(resolved)
        val free = data.string("other_name")?.trim().orEmpty()
        if (free.isNotEmpty()) return OtherEnd.Named(free)
        return if (uid.isNotEmpty()) OtherEnd.Unnamed else OtherEnd.Missing
    }
}
