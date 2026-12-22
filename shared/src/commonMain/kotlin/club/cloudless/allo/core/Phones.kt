package club.cloudless.allo.core

/**
 * Phone numbers as somebody searching thinks of them, rather than as they
 * happen to be punctuated (#184).
 *
 * Measured over real SQLite before this existed: a card holding
 * `+34 600 111 222` was found by typing `600 111 222` and by nothing else -
 * not `600111222`, not `+34600111222` - while a card holding `+34600333444`
 * was the other way round. The search box promises "Search people, phones,
 * emails…", and the rule it actually followed was "type it character for
 * character the way it happens to sit in the card". Nobody knows how a number
 * they did not type themselves is stored.
 *
 * This is the same idea [Names.fold] already applies to names: compare what
 * both sides mean rather than how they are written. There, the folded name
 * lives in `sort_key`; here the stored side is folded in the query itself,
 * with `replace()`, because no column has to exist for it and the separators
 * are all the folding there is.
 */
object Phones {
    /**
     * Separators, not characters. These are the ones address books put inside
     * numbers; `+` is handled with them because a country code is a country
     * code whether or not it is written with one.
     */
    private const val SEPARATORS = " \u00a0-()./+"

    /**
     * Below this, the digits are left to the plain text match, which already
     * finds them. Short numbers - `112`, a four digit extension - carry no
     * separators, so there is nothing for this to fold, and matching three
     * digits against a card with its separators taken out finds halves of
     * UIDs and timestamps instead of people.
     */
    private const val ENOUGH = 6

    /**
     * The digits of a query that is somebody typing a phone number, or `""`
     * when it is not one.
     *
     * A query with a letter in it is not a phone number, and must not be
     * treated as one: `ada@example.com` has to keep being matched as the text
     * it is.
     */
    fun digitsTyped(query: String): String {
        val typed = query.trim()
        if (typed.isEmpty()) return ""
        if (typed.any { !it.isDigit() && it !in SEPARATORS }) return ""
        val digits = typed.filter { it.isDigit() }
        // `0034…` and `+34…` are the same country code written two ways, and
        // the stored side keeps whichever one it was given.
        val international = if (digits.startsWith("00")) digits.drop(2) else digits
        return if (international.length >= ENOUGH) international else ""
    }
}
