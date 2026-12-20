package club.cloudless.allo.core

/**
 * How often somebody is worth hearing from.
 *
 * Nobody owes their sister and a supplier the same rhythm, so this is a
 * property of the person rather than one number for the whole app. The
 * absence of a cadence is the default and means "never chase me about this
 * one", which is what keeps the attention list to the people who were put
 * there on purpose: most of an address book is the plumber.
 *
 * It is kept on the vCard rather than as a record of its own. The reasons, in
 * the order they matter:
 *
 * - It works with no server at all. A card in a local-only address book has
 *   this field exactly as a synced one does, and a record of its own would
 *   have meant a new collection on the server and a cadence that does nothing
 *   until that server is deployed.
 * - Nothing in the sync engine had to change: a card is pushed when it is
 *   dirty, with `If-Match` and a 412 path that already exists.
 * - A client that does not know the field keeps it anyway. Verified in both
 *   directions: this app's parser holds every property it read and writes it
 *   back, and the web contacts app puts what it does not model into
 *   `unrecognized` and writes that back on save.
 *
 * The lengths are deliberately round. A month is 30 days and a quarter is 91,
 * because this answers "has it been too long" and nobody means "exactly one
 * calendar month" when they say monthly.
 */
enum class Cadence(val wire: String, val days: Int) {
    WEEKLY("weekly", 7),
    MONTHLY("monthly", 30),
    QUARTERLY("quarterly", 91),
    YEARLY("yearly", 365),
    ;

    companion object {
        /** The vCard property the cadence is written to. */
        const val PROPERTY = "X-ALLO-CADENCE"

        /**
         * The cadence written on a card, or null when there is none.
         *
         * A value this version does not know reads as null rather than as an
         * error. The field is on cards that travel between clients and
         * versions, and refusing to show a contact because of one unreadable
         * line would be a worse answer than not chasing them.
         */
        fun of(card: VCard): Cadence? {
            val raw = card.first(PROPERTY)?.value?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == raw }
        }

        /**
         * The card with [cadence] on it, or with the field gone when it is
         * null.
         *
         * Clearing writes nothing rather than an empty line: one
         * representation of "not set" is enough, and a client reading
         * `X-ALLO-CADENCE:` would have to guess what it meant.
         */
        fun put(card: VCard, cadence: Cadence?): VCard =
            if (cadence == null) card.set(PROPERTY) else card.set(PROPERTY, cadence.wire)
    }
}
