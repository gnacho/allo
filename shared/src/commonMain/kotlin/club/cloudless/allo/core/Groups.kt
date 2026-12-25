package club.cloudless.allo.core

/**
 * The groups somebody is in, read from and written to the card's own
 * `CATEGORIES` (#337).
 *
 * Other CardDAV clients and the web contacts app already sort people into
 * family, work and friends with this property, so the groups live on the card
 * rather than in a table of this app's: whoever sorted their address book
 * elsewhere finds the same groups here, and a group added here is seen there.
 *
 * Two names that differ only in capitals are one group - `Family` on a card
 * written by one client and `family` on a card written by another are the same
 * people to filter by - but each card keeps the spelling it was written with.
 * Rewriting somebody's `family` to `Family` because another card said so would
 * change a card nobody edited.
 */
object Groups {
    const val PROPERTY = "CATEGORIES"

    /**
     * The groups on [card], in the order they were written, each once.
     *
     * Every `CATEGORIES` line is read, not the first: the standard allows more
     * than one and some clients write one line per group. Blank items - a
     * trailing comma, `CATEGORIES:` with nothing after it - are not a group.
     */
    fun of(card: VCard): List<String> =
        tidy(card.all(PROPERTY).flatMap { VCard.splitList(it.value) })

    /** The name two spellings of one group share. */
    fun key(name: String): String = name.trim().lowercase()

    fun same(a: String, b: String): Boolean = key(a) == key(b)

    /** Whether [card] is in [group], however either spells it. */
    fun has(card: VCard, group: String): Boolean = of(card).any { same(it, group) }

    /**
     * The card with exactly [groups] on it.
     *
     * A card already holding those groups, spelt the same and in the same
     * order, is left alone: a sheet saved without changing its groups must not
     * fold a card's two `CATEGORIES` lines into one or re-escape them, which
     * would be a write to the server about nothing. Otherwise every line is
     * replaced by one, where the first one was. None removes the property.
     */
    fun put(card: VCard, groups: List<String>): VCard =
        if (!differs(card, groups)) card else card.setList(PROPERTY, tidy(groups))

    /**
     * Whether writing [groups] would change [card] at all. Asked before an
     * edit is made, because an edit rewrites the whole card and marks it to be
     * sent, and a card sent for nothing is a card another client sees change.
     */
    fun differs(card: VCard, groups: List<String>): Boolean = tidy(groups) != of(card)

    /**
     * Every group in [cards], once each, for a row of filters or a list of
     * suggestions. The first spelling met is the one shown; ordered by name.
     */
    fun inBook(cards: List<VCard>): List<String> =
        tidy(cards.flatMap(::of)).sortedWith(compareBy({ key(it) }, { it }))

    /** Trimmed, blanks dropped, and one spelling per group - the first. */
    private fun tidy(names: List<String>): List<String> {
        val kept = mutableListOf<String>()
        for (raw in names) {
            val name = raw.trim()
            if (name.isEmpty()) continue
            if (kept.none { same(it, name) }) kept.add(name)
        }
        return kept
    }
}
