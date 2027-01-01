package club.cloudless.allo.core

/**
 * A vCard (3.0 or 4.0) kept as its list of properties, so a card edited on the
 * phone goes back with everything it came with - photos, custom X- fields,
 * properties this app has no screen for - and only the touched lines change.
 */
class VCard private constructor(private val props: MutableList<Property>) {

    data class Property(val group: String?, val name: String, val params: List<Pair<String, String>>, val value: String) {
        fun param(key: String): List<String> =
            params.filter { it.first.equals(key, ignoreCase = true) }.flatMap { it.second.split(',') }

        /**
         * Carrying bytes rather than words - an inline photo, a certificate -
         * whatever the property is called. Searching these matches noise.
         */
        val isBytes: Boolean get() =
            param("ENCODING").any { it.trim().equals("b", true) || it.trim().equals("base64", true) } ||
                value.startsWith("data:", ignoreCase = true)

        /** TYPE values, lower case (`cell`, `work`, `pref`…). */
        val types: List<String> get() = param("TYPE").map { it.trim('"').lowercase() }
    }

    val properties: List<Property> get() = props.toList()

    /**
     * The text somebody wrote, for the search box to look through (#190).
     *
     * A card holds two kinds of text and only one of them is a person's. The
     * search box said "Search people, phones, emails…" and matched the whole
     * card, so the parts the format needs were searchable too. Measured over
     * a real database:
     *
     *     '3.0'     -> every contact        VERSION:3.0 is in every card ever
     *     'bcfa'    -> the one person whose generated UUID contains it
     *
     * Values only, never property names, or EMAIL and TEL would be search
     * terms that return everybody. Parameter values are left out for the same
     * reason: TYPE=CELL would make "cell" match every phone in the book.
     *
     * A deny list rather than an allow list, deliberately. Cards arrive from
     * other clients holding fields this app has no screen for, and somebody
     * searching for what they remember about a person should find it. What is
     * excluded is the closed set the format itself needs, plus anything
     * carrying bytes rather than words - a base64 photo is a few kilobytes
     * that match almost any three characters typed.
     */
    val searchable: String get() = props.filterNot { it.name.uppercase() in PLUMBING || it.isBytes }
        .joinToString("\n") { unescape(it.value) }

    fun all(name: String) = props.filter { it.name.equals(name, ignoreCase = true) }
    fun first(name: String) = all(name).firstOrNull()

    val uid: String? get() = first("UID")?.value?.removePrefix("urn:uuid:")
    val formattedName: String get() = first("FN")?.let { unescape(it.value) }?.takeIf { it.isNotBlank() } ?: nameFromN() ?: ""
    val phones: List<String> get() = all("TEL").map { unescape(it.value).removePrefix("tel:") }
    val emails: List<String> get() = all("EMAIL").map { unescape(it.value) }
    val organization: String? get() = first("ORG")?.value?.let { splitStructured(it).firstOrNull() }?.takeIf { it.isNotBlank() }
    val note: String? get() = first("NOTE")?.let { unescape(it.value) }
    val isGroup: Boolean get() = first("KIND")?.value.equals("group", true) || first("X-ADDRESSBOOKSERVER-KIND")?.value.equals("group", true)

    /**
     * BDAY as month/day and, when known, year. `--MMDD` has no year, and
     * neither has a card from an Apple device that names the year it filled in.
     */
    val birthday: Triple<Int?, Int, Int>? get() = first("BDAY")?.let { p ->
        parseDate(p.value)?.let { if (it.first?.toString() in p.param("X-APPLE-OMIT-YEAR")) it.copy(first = null) else it }
    }

    /**
     * Every `ADR` as one readable line, the empty components dropped.
     *
     * `ADR` is seven fields - post office box, extended address, street,
     * locality, region, postal code, country - and most cards fill three of
     * them. Written out with the blanks in, an address reads `;;Calle Mayor
     * 1;Madrid;;28001;ES`, which is a format and not an address, so the parts
     * that are there are joined and the rest are left out. No screen in this
     * app shows these, but the export is an archive and a postal address is
     * exactly what somebody would want in it (#164).
     */
    val addresses: List<String> get() = all("ADR").map { p ->
        splitStructured(p.value).map { it.trim() }.filter { it.isNotBlank() }.joinToString(", ")
    }.filter { it.isNotBlank() }

    /** Every `URL`, as written. */
    val websites: List<String> get() = all("URL").map { unescape(it.value) }.filter { it.isNotBlank() }

    /**
     * `NICKNAME`, which is a comma-separated list in the standard and one name
     * on nearly every card. Several are joined, rather than the first winning:
     * a nickname somebody is known by is not a detail to pick between.
     */
    val nickname: String? get() = first("NICKNAME")?.let { unescape(it.value) }
        ?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() }
        ?.joinToString(", ")?.takeIf { it.isNotBlank() }

    private fun nameFromN(): String? {
        val parts = first("N")?.value?.let(::splitStructured) ?: return null
        // N: family;given;additional;prefix;suffix
        return listOfNotNull(parts.getOrNull(1), parts.getOrNull(0))
            .filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() }
    }

    /** Replaces every [name] property with one per value (none removes it). */
    fun set(name: String, vararg values: String, params: List<Pair<String, String>> = emptyList()): VCard {
        // Keep the property where it was, so a diff of the card stays small.
        val at = props.indexOfFirst { it.name.equals(name, true) }
        props.removeAll { it.name.equals(name, true) }
        val insertAt = if (at < 0) props.size else minOf(at, props.size)
        props.addAll(insertAt, values.map { Property(null, name.uppercase(), params, escape(it)) })
        return this
    }

    /**
     * Adds one more [name] property, keeping the ones already there.
     *
     * [set] cannot do this: it replaces every property of that name and gives
     * them all the same parameters, which is right for `FN` and wrong for the
     * properties a person has several of. Two phone numbers are two `TEL`
     * lines with their own `TYPE`, and writing them with [set] would either
     * lose one or label a mobile as a landline.
     *
     * The new line goes after the last of its kind rather than at the end of
     * the card, so numbers stay next to numbers.
     */
    fun add(name: String, value: String, params: List<Pair<String, String>> = emptyList()): VCard {
        val last = props.indexOfLast { it.name.equals(name, true) }
        val at = if (last < 0) props.size else last + 1
        props.add(at, Property(null, name.uppercase(), params, escape(value)))
        return this
    }

    /**
     * Adds [property] exactly as it came: group, parameters and escaping.
     *
     * [add] is for a value somebody typed, and escapes it. This is for a
     * property already parsed from another card, where escaping it again would
     * turn `Plaza del Torico 7\, Teruel` into `Plaza del Torico 7\\, Teruel`,
     * and where the parameters are the point: a `TEL;TYPE=WORK` folded in
     * without its type becomes a number nobody can tell apart from a mobile.
     *
     * Written for the restore, which has to fold two cards for one person into
     * the one row they now share (#256). Verbatim rather than field by field
     * on purpose: a card arrives holding photos, certificates and `X-` fields
     * this app has no screen for, and a merge that only knew the fields it can
     * show would drop them.
     */
    fun addProperty(property: Property): VCard {
        val last = props.indexOfLast { it.name.equals(property.name, true) }
        props.add(if (last < 0) props.size else last + 1, property)
        return this
    }

    /**
     * Adds one more structured property, keeping the ones already there.
     *
     * [setStructured] cannot do this: it replaces every property of that name,
     * which is right for `N` and wrong for `ADR` - somebody has a home address
     * and a work one, and an import of the second would drop the first (#202).
     */
    fun addStructured(name: String, parts: List<String>, params: List<Pair<String, String>> = emptyList()): VCard {
        val last = props.indexOfLast { it.name.equals(name, true) }
        val at = if (last < 0) props.size else last + 1
        props.add(at, Property(null, name.uppercase(), params, parts.joinToString(";") { escape(it) }))
        return this
    }

    /**
     * Writes a comma-separated list as one [name] property, replacing every
     * line of that name (#337).
     *
     * [set] cannot do this: it escapes the commas, which is right for a value
     * somebody typed and turns `Family,Work` into one item called
     * `Family\,Work`. Here each item is escaped on its own and the separators
     * are left bare. The first line's group and parameters are kept, and so is
     * its place in the card, for the reason [set] keeps it. An empty list
     * removes the property rather than writing an empty line.
     */
    fun setList(name: String, values: List<String>): VCard {
        val at = props.indexOfFirst { it.name.equals(name, true) }
        val first = props.getOrNull(at)
        props.removeAll { it.name.equals(name, true) }
        if (values.isEmpty()) return this
        val insertAt = if (at < 0) props.size else minOf(at, props.size)
        props.add(insertAt, Property(first?.group, first?.name ?: name.uppercase(), first?.params.orEmpty(), values.joinToString(",") { escape(it) }))
        return this
    }

    fun setStructured(name: String, parts: List<String>): VCard {
        // Same as [set]: the property stays where it was, so a diff of the card
        // stays small.
        val at = props.indexOfFirst { it.name.equals(name, true) }
        props.removeAll { it.name.equals(name, true) }
        val insertAt = if (at < 0) props.size else minOf(at, props.size)
        props.add(insertAt, Property(null, name.uppercase(), emptyList(), parts.joinToString(";") { escape(it) }))
        return this
    }

    /**
     * Sets the name a person reads, keeping the structured one in step.
     *
     * `FN` is what gets shown and `N` is what other clients read for the parts
     * of a name, so writing one without the other leaves the same card saying
     * two names - which is what used to happen here: a contact created by this
     * app started consistent and stopped being consistent the first time
     * somebody corrected the name.
     *
     * What a one-line name field cannot express - middle name, prefix, suffix -
     * is kept as it came. Fixing a typo in a formatted name is no reason to
     * drop somebody's "Jr.".
     *
     * Two cards are left alone on purpose:
     *
     * - one with no `N` at all, because the parts would have to be guessed and
     *   a client that omitted it is saying it has nothing to say about them;
     * - one whose `N` already spells this very name, because the split below
     *   would mangle a card that has the surname right - `N:van Gogh;Vincent`
     *   would come back as `N:Gogh;Vincent van`.
     */
    fun rename(name: String): VCard {
        val wanted = name.trim()
        set("FN", wanted)
        val parts = first("N")?.value?.let(::splitStructured)?.map(::unescape) ?: return this
        fun part(i: Int) = parts.getOrNull(i).orEmpty().trim()
        if (listOf(part(1), part(0)).filter { it.isNotBlank() }.joinToString(" ") == wanted) return this
        val (family, given) = splitName(wanted)
        return setStructured("N", listOf(family, given, part(2), part(3), part(4)))
    }

    fun write(): String = buildString {
        append("BEGIN:VCARD\r\n")
        for (p in props) {
            val line = buildString {
                if (p.group != null) append(p.group).append('.')
                append(p.name)
                for ((k, v) in p.params) append(';').append(k).append('=').append(v)
                append(':').append(p.value)
            }
            append(fold(line))
        }
        append("END:VCARD\r\n")
    }

    companion object {
        fun parse(text: String): VCard {
            val props = mutableListOf<Property>()
            for (line in unfold(text)) {
                if (line.isBlank()) continue
                val colon = valueColon(line)
                if (colon < 0) continue
                val head = line.substring(0, colon)
                val value = line.substring(colon + 1)
                val segments = splitParams(head)
                var name = segments.first()
                var group: String? = null
                val dot = name.indexOf('.')
                if (dot > 0) {
                    group = name.substring(0, dot)
                    name = name.substring(dot + 1)
                }
                if (name.equals("BEGIN", true) || name.equals("END", true)) continue
                val params = segments.drop(1).map {
                    val eq = it.indexOf('=')
                    if (eq < 0) "TYPE" to it else it.substring(0, eq) to it.substring(eq + 1)
                }
                props += Property(group, name.uppercase(), params, value)
            }
            return VCard(props)
        }

        /** A new card, version 3.0 (what Radicale and most phones read). */
        fun create(uid: String, name: String): VCard = VCard(
            mutableListOf(
                Property(null, "VERSION", emptyList(), "3.0"),
                Property(null, "UID", emptyList(), uid),
                Property(null, "FN", emptyList(), escape(name)),
            ),
        ).also { c ->
            val (family, given) = splitName(name)
            c.setStructured("N", listOf(family, given, "", "", ""))
        }

        /**
         * A one-line name as family and given, the only rule this app has: all
         * of it is the given name up to the last space, and what follows is the
         * family name. Shared by [create] and [rename] so a card cannot be
         * created by one rule and renamed by another.
         */
        private fun splitName(name: String): Pair<String, String> {
            val t = name.trim()
            val space = t.lastIndexOf(' ')
            return if (space > 0) t.substring(space + 1) to t.substring(0, space) else "" to t
        }

        private fun unfold(text: String): List<String> {
            val out = mutableListOf<String>()
            for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
                if ((raw.startsWith(" ") || raw.startsWith("\t")) && out.isNotEmpty()) {
                    out[out.size - 1] = out.last() + raw.substring(1)
                } else {
                    out += raw
                }
            }
            return out
        }

        /** Lines of at most 75 octets, continuation lines starting with a space,
         *  never splitting a multi-byte character - an emoji is two `Char`s. */
        private fun fold(line: String): String = buildString {
            var used = 0
            var at = 0
            while (at < line.length) {
                val pair = line[at].isHighSurrogate() && at + 1 < line.length && line[at + 1].isLowSurrogate()
                val ch = line.substring(at, at + if (pair) 2 else 1)
                at += ch.length
                val size = ch.encodeToByteArray().size
                if (used + size > 75) {
                    append("\r\n ")
                    used = 1
                }
                append(ch)
                used += size
            }
            append("\r\n")
        }

        /** The colon that starts the value: the first one outside a quoted parameter. */
        private fun valueColon(line: String): Int {
            var quoted = false
            for ((i, c) in line.withIndex()) {
                if (c == '"') quoted = !quoted
                if (c == ':' && !quoted) return i
            }
            return -1
        }

        private fun splitParams(head: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var quoted = false
            for (c in head) {
                when {
                    c == '"' -> { quoted = !quoted; cur.append(c) }
                    c == ';' && !quoted -> { out += cur.toString(); cur.clear() }
                    else -> cur.append(c)
                }
            }
            out += cur.toString()
            return out
        }

        /**
         * What the format needs rather than what somebody wrote. `MEMBER` and
         * the ABS variant hold other cards' uuids; `X-ALLO-` is this app's own
         * bookkeeping, and "monthly" should not return everybody whose
         * cadence happens to be monthly.
         */
        private val PLUMBING = setOf(
            "BEGIN", "END", "VERSION", "PRODID", "REV", "UID", "KIND", "CLASS", "SORT-STRING",
            "MEMBER", "X-ADDRESSBOOKSERVER-KIND", "X-ADDRESSBOOKSERVER-MEMBER",
            "PHOTO", "LOGO", "SOUND", "KEY", "X-ALLO-CADENCE",
        )

        fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")

        fun unescape(s: String): String = buildString {
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (val n = s[i + 1]) {
                        'n', 'N' -> append('\n')
                        else -> append(n)
                    }
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }

        /** Splits a structured value on unescaped `;` and unescapes each part. */
        fun splitStructured(v: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var i = 0
            while (i < v.length) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length) {
                    cur.append(c).append(v[i + 1]); i += 2; continue
                }
                if (c == ';') { out += unescape(cur.toString()); cur.clear() } else cur.append(c)
                i++
            }
            out += unescape(cur.toString())
            return out
        }

        /**
         * Splits a list value on unescaped `,` and unescapes each item (#337).
         *
         * Unescaping first and splitting after, which is what a plain
         * `split(',')` does, cuts `Friends\, old` into two items, and the
         * backslash is the card saying that comma is part of the name.
         */
        fun splitList(v: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var i = 0
            while (i < v.length) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length) {
                    cur.append(c).append(v[i + 1]); i += 2; continue
                }
                if (c == ',') { out += unescape(cur.toString()); cur.clear() } else cur.append(c)
                i++
            }
            out += unescape(cur.toString())
            return out
        }

        /** `1980-05-17`, `19800517`, `--0517`, `--05-17`; time parts ignored. */
        fun parseDate(raw: String): Triple<Int?, Int, Int>? {
            val v = raw.substringBefore('T').trim()
            val noYear = Regex("^--(\\d{2})-?(\\d{2})$").find(v)
            if (noYear != null) return Triple(null, noYear.groupValues[1].toInt(), noYear.groupValues[2].toInt()).takeIf { valid(null, it.second, it.third) }
            val full = Regex("^(\\d{4})-?(\\d{2})-?(\\d{2})$").find(v) ?: return null
            val (y, m, d) = full.destructured
            return Triple(y.toInt(), m.toInt(), d.toInt()).takeIf { valid(it.first, it.second, it.third) }
        }

        private fun valid(y: Int?, m: Int, d: Int) = m in 1..12 && d in 1..CivilDate.daysInMonth(y ?: 2000, m)
    }
}
