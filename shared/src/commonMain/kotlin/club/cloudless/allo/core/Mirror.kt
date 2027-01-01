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
     * Two cards with the same UID are one person in two books, and they are
     * [merge]d rather than written twice - or, until #252, rather than the
     * first being kept and the rest dropped whole.
     */
    fun plan(wanted: List<Card>, mirrored: Map<String, String>): Plan {
        val add = mutableListOf<Card>()
        val update = mutableListOf<Card>()
        val seen = LinkedHashSet<String>()
        for (c in wanted.groupBy { it.uid }.values.map(::merge)) {
            seen.add(c.uid)
            val had = mirrored[c.uid]
            when {
                had == null -> add += c
                had != c.fingerprint -> update += c
            }
        }
        return Plan(add, update, mirrored.keys.filter { it !in seen }.sorted())
    }

    /**
     * Hands [cards] to [send], which writes all of them or none and answers
     * how many rows it wrote.
     *
     * A refused batch is cut in half and tried again, down to the single card
     * the provider does not want, so that card is the only one left out.
     */
    fun write(cards: List<Card>, send: (List<Card>) -> Int): Int {
        if (cards.isEmpty()) return 0
        val done = send(cards)
        if (done > 0 || cards.size == 1) return done
        val half = cards.size / 2
        return write(cards.take(half), send) + write(cards.drop(half), send)
    }

    /**
     * The one row the address book gets for a person who is in more than one
     * book.
     *
     * The mirror used to keep the first card of a UID and drop the rest, which
     * does avoid writing somebody twice and loses everything the other card
     * held. Measured on a device (#252):
     *
     * ```
     * /carddav/u/work/   FN, N, EMAIL
     * local:default/     the same, plus two numbers, two addresses,
     *                    two sites and a nickname
     * address book       name and one email
     * ```
     *
     * So the setting's own promise - "they turn up in Contacts and in the
     * dialer" - held for the half nobody switches this on for. This is the
     * same bug [Export.merge] was written to fix, one surface along, and it is
     * fixed the same way and with the importer's comparisons, so that
     * `ada@example.org` and `Ada@example.org` are one address rather than two
     * rows in the Contacts app.
     *
     * The name is the fullest rather than the first, for [Export.merge]'s
     * reason: the UID says both cards are this person, so the longer spelling
     * cannot name somebody else. The parts come from a card with that same
     * name, or from none: the provider rebuilds the display name out of them
     * (#246), so the parts of a shorter spelling would put the shorter one in
     * the dialer.
     */
    fun merge(copies: List<Card>): Card {
        copies.singleOrNull()?.let { return it }
        require(copies.isNotEmpty()) { "merge of nobody" }
        val named = copies.filter { it.displayName.isNotBlank() }.maxByOrNull { it.displayName.length }
        val parts = copies.firstOrNull {
            (it.given != null || it.family != null) && it.displayName == (named ?: it).displayName
        }
        return Card(
            uid = copies.first().uid,
            displayName = named?.displayName ?: copies.first().displayName,
            given = parts?.given,
            family = parts?.family,
            phones = copies.flatMap { it.phones }.distinctOn(Import::sameNumber),
            emails = copies.flatMap { it.emails }.distinctOn(Import::sameEmail),
            birthday = copies.firstNotNullOfOrNull { it.birthday },
            organization = copies.firstNotNullOfOrNull { it.organization?.takeIf(String::isNotBlank) },
            // Both, like the export: two notes are two things somebody wrote,
            // and the address book shows a note whole.
            note = copies.mapNotNull { it.note?.takeIf(String::isNotBlank) }.distinct()
                .takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
            addresses = copies.flatMap { it.addresses }.distinctOn(Postal::readable, Import::sameAddress),
            websites = copies.flatMap { it.websites }.distinctOn({ it }, Import::sameWebsite),
            nickname = copies.firstNotNullOfOrNull { it.nickname?.takeIf(String::isNotBlank) },
        )
    }

    /**
     * The rows without the ones that are the same thing written twice.
     *
     * [Export.merge] has the same helper over plain strings; here a row is a
     * value and the kind of thing it is. The first spelling of the value is
     * kept, as there, but a kind from a later copy fills in a blank one: a
     * number labelled `cell` on one card and bare on the other is one number,
     * and `cell` is something somebody wrote about this person rather than a
     * guess, while the blank is what makes the Contacts app say nothing.
     */
    private fun List<Row>.distinctOn(same: (String, String) -> Boolean): List<Row> {
        val kept = mutableListOf<Row>()
        for (one in this) {
            if (one.value.isBlank()) continue
            val at = kept.indexOfFirst { same(it.value, one.value) }
            when {
                at < 0 -> kept.add(one)
                kept[at].type == null && one.type != null -> kept[at] = kept[at].copy(type = one.type)
            }
        }
        return kept
    }

    private fun <T> List<T>.distinctOn(text: (T) -> String, same: (String, String) -> Boolean): List<T> {
        val kept = mutableListOf<T>()
        for (one in this) {
            val value = text(one)
            if (value.isBlank()) continue
            if (kept.none { same(text(it), value) }) kept.add(one)
        }
        return kept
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
