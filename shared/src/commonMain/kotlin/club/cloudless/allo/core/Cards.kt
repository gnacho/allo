package club.cloudless.allo.core

/**
 * Several cards for one person, read as the one person they are.
 *
 * A phone holds two cards for somebody whenever a book has been moved into an
 * account (#160, #254) or a backup has been restored onto a phone that has
 * neither book (#130). Nobody asked for that and no screen shows it, so every
 * question the app answers about a person has to be answered from all of their
 * cards. Keeping one of them is how a restore lost a person's number, address
 * and nickname (#256), how a rhythm and a birthday stopped existing depending
 * on which book was open (#258), and how somebody was imported from the phone
 * a second time because the card the app already had looked empty (#260).
 *
 * The rule is the same everywhere a restore's is: **only ever add**. A fold
 * that replaces is a fold that can lose the only copy of something.
 */
object Cards {
    /**
     * The properties a card may only hold one of.
     *
     * A card with two `BDAY` lines is a card no client reads straight, and a
     * second `FN` is a person with two names in every list, so for these the
     * fullest copy's answer stands rather than both being written.
     */
    private val ONCE = setOf("VERSION", "UID", "FN", "N", "BDAY", "ORG", "NOTE", "NICKNAME", "REV", "PRODID", "KIND", "ANNIVERSARY")

    /** Whether [card] already says what [p] says. */
    private fun holds(card: VCard, p: VCard.Property): Boolean {
        val name = p.name.uppercase()
        if (name in ONCE) return card.first(name) != null
        val value = VCard.unescape(p.value)
        return when (name) {
            // The same comparisons the importer uses, so that a number written
            // `+34 600 111 222` in one book and `+34600111222` in the other is
            // one number rather than two (#202).
            "TEL" -> card.phones.any { Import.sameNumber(it, value.removePrefix("tel:")) }
            "EMAIL" -> card.emails.any { Import.sameEmail(it, value) }
            "URL" -> card.websites.any { Import.sameWebsite(it, value) }
            "ADR" -> card.addresses.any {
                Import.sameAddress(it, VCard.splitStructured(p.value).map(String::trim).filter(String::isNotBlank).joinToString(", "))
            }
            // Anything else - a photo, an `X-` field some other client wrote -
            // is compared as it stands. Kept rather than dropped: a field this
            // app has no screen for is still somebody's.
            else -> card.properties.any { it.name.equals(name, true) && it.value == p.value }
        }
    }

    /**
     * The fullest of [cards], which is the one the rest are folded onto.
     *
     * By how much each says rather than by which book it is in: the book that
     * happens to be open is a thing about the screen, and picking by it is the
     * mistake #258 was.
     */
    fun fullest(cards: List<VCard>): VCard? = cards.maxByOrNull { it.properties.size }

    /**
     * One card holding everything all of [cards] said.
     *
     * Properties are carried over as they came - group, parameters and
     * escaping - so `TEL;TYPE=WORK` keeps its type, an address escaped once is
     * not escaped twice, and the photos and `X-` fields this app has no screen
     * for survive. The returned card is new: the ones passed in are left
     * alone, because callers hold on to them.
     */
    fun fold(cards: List<VCard>): VCard {
        cards.singleOrNull()?.let { return VCard.parse(it.write()) }
        require(cards.isNotEmpty()) { "fold of nobody" }
        val base = fullest(cards)!!
        val card = VCard.parse(base.write())
        for (other in cards) {
            if (other === base) continue
            for (p in other.properties) if (!holds(card, p)) card.addProperty(p)
        }
        return card
    }
}
