package club.cloudless.allo.core

/**
 * Two cards for one person, found and brought together on purpose (#338).
 *
 * Importing from the phone, pairing a second book or typing somebody twice
 * leaves two cards under two UIDs, each holding part of the history. This is
 * not the shape [Cards] reads: that one is one UID in several books, and the
 * app already treats it as one person. Here the app has no way of knowing, so
 * it only ever *offers*:
 *
 * - **Candidates** are two cards in the same book sharing a phone number or an
 *   email, compared the way the importer compares them ([Import.sameNumber],
 *   [Import.sameEmail]) so that `+34 600 111 222` and `600111222` are one
 *   number. Never by name: #116 settled that homonyms are normal.
 * - **Nothing merges on its own.** Somebody picks the pair and picks which card
 *   stays. A merge cannot be undone, and two people sharing a family landline
 *   is exactly what a phone match looks like.
 *
 * Only within one book. Two cards in two books are a move as well as a merge -
 * the loser's rows would have to change book, which is the whole of #132,
 * #254 and #328 over again - and that is left out on purpose rather than done
 * halfway.
 *
 * Everything here is pure: the card that comes out, and what each row turns
 * into. Writing it in one step and queueing what the servers must hear is
 * [club.cloudless.allo.data.Ocrm.mergeDuplicates]'s job.
 */
object Duplicates {
    /** A card, reduced to what a duplicate is recognised by. */
    data class Candidate(val href: String, val uid: String, val name: String, val card: VCard)

    /** Why two cards are offered as one person: the value they share. */
    sealed interface Shared {
        val value: String
        data class Phone(override val value: String) : Shared
        data class Email(override val value: String) : Shared
    }

    /** Two cards that may be one person, in the order they sort. */
    data class Pair(val a: Candidate, val b: Candidate, val shared: List<Shared>)

    /**
     * Every pair of cards that share a number or an email.
     *
     * Indexed rather than compared all against all: a book of a few thousand
     * cards is millions of pairs, and the index below finds the same ones.
     * [Import.sameNumber] compares the trailing [Import.SIGNIFICANT] digits of
     * the longer number with the whole of the shorter, so two numbers it calls
     * the same always end in the same seven digits - which is the key - and
     * a short number is only ever the same as itself. The key narrows; the
     * comparison still decides.
     *
     * Two cards under one UID are not offered: they are one person already,
     * and every screen reads them as one ([Cards]).
     */
    fun find(cards: List<Candidate>): List<Pair> {
        val byKey = LinkedHashMap<String, MutableList<Int>>()
        cards.forEachIndexed { i, c ->
            for (p in c.card.phones) phoneKey(p)?.let { byKey.getOrPut("t:$it") { mutableListOf() }.add(i) }
            for (e in c.card.emails) emailKey(e)?.let { byKey.getOrPut("e:$it") { mutableListOf() }.add(i) }
        }
        val seen = LinkedHashSet<kotlin.Pair<Int, Int>>()
        for (members in byKey.values) {
            val distinct = members.distinct()
            for (x in distinct.indices) for (y in x + 1 until distinct.size) {
                val (i, j) = distinct[x] to distinct[y]
                seen.add(minOf(i, j) to maxOf(i, j))
            }
        }
        return seen.mapNotNull { (i, j) ->
            val a = cards[i]
            val b = cards[j]
            if (a.uid == b.uid) return@mapNotNull null
            val shared = shared(a.card, b.card)
            if (shared.isEmpty()) null else Pair(a, b, shared)
        }.sortedWith(compareBy({ Names.fold(it.a.name) }, { Names.fold(it.b.name) }, { it.a.href }, { it.b.href }))
    }

    /** What two cards have in common, as [a] writes it. */
    fun shared(a: VCard, b: VCard): List<Shared> =
        a.phones.filter { p -> b.phones.any { Import.sameNumber(p, it) } }.distinctBy { phoneKey(it) }.map { Shared.Phone(it) } +
            a.emails.filter { e -> b.emails.any { Import.sameEmail(e, it) } }.distinctBy { it.lowercase() }.map { Shared.Email(it) }

    private fun phoneKey(raw: String): String? {
        val only = raw.filter { it.isDigit() }
        val digits = if (only.startsWith("00") && only.length > 2) only.drop(2) else only
        if (digits.isEmpty()) return null
        return if (digits.length < Import.SIGNIFICANT) "short:$digits" else digits.takeLast(Import.SIGNIFICANT)
    }

    private fun emailKey(raw: String): String? = raw.trim().lowercase().takeIf { it.isNotEmpty() }

    // --- The card ------------------------------------------------------------

    /**
     * Properties the merged card holds one of, and the survivor's stands.
     *
     * [Cards]' list plus the ones a second copy would make wrong rather than
     * fuller: a rhythm twice is two promises about how often to call, and a
     * second photo is a few kilobytes no client shows.
     */
    private val ONCE = setOf(
        "VERSION", "UID", "FN", "N", "BDAY", "ORG", "NICKNAME", "REV", "PRODID", "KIND", "ANNIVERSARY",
        "GENDER", "PHOTO", "LOGO", "SORT-STRING", Cadence.PROPERTY,
    )

    /**
     * The surviving card, holding everything the other one said that it did
     * not.
     *
     * The survivor is the one somebody chose to keep, so for anything a card
     * can only say once its answer stands and the other's is used only where
     * it has none. Everything else is added unless already there, compared the
     * way [Cards] compares - a number written two ways is one number - and
     * anything this app has no screen for is carried over as it came, because
     * a field nobody here understands is still somebody's.
     *
     * Two exceptions, both so nothing written is lost:
     *
     * - `NOTE` is somebody's prose, and keeping only one would delete the
     *   other. Two different notes are joined, the survivor's first.
     * - A property in a group (`item1.TEL` with `item1.X-ABLabel`) travels
     *   with its group, renamed when the survivor already uses that name, so
     *   a label never ends up describing somebody else's number. A group whose
     *   every value is already on the survivor is left out whole, label and
     *   all.
     *
     * Returns a new card; the two passed in are left alone.
     */
    fun mergeCards(keep: VCard, lose: VCard): VCard {
        val card = VCard.parse(keep.write())
        val notes = (keep.all("NOTE") + lose.all("NOTE")).map { VCard.unescape(it.value).trim() }.filter { it.isNotEmpty() }.distinct()
        if (notes.size > 1) card.set("NOTE", notes.joinToString("\n\n"))
        val used = keep.properties.mapNotNull { it.group?.lowercase() }.toMutableSet()
        val renamed = HashMap<String, String>()
        val (grouped, loose) = lose.properties.partition { it.group != null }
        for (p in loose) {
            if (p.name.equals("NOTE", true)) {
                if (card.first("NOTE") == null) card.addProperty(p)
                continue
            }
            if (!holds(card, p)) card.addProperty(p)
        }
        for ((group, props) in grouped.groupBy { it.group!!.lowercase() }) {
            val values = props.filterNot { isLabel(it) }
            if (values.isNotEmpty() && values.all { holds(card, it) }) continue
            val name = renamed.getOrPut(group) {
                if (group !in used) group else fresh(used)
            }
            used.add(name)
            for (p in props) if (isLabel(p) || !holds(card, p)) card.addProperty(p.copy(group = name))
        }
        return card
    }

    private fun isLabel(p: VCard.Property) = p.name.uppercase().startsWith("X-AB")

    private fun fresh(used: Set<String>): String {
        var n = 1
        while ("item$n" in used) n++
        return "item$n"
    }

    /** Whether [card] already says what [p] says. */
    private fun holds(card: VCard, p: VCard.Property): Boolean {
        val name = p.name.uppercase()
        if (name in ONCE) return card.first(name) != null
        val value = VCard.unescape(p.value)
        return when (name) {
            "TEL" -> card.phones.any { Import.sameNumber(it, value.removePrefix("tel:")) }
            "EMAIL" -> card.emails.any { Import.sameEmail(it, value) }
            "URL" -> card.websites.any { Import.sameWebsite(it, value) }
            "ADR" -> card.addresses.any {
                Import.sameAddress(it, VCard.splitStructured(p.value).map(String::trim).filter(String::isNotBlank).joinToString(", "))
            }
            else -> card.properties.any { it.name.equals(name, true) && it.value == p.value }
        }
    }

    // --- The outcome ---------------------------------------------------------

    /**
     * Why a merge was not done. Checked before anything is written, so a
     * refusal leaves both cards and every row exactly as they were.
     */
    enum class Refusal {
        /** One of the two cards is not there any more: merged already, or
         *  deleted by a sync between the list and the confirmation. */
        GONE,

        /** The two are in different books, which is a move as well as a
         *  merge and is not offered. */
        OTHER_BOOK,

        /** A card holds an edit that lost to the server. Merging would bury
         *  the only copy of it inside another card: decide it first. */
        CONFLICT,

        /**
         * The loser, or a row about it, has a change still waiting to be
         * sent, or one the server refused. The merge rewrites those rows as a
         * delete and a create, and doing that over a change in flight is how
         * an edit lands on a row that no longer exists. Sync first - the same
         * answer a move between transports gives (#328).
         */
        PENDING,
    }

    sealed interface Result {
        /** [moved] rows changed owner, [rewritten] had a name changed inside
         *  them, [dropped] said nothing any more. */
        data class Merged(val moved: Int, val rewritten: Int, val dropped: Int) : Result
        data class Refused(val reason: Refusal) : Result
    }

    // --- The rows ------------------------------------------------------------

    /** What one row has to become for the loser's history to be the survivor's. */
    sealed interface Rewrite {
        /**
         * The same row, with [input] written over it: the people it names
         * changed, its owner did not. An edit the server takes as one, which
         * is why it is only used for the fields its PUT writes - a life event's
         * and an activity's participants, a journal entry's mentions, the same
         * fields [Orphans.mend] rewrites.
         */
        data class Patch(val input: JsonValue.Obj) : Rewrite

        /**
         * The row under a different owner, or pointing at a different person
         * in a field the server's edit does not write (a relationship's
         * `other`). Sent as a delete of the old row and a create of this one:
         * on the file transport the owner decides the folder the file lives in,
         * and an edit would write the new file and leave the old one where a
         * later read finds it under the loser again.
         */
        data class Move(val contact: String?, val data: JsonValue.Obj) : Rewrite

        /**
         * The row says nothing once the two are one: a relationship between
         * them, which would now be somebody's relationship with themselves, or
         * the same relationship the survivor already has.
         */
        data object Drop : Rewrite
    }

    /**
     * What each of [items] has to become, leaving out the ones that do not
     * mention [lose] at all.
     *
     * [items] is every row that could name either person, the survivor's
     * included, because the one dedupe here - the same relationship from both
     * cards - needs to see what the survivor already has.
     */
    fun plan(items: List<Item>, keep: String, lose: String): List<kotlin.Pair<Item, Rewrite>> {
        require(keep != lose) { "a card cannot be merged into itself" }
        fun map(uid: String?) = if (uid == lose) keep else uid
        val out = mutableListOf<kotlin.Pair<Item, Rewrite>>()
        // The relationships as they will stand, for the dedupe: owner, other,
        // type. Filled with the rows that do not change first, so a moved row
        // meets what is already there whatever order the rows came in.
        val standing = HashSet<Triple<String?, String?, String?>>()
        fun key(owner: String?, data: JsonValue.Obj) = Triple(owner, data.string("other")?.trim(), data.string("type")?.trim())
        for (i in items) {
            if (i.kind == Kind.RELATIONSHIP && i.contact != lose && i.data.string("other")?.trim() != lose) standing.add(key(i.contact, i.data))
        }
        for (i in items) {
            val rewrite = when (i.kind) {
                Kind.RELATIONSHIP -> relationship(i, keep, lose, ::map, standing, ::key)
                Kind.ACTIVITY -> activity(i, keep, lose)
                Kind.LIFE_EVENT -> lifeEvent(i, keep, lose)
                Kind.JOURNAL_ENTRY -> journal(i, keep, lose)
                else -> if (i.contact == lose) Rewrite.Move(keep, i.data.with("contact", keep)) else null
            } ?: continue
            out.add(i to rewrite)
        }
        return out
    }

    private fun relationship(
        i: Item,
        keep: String,
        lose: String,
        map: (String?) -> String?,
        standing: MutableSet<Triple<String?, String?, String?>>,
        key: (String?, JsonValue.Obj) -> Triple<String?, String?, String?>,
    ): Rewrite? {
        val other = i.data.string("other")?.trim()
        if (i.contact != lose && other != lose) return null
        val owner = map(i.contact)
        val far = map(other)
        // Each other's sister is nobody's sister once they are one person.
        if (owner != null && owner == far) return Rewrite.Drop
        var data = i.data.with("contact", owner)
        if (other == lose) data = data.with("other", keep)
        // The survivor already says this. A note on the loser's copy is kept
        // by keeping the row: it is something somebody wrote, and two lines
        // saying the same relationship cost less than losing it.
        val note = i.data.string("note")?.trim().orEmpty()
        if (!standing.add(key(owner, data)) && note.isEmpty()) return Rewrite.Drop
        return Rewrite.Move(owner, data)
    }

    private fun activity(i: Item, keep: String, lose: String): Rewrite? {
        val guests = Participants.guests(i.data, i.contact)
        val hasField = i.data[Participants.FIELD] != null
        if (i.contact == lose) {
            val list = Participants.list(keep, guests.map { if (it == lose) keep else it })
            var data = i.data.with("contact", keep)
            if (hasField) data = data.with(Participants.FIELD, list)
            return Rewrite.Move(keep, data)
        }
        if (lose !in guests) return null
        return Rewrite.Patch(jsonObj(Participants.FIELD to Participants.list(i.contact, guests.map { if (it == lose) keep else it })))
    }

    /**
     * The guest list with the loser's entry turned into the survivor's, or
     * dropped when the survivor is already on it. Done on the raw entries so a
     * role, or a field a newer server added, is carried over as it was.
     */
    private fun lifeEvent(i: Item, keep: String, lose: String): Rewrite? {
        val raw = i.data.array("participants").orEmpty()
        if (raw.none { (it as? JsonValue.Obj)?.string("contact")?.trim() == lose }) return null
        val keepThere = raw.any { (it as? JsonValue.Obj)?.string("contact")?.trim() == keep }
        val out = raw.mapNotNull { p ->
            val o = p as? JsonValue.Obj ?: return@mapNotNull p
            if (o.string("contact")?.trim() != lose) return@mapNotNull o
            if (keepThere) null else o.with("contact", keep)
        }
        return Rewrite.Patch(JsonValue.Obj(mapOf("participants" to JsonValue.Arr(out))))
    }

    private fun journal(i: Item, keep: String, lose: String): Rewrite? {
        val all = Journal.mentionsOf(i.data)
        if (lose !in all) return null
        return Rewrite.Patch(jsonObj("mentions" to all.map { if (it == lose) keep else it }.distinct()))
    }
}
