package club.cloudless.allo.core

/**
 * Everything held here, as one file somebody can read without this app.
 *
 * This exists because of a promise the rest of the app makes implicitly: it
 * asks for somebody's record of their own relationships, and it works with no
 * account at all, which is the configuration where no second copy of that
 * record exists anywhere. An app in that position that cannot be got out of is
 * a trap, however good its intentions.
 *
 * So the format is Markdown, and the rules follow from one sentence: *it has
 * to be readable in ten years, by somebody who does not have this app*.
 *
 * - **Headings, not bullet lists.** A note with two paragraphs in it ends a
 *   list and silently reparents everything after it, which is the quiet way an
 *   export like this corrupts itself. A heading cannot be broken by its own
 *   contents.
 * - **Dates as `YYYY-MM-DD`.** Not the phone's format: an export read on
 *   another machine, or by a person in another country, must not be ambiguous
 *   about 03/04.
 * - **Bodies go through verbatim.** The titles are flattened to one line,
 *   because a heading with a newline in it is not a heading, but what somebody
 *   wrote stays exactly as they wrote it. An export that tidies up the text is
 *   not a copy of the text.
 * - **Nothing is summarised away.** Every row held is written out, including
 *   the ones no screen shows prominently, and including rows belonging to
 *   people whose cards have gone. A row dropped from an export is lost twice:
 *   once when it is dropped, and again when the export is trusted.
 *
 * The words arrive already translated, as in `Calls`: this file knows which
 * fields exist and in what order, not what they are called in Spanish.
 */
object Export {
    /** A person, reduced to the parts that are worth writing down as text. */
    data class Person(
        val uid: String,
        val name: String,
        val phones: List<String> = emptyList(),
        val emails: List<String> = emptyList(),
        val organization: String? = null,
        val note: String? = null,
        /** Each `ADR` as one readable line, and `URL` and `NICKNAME` as they
         *  are. Added here first, when no screen showed them and the argument
         *  was that an archive should carry what a card holds even so (#164).
         *  Three places read them now - a person's sheet shows all three, the
         *  search finds people by them (#190), and the importer both compares
         *  and writes them (#202, #214) - so the archive carrying them is no
         *  longer the only reason they are kept, and dropping them here would
         *  leave the file poorer than the screen (#216). */
        val addresses: List<String> = emptyList(),
        val websites: List<String> = emptyList(),
        val nickname: String? = null,
        /** `BDAY` as `(year?, month, day)`, year-less when the card has no
         *  year. Written down because the app itself reads it - a birthday on
         *  a card and in no row is still put on Upcoming - so a file without it
         *  is missing something the phone was reminding somebody about. */
        val birthday: Triple<Int?, Int, Int>? = null,
        /** How often somebody decided to keep in touch with this person, picked
         *  by hand on their sheet and nowhere else (#162). */
        val cadence: Cadence? = null,
        /** The card's `CATEGORIES`, as [Groups] reads them (#337). Sorted into
         *  family, work and friends by hand, here or in another client, and
         *  the People screen filters by them, so an archive without them
         *  would have lost the sorting. */
        val groups: List<String> = emptyList(),
    )

    /**
     * The same person's cards from two books, as one person (#238).
     *
     * A card can be in two books at once - adopted into an account, shared
     * into one, imported from the phone while the server holds its own copy -
     * and the document lists that person once, which is right. What it used to
     * do with the other card was drop it whole. Measured on a device:
     *
     * ```
     * local:default/     9 fields, among them two numbers, two addresses,
     *                    two sites and a nickname
     * /carddav/u/work/   one email
     * exported           ## Ada Lovelace
     *                    - Email: ada@example.org
     * ```
     *
     * Nothing in the file said so, because the counts under `Contents` add up
     * either way. Since #164 this file is the archive, so it is the copy
     * somebody keeps that was missing the fields.
     *
     * Merged with the same comparisons the importer uses, [Import.sameEmail]
     * and the rest: both cards in the measurement above carry
     * `ada@example.org`, and a file listing an address twice is wrong in the
     * direction that gets an export mistrusted. The first spelling of a thing
     * wins, because a card formats what it holds and this is not the place to
     * decide that `+34 600 111 222` is tidier than `+34600111222`.
     *
     * The backup is not merged and must not be: it carries the cards as they
     * are, or restoring would collapse two books into one.
     */
    fun merge(copies: List<Person>): Person {
        copies.singleOrNull()?.let { return it }
        require(copies.isNotEmpty()) { "merge of nobody" }
        // The fullest name, not the first: the same person can be `Ada` on one
        // card and `Ada Lovelace` on the other, and a heading has to be picked.
        // Longest is a guess, but it is a guess that cannot lose anything -
        // both cards are this person either way, since the UID says so.
        val name = copies.map { it.name }.filter { it.isNotBlank() }.maxByOrNull { it.length }
            ?: copies.first().name
        return Person(
            uid = copies.first().uid,
            name = name,
            phones = copies.flatMap { it.phones }.distinctOn(Import::sameNumber),
            emails = copies.flatMap { it.emails }.distinctOn(Import::sameEmail),
            organization = copies.firstNotNullOfOrNull { it.organization?.takeIf(String::isNotBlank) },
            // Two different notes are two things somebody wrote, and the
            // document gives a note its own paragraph, so both fit. Keeping one
            // would be the same bug one field along.
            note = copies.mapNotNull { it.note?.takeIf(String::isNotBlank) }.distinct()
                .takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
            addresses = copies.flatMap { it.addresses }.distinctOn(Import::sameAddress),
            websites = copies.flatMap { it.websites }.distinctOn(Import::sameWebsite),
            nickname = copies.firstNotNullOfOrNull { it.nickname?.takeIf(String::isNotBlank) },
            birthday = copies.firstNotNullOfOrNull { it.birthday },
            cadence = copies.firstNotNullOfOrNull { it.cadence },
            // One group whatever the capitals, as the filter has it: `Family`
            // in one book and `family` in the other is somebody in one group.
            groups = copies.flatMap { it.groups }.distinctOn(Groups::same),
        )
    }

    /**
     * The list without the entries that are the same thing written twice.
     *
     * `distinct()` would compare the text, which calls `ada@example.org` and
     * `Ada@example.org` two addresses. [same] is the importer's answer to the
     * same question, and the first spelling is the one kept.
     */
    private fun List<String>.distinctOn(same: (String, String) -> Boolean): List<String> {
        val kept = mutableListOf<String>()
        for (one in this) {
            if (one.isBlank()) continue
            if (kept.none { same(it, one) }) kept.add(one)
        }
        return kept
    }

    /**
     * Every piece of wording the document needs, resolved outside.
     *
     * @param kinds the heading for each group of rows.
     * @param slug a type name for the server's slugs - `meeting`, `dog`,
     *   `sibling` - falling back to the slug itself, which is worth more in a
     *   file somebody is reading than an empty space would be.
     */
    data class Words(
        val title: String,
        val exportedOn: String,
        val people: String,
        val entries: String,
        val contents: String,
        val withoutPerson: String,
        val phone: String,
        val email: String,
        val organization: String,
        val address: String,
        val website: String,
        val nickname: String,
        /** The heading for the groups somebody is in, written on one line. */
        val groups: String,
        val note: String,
        val type: String,
        val due: String,
        val next: String,
        val amount: String,
        /**
         * The heading for a debt that was paid back, and the word for it.
         *
         * Two words rather than one line, because the file is read as a list
         * of labelled facts and this is one of them.
         */
        val status: String,
        val settled: String,
        /** The heading for the day a task was finished. */
        val done: String,
        val born: String,
        val repeats: String,
        val about: String,
        val nobody: String,
        /** The heading the sheet uses for the how-often setting. */
        val howOften: String,
        /** What each rhythm is called, as the sheet calls it. */
        val cadences: Map<Cadence, String> = emptyMap(),
        /** What to say about somebody held only as a UID this phone cannot
         *  resolve. Never the relationship type: see #51 and `Titles`. */
        val unknownEnd: String,
        val kinds: Map<Kind, String>,
        /** What a mood is called, by the slug the server files it under. */
        val moods: Map<String, String> = emptyMap(),
        val mood: String = "",
        val place: String = "",
        val breed: String = "",
        /** "Who was there" and "People in it", the forms' own words. */
        val whoWasThere: String = "",
        val mentions: String = "",
        /**
         * A repeat of more than one period, as a sentence: "every 2 weeks".
         *
         * A function because the number is per row and the phrase is a plural
         * - which is a question about language, so it is answered where the
         * words are. Null when the frequency is not one this reader has a
         * phrase for, and the slug is written on its own instead.
         */
        val every: (String, Long) -> String? = { _, _ -> null },
        val slug: (String) -> String = { it },
    )

    /** The order groups appear in under a person: what happened, then what is
     *  coming, then the standing facts. */
    val ORDER: List<Kind> = listOf(
        Kind.ACTIVITY,
        Kind.NOTE,
        Kind.TASK,
        Kind.REMINDER,
        Kind.DATE,
        Kind.LIFE_EVENT,
        Kind.JOURNAL_ENTRY,
        Kind.RELATIONSHIP,
        Kind.GIFT,
        Kind.DEBT,
        Kind.PET,
    )

    /**
     * The whole document.
     *
     * @param items everything, including rows whose person is no longer in
     *   [people]; those are written under [Words.withoutPerson] rather than
     *   quietly left out.
     * @param zone where the phone is, for the rows that keep a moment.
     */
    fun markdown(people: List<Person>, items: List<Item>, today: CivilDate, w: Words, zone: Zone = Zone.UTC): String {
        // What somebody wrote, not what the server kept of it (#250). The two
        // are the same row everywhere except an edit the server refused: there
        // `data` is the server's older version, read back on purpose so no
        // screen shows an edit that will never land, and the wording that was
        // refused lives in `rejectedInput` and nowhere else on earth - the op
        // carrying it was dropped (#234).
        //
        // This file is not a screen. It promises "everything written about
        // them" and since #164 it is the archive, the copy somebody keeps, so
        // the words it leaves out are words they no longer have. Measured
        // before this: a refused note went into the file as the server's older
        // sentence, with no sign that the one its author wrote had existed.
        //
        // Converted here rather than where an entry is printed so the whole
        // document agrees: the date a row is filed under, the order rows come
        // in and the people a row is about are all read from the same wording
        // that is shown.
        val written = items.map { it.copy(data = it.asWritten) }
        val sorted = people.sortedWith(compareBy({ it.name.lowercase() }, { it.uid }))
        val known = sorted.map { it.uid }.toSet()
        // A relationship keeps the other end as a UID, and a UID is not a name:
        // without this lookup the file said "sibling" without saying whose.
        val nameOf: (String) -> String? = { uid -> sorted.firstOrNull { it.uid == uid }?.name?.ifBlank { null } }
        // A row can be about several people - a wedding, a journal entry
        // mentioning three - and it belongs under each of them, because
        // somebody reading one person's section should see it there. It is the
        // same row, not a copy: the file is read by people, not merged.
        val byPerson = sorted.associate { p ->
            p.uid to written.filter { p.uid in Feed.peopleIn(it) }
        }
        val loose = written.filter { i -> Feed.peopleIn(i).none { it in known } }

        return buildString {
            append("# ").append(oneLine(w.title)).append("\n\n")
            append(w.exportedOn).append(' ').append(day(today))
            append(" · ").append(sorted.size).append(' ').append(w.people)
            append(" · ").append(items.size).append(' ').append(w.entries).append("\n\n")

            if (sorted.isNotEmpty()) {
                append("## ").append(w.contents).append("\n\n")
                for (p in sorted) append("- ").append(oneLine(p.name.ifBlank { w.nobody })).append('\n')
                append('\n')
            }

            for (p in sorted) {
                append("---\n\n")
                person(p, byPerson[p.uid].orEmpty(), w, zone, nameOf)
            }

            if (loose.isNotEmpty()) {
                append("---\n\n")
                append("## ").append(w.withoutPerson).append("\n\n")
                groups(loose, w, zone, nameOf)
            }
        }
    }

    private fun StringBuilder.person(p: Person, items: List<Item>, w: Words, zone: Zone, nameOf: (String) -> String?) {
        append("## ").append(oneLine(p.name.ifBlank { w.nobody })).append("\n\n")
        val facts = buildList {
            // The nickname goes first because it is part of what somebody is
            // called, not a detail about them.
            p.nickname?.takeIf { it.isNotBlank() }?.let { add(w.nickname to it) }
            p.phones.filter { it.isNotBlank() }.forEach { add(w.phone to it) }
            p.emails.filter { it.isNotBlank() }.forEach { add(w.email to it) }
            p.organization?.takeIf { it.isNotBlank() }?.let { add(w.organization to it) }
            p.addresses.filter { it.isNotBlank() }.forEach { add(w.address to it) }
            p.websites.filter { it.isNotBlank() }.forEach { add(w.website to it) }
            p.birthday?.let { (year, month, day) -> add(w.born to date(year, month, day)) }
            p.cadence?.let { add(w.howOften to (w.cadences[it] ?: it.wire)) }
            // One line for all of them, as the sheet shows them: a line per
            // group reads as a list of facts when it is one fact.
            p.groups.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { add(w.groups to it.joinToString(", ")) }
        }
        if (facts.isNotEmpty()) {
            for ((label, value) in facts) append("- ").append(label).append(": ").append(oneLine(value)).append('\n')
            append('\n')
        }
        // The card's own note is text somebody wrote, so it gets a paragraph
        // rather than being squeezed onto a line with a label.
        p.note?.takeIf { it.isNotBlank() }?.let {
            append("### ").append(w.about).append("\n\n").append(it.trimEnd()).append("\n\n")
        }
        groups(items, w, zone, nameOf)
    }

    private fun StringBuilder.groups(items: List<Item>, w: Words, zone: Zone, nameOf: (String) -> String?) {
        // Anything whose kind is not in ORDER still gets written, after the
        // rest: a kind added to the app later must not vanish from exports
        // taken before this list is updated.
        val order = ORDER + (items.map { it.kind }.distinct() - ORDER.toSet())
        for (kind in order) {
            val group = items.filter { it.kind == kind }
            if (group.isEmpty()) continue
            append("### ").append(w.kinds[kind] ?: kind.wire).append("\n\n")
            for (i in group.sortedWith(compareByDescending<Item> { when_(it) ?: Long.MIN_VALUE }.thenBy { it.localId })) {
                entry(i, w, zone, nameOf)
            }
        }
    }

    private fun StringBuilder.entry(i: Item, w: Words, zone: Zone, nameOf: (String) -> String?) {
        val heading = listOfNotNull(when_(i)?.let {
            // An interaction is a moment, and which day that was depends on
            // where the phone is. The other dates are written as a day.
            day(if (i.kind == Kind.ACTIVITY) localDay(it, zone) else CivilDate.ofEpochSecond(it))
        }, oneLine(title(i, w, nameOf)).ifBlank { null })
            .joinToString(" · ")
            .ifBlank { w.kinds[i.kind] ?: i.kind.wire }
        append("#### ").append(heading).append("\n\n")

        val facts = details(i, w, zone, nameOf)
        if (facts.isNotEmpty()) {
            for ((label, value) in facts) append("- ").append(label).append(": ").append(oneLine(value)).append('\n')
            append('\n')
        }
        body(i)?.takeIf { it.isNotBlank() }?.let { append(it.trimEnd()).append("\n\n") }
    }

    private fun localDay(at: Long, zone: Zone) = CivilDate.ofEpochSecond(at, zone.offsetSeconds(at))

    /** When a row is about, which is not the same question for every kind. */
    private fun when_(i: Item): Long? = when (i.kind) {
        Kind.ACTIVITY -> i.data.long("happened_at")
        Kind.TASK -> i.data.long("due_at")
        Kind.REMINDER -> i.data.long("next_at")
        else -> Feed.ownDate(i)
    }

    /**
     * The one-line name of a row. The same rule the screens use, from the same
     * place: this file grew its own copy of it, and two copies of one rule do
     * not stay the same.
     */
    private fun title(i: Item, w: Words, nameOf: (String) -> String?): String = Titles.of(
        i,
        nameOf = nameOf,
        slug = w.slug,
        unknownEnd = w.unknownEnd,
        fallback = w.kinds[i.kind] ?: i.kind.wire,
    )

    /** The short fields worth naming, in the order they are worth reading. */
    private fun details(i: Item, w: Words, zone: Zone, nameOf: (String) -> String?): List<Pair<String, String>> = buildList {
        val d = i.data
        fun type(slug: String?) = slug?.takeIf { it.isNotBlank() }?.let { add(w.type to w.slug(it)) }
        when (i.kind) {
            Kind.ACTIVITY -> type(d.string("kind"))
            Kind.DATE -> {
                type(d.string("kind"))
                civil(d)?.let { add(w.due to it) }
            }
            // The date is already the heading for both of these, so repeating
            // it underneath says the same thing twice and reads as if they
            // were two different dates.
            // Not just the frequency: a row the sheet reads out as "every 2
            // weeks" used to be written down as "weekly", which is the archive
            // being wrong rather than thin (#286).
            Kind.REMINDER -> d.string("frequency")?.takeIf { it.isNotBlank() }?.let { f ->
                val every = d.long("recur_every")?.takeIf { it > 1 }
                add(w.repeats to (every?.let { w.every(f, it) } ?: w.slug(f)))
            }
            // A task that is done. Without this the file read the same whether
            // it had been finished or was still waiting, and the file is the
            // archive (#164, #210): it is kept and it is believed.
            Kind.TASK -> d.long("completed_at")?.let { add(w.done to day(localDay(it, zone))) }
            Kind.RELATIONSHIP -> type(d.string("type"))
            // The amount, as a debt has had since #210. The two sat a few
            // lines apart, one writing its money down and the other not.
            Kind.GIFT -> {
                type(d.string("status"))
                d.long("amount")?.let { add(w.amount to money(it, d.string("currency"))) }
            }
            Kind.DEBT -> {
                type(d.string("direction"))
                // Before the amount, deliberately: somebody reading "900.00
                // EUR" and finding out underneath that it was paid back has
                // already read the wrong fact. Without it the file said they
                // were owed money that had been returned (#210).
                if (d.string("status") == "settled") add(w.status to w.settled)
                d.long("amount")?.let { add(w.amount to money(it, d.string("currency"))) }
            }
            Kind.PET -> {
                type(d.string("species"))
                d.string("breed")?.takeIf { it.isNotBlank() }?.let { add(w.breed to it) }
                d.obj("born")?.let { born -> civil(born)?.let { add(w.born to it) } }
            }
            // Where it happened. A wedding with no place in it reads as a
            // wedding with nowhere.
            Kind.LIFE_EVENT -> {
                type(d.string("type"))
                d.string("place")?.takeIf { it.isNotBlank() }?.let { add(w.place to it) }
                // The row's own reason, which the file needs more than the
                // row does: an event is written once under each person who
                // was at it, and a copy that names nobody else reads as
                // something that happened alone.
                LifeEvents.participantsOf(d)
                    .mapNotNull { p ->
                        val name = p.contact?.let(nameOf) ?: p.name
                        name?.takeIf { it.isNotBlank() }?.let { n ->
                            val role = p.role?.trim().orEmpty()
                            if (role.isEmpty()) n else "$n ($role)"
                        }
                    }
                    .takeIf { it.isNotEmpty() }
                    ?.let { add(w.whoWasThere to it.joinToString(", ")) }
            }
            // How the day felt, which is an answer somebody gave: `Journal`
            // refuses to file an entry written without a mood as "ok" because
            // that would be an answer they did not give, and then the file
            // gave no answer at all for the entries that had one.
            Kind.JOURNAL_ENTRY -> {
                d.string("mood")?.takeIf { it.isNotBlank() }
                    ?.let { add(w.mood to (w.moods[it] ?: w.slug(it))) }
                // Same again: the Journal screen names everybody an entry is
                // about, and the file filed a copy under each of them naming
                // none.
                Journal.mentionsOf(d).mapNotNull(nameOf).filter { it.isNotBlank() }
                    .takeIf { it.isNotEmpty() }
                    ?.let { add(w.mentions to it.joinToString(", ")) }
            }
            else -> {}
        }
    }

    /** The long text of a row: what somebody actually wrote. */
    private fun body(i: Item): String? = when (i.kind) {
        Kind.ACTIVITY, Kind.TASK -> i.data.string("description")
        Kind.NOTE, Kind.JOURNAL_ENTRY -> i.data.string("body")
        Kind.PET, Kind.GIFT, Kind.RELATIONSHIP -> i.data.string("note")
        Kind.LIFE_EVENT -> i.data.string("description")
        else -> null
    }

    /** The server's `{year, month, day}`, where the year is sometimes unknown. */
    private fun civil(d: JsonValue.Obj): String? {
        val month = d.long("month")?.toInt() ?: return null
        val day = d.long("day")?.toInt() ?: return null
        val year = d.long("year")?.toInt()
        return if (year == null) pad(month) + "-" + pad(day) else "$year-${pad(month)}-${pad(day)}"
    }

    /** A card's date, which is sometimes a day and month with no year. */
    private fun date(year: Int?, month: Int, day: Int): String =
        if (year == null) pad(month) + "-" + pad(day) else "$year-${pad(month)}-${pad(day)}"

    private fun money(cents: Long, currency: String?): String {
        val sign = if (cents < 0) "-" else ""
        val abs = if (cents < 0) -cents else cents
        return "$sign${abs / 100}.${pad((abs % 100).toInt())} ${currency.orEmpty().ifBlank { "EUR" }}"
    }

    fun day(d: CivilDate): String = "${d.year}-${pad(d.month)}-${pad(d.day)}"

    private fun pad(n: Int) = if (n < 10) "0$n" else "$n"

    /**
     * A heading has to be one line, so newlines become spaces and runs of
     * whitespace collapse. Only used on titles and short fields; never on a
     * body.
     */
    private fun oneLine(s: String): String =
        s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').split(' ').filter { it.isNotEmpty() }.joinToString(" ")

    /** A file name that any filesystem will take. */
    fun fileName(today: CivilDate): String = "allo-${day(today)}.md"
}
