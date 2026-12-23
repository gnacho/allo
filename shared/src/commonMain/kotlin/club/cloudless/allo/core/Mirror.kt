package club.cloudless.allo.core

/**
 * What the phone's own address book should hold, and what has to change for it
 * to hold it.
 *
 * The app's cards live in its own database and are invisible to the dialer,
 * which is where somebody actually looks somebody up. This works out the rows
 * that would make them visible, as a plan the Android side applies - and it is
 * here, in common code, because the interesting part is the deciding and the
 * deciding is exactly what a test can check. The Android side is left with
 * nothing but a batch of writes.
 *
 * One direction only. Nothing read from the phone's address book comes back
 * through here; that is the importer's job, once, on request. A mirror that
 * also wrote back would need a rule for both sides changing at once, and a
 * wrong rule there is visible to every app on the phone.
 */
object Mirror {

    /** A number or an address, with the kind of thing it is. */
    data class Row(val value: String, val type: String?)

    /**
     * A postal address in the seven fields `ADR` keeps it in, with the kind of
     * address it is.
     *
     * In parts rather than as one line, because the address book has the same
     * seven fields and the Contacts app shows them apart - a whole address in
     * the street field reads as a street in every other app on the phone.
     * [readable] is the one line, which the provider wants as well.
     */
    data class Postal(val parts: List<String>, val type: String?) {
        val readable: String get() = parts.map { it.trim() }.filter { it.isNotBlank() }.joinToString(", ")
    }

    /**
     * One person as the address book wants them.
     *
     * [fingerprint] is what decides whether anything is written at all. Not an
     * etag: the server's etag changes when a note or a reminder changes, and
     * none of that reaches the address book, so syncing would rewrite every
     * card for nothing. Rewriting is not free - it moves the contact's
     * last-updated stamp, which tells every other app on the phone that the
     * person changed when they did not.
     */
    data class Card(
        val uid: String,
        val displayName: String,
        val given: String?,
        val family: String?,
        val phones: List<Row>,
        val emails: List<Row>,
        val birthday: String?,
        val organization: String?,
        val note: String?,
        // Mirrored since #204. The phone's own address book holds all three,
        // the importer reads them out of it, and until this the app kept them
        // and wrote back a person without them - so the Contacts app showed
        // Allo's copy of somebody missing the street Allo had taken from it.
        val addresses: List<Postal>,
        val websites: List<String>,
        val nickname: String?,
    ) {
        val fingerprint: String
            get() = buildString {
                append(displayName).append('\u0001')
                append(given.orEmpty()).append('\u0001').append(family.orEmpty()).append('\u0001')
                phones.forEach { append(it.value).append('\u0002').append(it.type.orEmpty()).append('\u0003') }
                append('\u0001')
                emails.forEach { append(it.value).append('\u0002').append(it.type.orEmpty()).append('\u0003') }
                append('\u0001')
                append(birthday.orEmpty()).append('\u0001')
                append(organization.orEmpty()).append('\u0001')
                append(note.orEmpty()).append('\u0001')
                // In here as well as written, which is the quiet half: a field
                // left out of the fingerprint is a field that reaches the
                // phone on the day a card happens to change for another
                // reason, and never otherwise.
                addresses.forEach { a -> a.parts.forEach { append(it).append('\u0002') }; append(a.type.orEmpty()).append('\u0003') }
                append('\u0001')
                websites.forEach { append(it).append('\u0003') }
                append('\u0001')
                append(nickname.orEmpty())
            }
    }

    /**
     * The card a vCard should become, or null when it should not appear in the
     * address book at all.
     *
     * Nothing without a UID: the UID is how a card is found again next time,
     * and a row the mirror cannot find again is a row it can only duplicate.
     * No groups either - a group is a list of people, and filing it as a
     * person puts "Family" in the dialer between two actual humans.
     *
     * Somebody with no name and no way of reaching them is skipped as well,
     * for the same reason the importer skips them: they are a leftover row of
     * some account rather than a person.
     */
    /**
     * Whether a name's parts spell out the name itself.
     *
     * Android does not keep `StructuredName.DISPLAY_NAME` as it is handed
     * over: when the parts are there too, the provider builds the display name
     * out of them and the one that was asked for is dropped. Measured on a
     * device (#246): a card reading `FN:Dona Carmen` with `N:Ruiz;Carmen;;;`
     * arrived in the address book as **Carmen Ruiz**, and that is then what
     * the dialer says when she rings - a name nobody ever wrote here. The same
     * happened to `FN:Lord Byron` with `N:Byron;George;;Lord;`, who became
     * George Byron everywhere on the phone.
     *
     * So the parts are sent only when they say the same thing as the name.
     * When they do they are worth having: `Mary Somerville A` is split `Mary
     * Somerville` / `A` on her card, and letting the provider guess would make
     * it `Mary` / `Somerville A`, which is wrong in the Contacts app and wrong
     * in the order it sorts her into. When they disagree the name wins and the
     * provider does the splitting, which is a guess about the parts but never
     * a guess about the name.
     *
     * Both orders count as agreement. Name order is not the same everywhere -
     * Android keeps a `FULL_NAME_STYLE` precisely for that - and a card
     * written family-name-first is not a card whose parts should be thrown
     * away.
     *
     * A card with no `FN` keeps its parts: there is nothing for them to
     * disagree with, and they are the only name the person has here.
     */
    private fun partsSayTheSameName(name: String, given: String?, middle: String?, family: String?): Boolean {
        val n = name.trim()
        if (n.isBlank()) return true
        val spellings = listOf(
            listOf(given, middle, family),
            listOf(family, given, middle),
        )
        return spellings.any { order ->
            order.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.joinToString(" ") == n
        }
    }

    fun card(vcard: String): Card? {
        val v = runCatching { VCard.parse(vcard) }.getOrNull() ?: return null
        if (v.isGroup) return null
        val uid = v.uid?.takeIf { it.isNotBlank() } ?: return null
        val name = v.formattedName
        val phones = v.all("TEL").map { Row(clean(it.value).removePrefix("tel:"), pick(it.types, PHONE_TYPES)) }
            .filter { it.value.isNotBlank() }
        val emails = v.all("EMAIL").map { Row(clean(it.value), pick(it.types, MAIL_TYPES)) }
            .filter { it.value.isNotBlank() }
        if (name.isBlank() && phones.isEmpty() && emails.isEmpty()) return null
        val n = v.first("N")?.value?.split(';')
        val given = n?.getOrNull(1)?.takeIf { it.isNotBlank() }
        val family = n?.getOrNull(0)?.takeIf { it.isNotBlank() }
        // The provider rebuilds the display name out of the parts and throws
        // away the one it was given, so they only travel when they agree with
        // it (#246).
        val parts = partsSayTheSameName(name, given, n?.getOrNull(2)?.takeIf { it.isNotBlank() }, family)
        return Card(
            uid = uid,
            displayName = name,
            given = given.takeIf { parts },
            family = family.takeIf { parts },
            phones = phones,
            emails = emails,
            // Written back as the ISO string rather than as parts: the address
            // book stores it as text, and a birthday with no year is a real
            // thing that must survive the trip.
            birthday = v.first("BDAY")?.value?.takeIf { it.isNotBlank() },
            organization = v.organization,
            note = v.note?.takeIf { it.isNotBlank() },
            addresses = v.all("ADR").map { Postal(VCard.splitStructured(it.value).map(::clean), pick(it.types, POSTAL_TYPES)) }
                .filter { it.readable.isNotBlank() },
            websites = v.websites.map(::clean).filter { it.isNotBlank() },
            nickname = v.nickname?.takeIf { it.isNotBlank() },
        )
    }

    /** What to add, what to rewrite, and what to take out. */
    data class Plan(val add: List<Card>, val update: List<Card>, val remove: List<String>) {
        val isEmpty: Boolean get() = add.isEmpty() && update.isEmpty() && remove.isEmpty()
        val size: Int get() = add.size + update.size + remove.size
    }

    /**
     * The difference between what the app holds and what the address book
     * already shows, given the fingerprints of the rows written last time.
     *
     * Deletions are included on purpose: it is a mirror, and somebody removed
     * from the address book in the app who stays in the dialer forever is the
     * kind of thing that makes people stop trusting a sync. They are only ever
     * rows this app wrote, under its own account - nothing else is touched.
     *
     * Two cards with the same UID would mean writing the same person twice, so
     * the first wins and the rest are dropped rather than duplicated.
     */
    fun plan(wanted: List<Card>, mirrored: Map<String, String>): Plan {
        val add = mutableListOf<Card>()
        val update = mutableListOf<Card>()
        val seen = HashSet<String>()
        for (c in wanted) {
            if (!seen.add(c.uid)) continue
            val had = mirrored[c.uid]
            when {
                had == null -> add += c
                had != c.fingerprint -> update += c
            }
        }
        return Plan(add, update, mirrored.keys.filter { it !in seen }.sorted())
    }

    private val PHONE_TYPES = listOf("cell", "mobile", "home", "work", "fax", "pager")
    private val MAIL_TYPES = listOf("home", "work")
    private val POSTAL_TYPES = listOf("home", "work")

    /**
     * The first kind the address book understands, or none.
     *
     * None rather than a guess: Android's "other" is a real choice somebody
     * sees, and labelling a number nobody labelled is inventing information.
     */
    private fun pick(types: List<String>, known: List<String>): String? =
        types.firstOrNull { it in known }

    private fun clean(s: String) = s.trim()
}
