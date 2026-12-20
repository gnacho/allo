package dev.ocrm.core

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
}
