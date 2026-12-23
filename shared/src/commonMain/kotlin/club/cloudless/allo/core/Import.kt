package club.cloudless.allo.core

/**
 * Copying people from the phone's own address book into this app.
 *
 * The reading of the system address book is Android's business and lives in the
 * app; what is decided here is everything that can be got wrong without a
 * device being involved: whether somebody is already here, and what the phone
 * knows about them that this app does not.
 *
 * Two rules it keeps to:
 *
 * - **Nobody is matched by name.** Two people genuinely share a name - a father
 *   and a son, two Marías in the same family - and merging them would be the
 *   one mistake an import cannot undo. A number or an address is a person.
 * - **Nothing already here is overwritten.** What the app holds was put there
 *   on purpose, possibly corrected by hand; the phone's copy is only ever
 *   offered for what is missing.
 */
object Import {

    /** A value with the kind of value it is (`cell`, `home`, `work`…). */
    data class Entry(val value: String, val type: String? = null)

    /**
     * A postal address as `ADR` holds it: seven fields, most of them usually
     * empty, plus the kind of address it is.
     *
     * Kept in parts rather than as the one line the phone also offers, because
     * every other client reading the card reads the parts - a street in the
     * locality field is a card that looks right here and wrong everywhere
     * else. [readable] is for comparing against what a card already has, which
     * is all this app ever does with the one-line form.
     */
    data class Address(val parts: List<String>, val type: String? = null) {
        val readable: String get() = parts.map { it.trim() }.filter { it.isNotBlank() }.joinToString(", ")
    }

    /** A person as the phone's address book has them. */
    data class Person(
        /** The provider's own key, so a pick on screen survives a redraw. */
        val id: String,
        val name: String,
        val phones: List<Entry> = emptyList(),
        val emails: List<Entry> = emptyList(),
        val birthday: Triple<Int?, Int, Int>? = null,
        val organization: String? = null,
        val note: String? = null,
        // Read since #202. The app shows all three on a person's sheet, writes
        // them into the archive and finds people by them, and the importer was
        // the one place that did not look - while telling somebody, by name,
        // that their card already had everything the phone knew.
        val addresses: List<Address> = emptyList(),
        val websites: List<Entry> = emptyList(),
        val nickname: String? = null,
        /**
         * Read since #304. The phone's event table was asked for from the
         * start, and every row in it that was not a birthday was dropped -
         * correctly, because importing a wedding as a birthday congratulates
         * somebody on the wrong day - while the screen told whoever was
         * importing that the card already had everything the phone knew.
         */
        val occasions: List<Occasion> = emptyList(),
    )

    /**
     * A date that is not a birthday: a wedding, or whatever somebody typed.
     *
     * The phone keeps all of them in one table and tells them apart by a type,
     * and this app keeps the non-birthday ones as rows of their own rather
     * than on the card - there is no `ANNIVERSARY` in what it writes. So this
     * is the one thing an import brings in that is not a card field, which is
     * why it is a kind of its own here and why [apply] does not touch it.
     *
     * [kind] is the app's own slug (`anniversary`, `custom`), not the phone's
     * number, because the slug is what the rest of the app reads: the form
     * offers those four, `Titles` names a row by them when the label is blank,
     * and the reminders announce them. [label] is only what the phone had for
     * a date somebody named themselves; blank is a date named by its kind,
     * which is what every screen falls back to anyway.
     */
    data class Occasion(
        val kind: String,
        val year: Int?,
        val month: Int,
        val day: Int,
        val label: String = "",
    )

    /** A card this app already has, to compare against. */
    data class Known(val uid: String, val card: VCard, val occasions: List<Occasion> = emptyList())

    /**
     * What importing one person would do.
     *
     * Either a new card ([match] is null) or an offer to complete one that is
     * already here, in which case the lists hold only what is missing.
     */
    data class Plan(
        val person: Person,
        val match: String?,
        val phones: List<Entry> = emptyList(),
        val emails: List<Entry> = emptyList(),
        val birthday: Triple<Int?, Int, Int>? = null,
        val organization: String? = null,
        val note: String? = null,
        val addresses: List<Address> = emptyList(),
        val websites: List<Entry> = emptyList(),
        val nickname: String? = null,
        /**
         * The dates the phone has and this person does not, which is the one
         * part of a plan that is not written onto the card: see [Occasion].
         */
        val occasions: List<Occasion> = emptyList(),
        /**
         * The name, when the card here is still called after its own number.
         *
         * [card] names somebody with no name in the phone after their first
         * number, deliberately, because a blank row is worse. Nothing took it
         * back when the phone later learnt who they are, and the screen said
         * that card already had everything the phone knows - about the one
         * field every screen shows (#292).
         *
         * Only ever that case. A name typed into this app is theirs, and the
         * phone spelling it differently is not a reason to take it.
         */
        val name: String? = null,
        /**
         * The match is a guess from the name alone, to be shown and not acted
         * on. See [plan] for when this happens and why it is not a merge.
         */
        val uncertain: Boolean = false,
    ) {
        val isNew: Boolean get() = match == null

        /** How many things this would add to an existing card. */
        val additions: Int
            get() = phones.size + emails.size + addresses.size + websites.size +
                (if (birthday != null) 1 else 0) +
                (if (organization != null) 1 else 0) +
                (if (note != null) 1 else 0) +
                (if (nickname != null) 1 else 0) +
                (if (name != null) 1 else 0) +
                occasions.size

        /**
         * Of those, the ones that go onto the card.
         *
         * A date is a row of its own, so a plan can have something to add and
         * nothing to write onto the card. Told apart here rather than at the
         * point of writing, so that a card is not sent back to the server
         * unchanged for the sake of a row filed beside it.
         */
        val cardAdditions: Int get() = additions - occasions.size

        /** Already here with nothing to add: importing would do nothing at all. */
        val isNoop: Boolean get() = !isNew && additions == 0

        /**
         * Whether importing everything includes this one.
         *
         * Said here once because the screen used to answer it twice and
         * disagree with itself (#290): the list opened with the guesses left
         * unticked, and the **All** button ticked them, so one tap accepted
         * every match made from a name alone and wrote onto cards that were
         * already here. A guess is shown and waits to be agreed with - the
         * name proposes and the person importing decides - and that rule is
         * worth exactly as much as the loosest place that applies it.
         */
        val offeredByDefault: Boolean get() = !isNoop && !uncertain
    }

    /**
     * What an import did, as the two different things it does.
     *
     * One number for both was wrong rather than vague (#288): somebody under
     * "Already here, missing something" is not copied, their card is completed
     * where it is, and the screen said "1 contact copied" with no new contact
     * anywhere. The screen knows the difference - it prints two headings for
     * it - so the count keeps it too.
     */
    data class Written(val created: Int = 0, val completed: Int = 0) {
        val total: Int get() = created + completed
    }

    /**
     * Two numbers as the same number.
     *
     * Written out rather than compared as strings because the same person is
     * saved as `+34 600 123 456` on the phone and `600123456` in the app, and
     * an import that treats those as two people has failed at its one job.
     * Everything that is not a digit goes, a leading international `00` goes
     * with it, and then one has to end with the other: a number stored with its
     * country code contains the same number stored without it.
     *
     * The tail has to be at least [SIGNIFICANT] digits long for that to count.
     * Short numbers are compared whole, because `112` ending `900112` is a
     * coincidence, not a person.
     */
    fun sameNumber(a: String, b: String): Boolean {
        val x = digits(a)
        val y = digits(b)
        if (x.isEmpty() || y.isEmpty()) return false
        val short = if (x.length <= y.length) x else y
        val long = if (x.length <= y.length) y else x
        return if (short.length < SIGNIFICANT) short == long else long.endsWith(short)
    }

    /** Enough digits to identify a person rather than a service. */
    const val SIGNIFICANT = 7

    private fun digits(raw: String): String {
        val only = raw.filter { it.isDigit() }
        return if (only.startsWith("00") && only.length > 2) only.drop(2) else only
    }

    /**
     * Two postal addresses as the same address.
     *
     * Compared on the letters and digits alone: the phone writes one line and
     * a card writes fields, so the same place arrives as `Plaza del Torico 7,
     * Teruel` and `Plaza del Torico 7, Teruel, 44001`. Neither punctuation nor
     * case nor spacing says anything about whether it is the same door, and
     * one of the two containing the other is as close as this can get without
     * guessing.
     */
    fun sameAddress(a: String, b: String): Boolean {
        val x = letters(a)
        val y = letters(b)
        if (x.isEmpty() || y.isEmpty()) return false
        return x.contains(y) || y.contains(x)
    }

    /** A website compared without what nobody typed on purpose: the scheme and
     *  a trailing slash are not a different site. */
    fun sameWebsite(a: String, b: String): Boolean {
        fun bare(u: String) = u.trim().lowercase().removePrefix("https://").removePrefix("http://").trimEnd('/')
        return bare(a) == bare(b) && a.isNotBlank()
    }

    /**
     * Two dates as the same date.
     *
     * The kind and the day it falls on. The year only when both of them know
     * it, because the phone keeps plenty of anniversaries with no year and
     * this app keeps the year optional for the same reason - offering a
     * wedding again every time somebody imports, because one copy knows 2010
     * and the other does not, is the duplicate this is here to stop.
     *
     * Not compared by label: the phone has no label at all for an anniversary,
     * so a label is the one thing that cannot say whether it is the same day.
     */
    fun sameOccasion(a: Occasion, b: Occasion): Boolean =
        a.kind == b.kind && a.month == b.month && a.day == b.day &&
            (a.year == null || b.year == null || a.year == b.year)

    private fun letters(raw: String): String = raw.lowercase().filter { it.isLetterOrDigit() }

    /** An address compared the way a mail server compares it: case does not count. */
    fun sameEmail(a: String, b: String): Boolean =
        a.trim().lowercase() == b.trim().lowercase() && a.isNotBlank()

    /**
     * What to do with one person from the phone.
     *
     * The match is the first card sharing a number or an address. First rather
     * than best: a person who shares a number with two cards is a sign that the
     * app already holds a duplicate, and picking one of the two at random is
     * not a decision this should be making quietly - the screen shows which
     * card was matched, and whoever is importing can see it.
     */
    fun plan(person: Person, known: List<Known>): Plan {
        val card = known.firstOrNull { k ->
            person.phones.any { p -> k.card.phones.any { sameNumber(it, p.value) } } ||
                person.emails.any { e -> k.card.emails.any { sameEmail(it, e.value) } }
        } ?: nameOnly(person, known)?.let { guess ->
            // Nothing to compare and nothing to contradict: the guess is shown
            // and left for somebody to agree with.
            return fill(person, guess, uncertain = true)
        } ?: return Plan(
            person = person,
            match = null,
            phones = person.phones,
            emails = person.emails,
            birthday = person.birthday,
            organization = person.organization,
            note = person.note,
            addresses = person.addresses,
            websites = person.websites,
            nickname = person.nickname,
            occasions = person.occasions,
        )
        return fill(person, card, uncertain = false)
    }

    /**
     * The one card that might be this person, going by the name alone.
     *
     * Only ever when the card holds **no** number, **no** email and **no**
     * address at all, which is the one case where matching by name is not a
     * guess over evidence but a guess in the absence of any. It happens for
     * real: a card typed into this app before it could write a phone number
     * has nothing in it but a name, so an import would otherwise duplicate
     * every single person somebody entered by hand.
     *
     * Addresses were missing from the check for a while, while this comment
     * and the English sentence on screen both said they were in it (#278): two
     * people called the same thing, one in Madrid and one in Seville, and the
     * app offered to fold one into the other while saying there was nothing on
     * the card to check the name against. A name and a street is something to
     * check - and when it does not match, a duplicate row is the better
     * failure, which is what the rest of this sentence is built on.
     *
     * A `NOTE`, a `BDAY` or a `URL` are not: none of them says who somebody
     * is, so a card holding only those is still a card with nothing to compare
     * a name against.
     *
     * And only when exactly one card has that name. Two cards called the same
     * thing, both empty, is the ambiguity this cannot resolve quietly; those
     * come through as new, which at worst adds a row and at best is right.
     *
     * Even then the answer is a proposal: [Plan.uncertain] says so, the screen
     * shows it apart and unticked, and nothing is written without a tap. The
     * rule that nobody is merged by name holds - the name proposes, the person
     * importing decides.
     */
    private fun nameOnly(person: Person, known: List<Known>): Known? {
        val name = person.name.trim()
        if (name.isBlank()) return null
        val empty = known.filter {
            it.card.phones.isEmpty() && it.card.emails.isEmpty() && it.card.addresses.isEmpty()
        }
        val same = empty.filter { it.card.formattedName?.trim().equals(name, ignoreCase = true) }
        return same.singleOrNull()
    }

    /**
     * Whether the card is still going by the name [card] gave it for want of
     * one: that person's own number or email, written into `FN`.
     *
     * Deliberately only that. Compared the same way the match was made, so a
     * card called `600 999 888` is recognised as the placeholder for somebody
     * the phone lists as `+34600999888`, and a card somebody named themselves
     * is left exactly as it is.
     */
    private fun isPlaceholderName(card: VCard, person: Person): Boolean {
        val here = card.formattedName.trim()
        if (here.isBlank() || here == person.name.trim()) return false
        return person.phones.any { sameNumber(here, it.value) } ||
            person.emails.any { sameEmail(here, it.value) }
    }

    private fun fill(person: Person, card: Known, uncertain: Boolean): Plan {
        return Plan(
            person = person,
            match = card.uid,
            phones = person.phones.filter { p -> card.card.phones.none { sameNumber(it, p.value) } },
            emails = person.emails.filter { e -> card.card.emails.none { sameEmail(it, e.value) } },
            // A field the card already fills is left alone, whatever the phone
            // says: the card is the copy somebody has been looking at.
            birthday = person.birthday?.takeIf { card.card.birthday == null },
            organization = person.organization?.takeIf { card.card.organization == null },
            note = person.note?.takeIf { card.card.note == null },
            // An address the card already holds is compared as a line rather
            // than field by field: the same address is written `Calle Mayor 3`
            // on the phone and with the city in its own field here, and
            // offering it again would add a second copy of where somebody
            // lives.
            addresses = person.addresses.filter { a -> card.card.addresses.none { sameAddress(it, a.readable) } },
            websites = person.websites.filter { w -> card.card.websites.none { sameWebsite(it, w.value) } },
            nickname = person.nickname?.takeIf { card.card.nickname == null },
            occasions = person.occasions.filter { o -> card.occasions.none { sameOccasion(it, o) } },
            name = person.name.trim().takeIf { it.isNotBlank() && isPlaceholderName(card.card, person) },
            uncertain = uncertain,
        )
    }

    /** The same, for a whole address book, in the order it was read. */
    fun plans(people: List<Person>, known: List<Known>): List<Plan> = people.map { plan(it, known) }

    /**
     * Writes what [plan] holds onto [card].
     *
     * Only ever adds, and says so twice: [plan] already dropped the fields the
     * card fills, and this checks again before writing a one-line field. Those
     * are written with `set` rather than `add`, because a card with two `BDAY`
     * lines is a card no client reads straight, and `set` on a card that
     * already has one would replace it. The guard is what keeps that from
     * being one careless call away - a plan built against a different card, or
     * reused after an edit, cannot blank a note somebody typed.
     *
     * [Plan.occasions] is not written here and cannot be: a date that is not a
     * birthday is a row beside the card, not a line in it. Whoever carries out
     * a plan writes those, which is why [Plan.cardAdditions] exists.
     */
    fun apply(card: VCard, plan: Plan): VCard {
        for (p in plan.phones) if (card.phones.none { sameNumber(it, p.value) }) card.add("TEL", p.value, typeParam(p.type))
        for (e in plan.emails) if (card.emails.none { sameEmail(it, e.value) }) card.add("EMAIL", e.value, typeParam(e.type))
        plan.birthday?.let { (y, m, d) -> if (card.birthday == null) card.set("BDAY", bday(y, m, d)) }
        plan.organization?.let { if (card.organization == null) card.set("ORG", it) }
        plan.note?.let { if (card.note == null) card.set("NOTE", it) }
        for (a in plan.addresses) if (card.addresses.none { sameAddress(it, a.readable) }) {
            card.addStructured("ADR", a.parts, typeParam(a.type))
        }
        for (w in plan.websites) if (card.websites.none { sameWebsite(it, w.value) }) card.add("URL", w.value)
        plan.nickname?.let { if (card.nickname == null) card.set("NICKNAME", it) }
        // Checked again here, like every one-line field above: a card is only
        // renamed while it is still going by its own number, and `rename`
        // carries `N` along so the structured name does not keep pointing at
        // the number afterwards (#47, #292).
        plan.name?.let { if (isPlaceholderName(card, plan.person)) return card.rename(it) }
        return card
    }

    /**
     * A new card for somebody the app does not have.
     *
     * A person with no name gets their first number or address as one: `FN` is
     * what every screen shows and a card without it reads as a blank row, which
     * is worse than a row called `600123456`.
     */
    fun card(uid: String, person: Person): VCard {
        val name = person.name.trim().ifBlank {
            person.phones.firstOrNull()?.value ?: person.emails.firstOrNull()?.value ?: ""
        }
        // Every field by name, not by position. Written positionally, this
        // stopped at the seventh argument and the three added by #202 took
        // their defaults, so somebody new arrived without the address, the
        // website and the nickname the phone had for them - and the importer
        // then offered to add all three to the card it had just made (#214).
        return apply(
            VCard.create(uid, name),
            Plan(
                person = person,
                match = null,
                phones = person.phones,
                emails = person.emails,
                birthday = person.birthday,
                organization = person.organization,
                note = person.note,
                addresses = person.addresses,
                websites = person.websites,
                nickname = person.nickname,
            ),
        )
    }

    private fun typeParam(type: String?): List<Pair<String, String>> =
        type?.takeIf { it.isNotBlank() }?.let { listOf("TYPE" to it.uppercase()) } ?: emptyList()

    /** `1980-05-17`, or `--05-17` when the year is unknown, as [VCard.parseDate] reads them. */
    internal fun bday(year: Int?, month: Int, day: Int): String {
        val mm = month.toString().padStart(2, '0')
        val dd = day.toString().padStart(2, '0')
        return if (year == null) "--$mm-$dd" else "${year.toString().padStart(4, '0')}-$mm-$dd"
    }
}
