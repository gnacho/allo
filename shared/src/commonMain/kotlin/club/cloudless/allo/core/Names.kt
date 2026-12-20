package club.cloudless.allo.core

/**
 * Reading a name the way somebody types it.
 *
 * On a phone keyboard, `jose` is how José gets typed, and `munoz` is how Muñoz
 * gets typed. Until #76 neither found anybody: the database searched the raw
 * name with `LIKE`, which folds case for ASCII and nothing else, and the three
 * person pickers each had their own `lowercase().contains()` with no folding
 * at all. Four places, one rule, and the rule was wrong in all four.
 *
 * The folding itself is not new - `sort_key` has held the folded name since
 * the beginning, so that Álvaro sorts next to Alba rather than after Zoe. It
 * is here now so that the search can use the same answer the sort does, and so
 * that there is one place to add a letter to.
 */
object Names {
    /**
     * The form used for sorting and for matching: lower case, without accents.
     *
     * Deliberately the same mapping that has always been written into
     * `sort_key`. Changing it would not be a bug fix but a rewrite of every
     * stored sort key, and rows written by an older build would quietly sort
     * and match differently from new ones.
     */
    fun fold(name: String): String = buildString {
        for (ch in name.lowercase()) append(FOLD[ch] ?: ch)
    }

    /** Whether [name] contains [query], with both read the same way. */
    fun matches(query: String, name: String): Boolean {
        val q = fold(query.trim())
        return q.isEmpty() || fold(name).contains(q)
    }

    /**
     * The people a search box should offer, in the order they were given.
     *
     * An empty query matches everybody, because a picker that shows nothing
     * until something is typed hides the short address book it was opened for.
     */
    fun <T> search(query: String, people: List<T>, limit: Int = Int.MAX_VALUE, name: (T) -> String): List<T> {
        val q = fold(query.trim())
        return people.asSequence()
            .filter { q.isEmpty() || fold(name(it)).contains(q) }
            .take(limit)
            .toList()
    }

    private val FOLD = mapOf(
        'á' to 'a', 'à' to 'a', 'ä' to 'a', 'â' to 'a', 'ã' to 'a', 'å' to 'a',
        'é' to 'e', 'è' to 'e', 'ë' to 'e', 'ê' to 'e',
        'í' to 'i', 'ì' to 'i', 'ï' to 'i', 'î' to 'i',
        'ó' to 'o', 'ò' to 'o', 'ö' to 'o', 'ô' to 'o', 'õ' to 'o',
        'ú' to 'u', 'ù' to 'u', 'ü' to 'u', 'û' to 'u',
        'ñ' to 'n', 'ç' to 'c',
    )
}
