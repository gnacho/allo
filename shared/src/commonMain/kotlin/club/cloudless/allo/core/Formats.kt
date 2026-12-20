package club.cloudless.allo.core

/**
 * How an amount and a day are written and read back.
 *
 * This is logic, not wording, which is why it lives here rather than beside
 * the translated strings: a translation changes the words around a number, it
 * does not change which character separates the decimals or which of two
 * numbers is the month. Both halves of each pair - the formatter and the
 * parser - have to agree, so they are written next to each other and tested
 * together.
 *
 * The amount itself never passes through any of this: it is stored and sent as
 * an integer of the currency's smallest unit with its ISO code, the same
 * contract the server keeps. Only the text on the screen is locale shaped.
 */
object Formats {

    /**
     * The three things about a reader's locale this app actually formats by.
     *
     * Kept as data rather than read from a platform formatter so the rules are
     * visible, testable on every target, and identical on a phone and on the
     * desktop build.
     */
    data class Style(
        /** Between the units and the decimals: `12,50` or `12.50`. */
        val decimal: Char,
        /** Between thousands: the other one of the two. */
        val group: Char,
        /** Whether a typed day reads `17/5` rather than `5/17`. */
        val dayFirst: Boolean,
    )

    /** Most of the world: comma decimals, day first. */
    val EUROPEAN = Style(decimal = ',', group = '.', dayFirst = true)

    /** English as it is written in the United States. */
    val AMERICAN = Style(decimal = '.', group = ',', dayFirst = false)

    /** Point decimals with the day still first, as in Britain or Japan. */
    val BRITISH = Style(decimal = '.', group = ',', dayFirst = true)

    /**
     * Regions that write Spanish - or anything else - the American way. A
     * Mexican phone is set to `es-MX` and gets the Spanish strings, so going
     * by language alone would hand it `1.234,56`, which reads as a different
     * number there. The list is the Spanish speaking countries that use point
     * decimals, which is Mexico, Central America and most of the Caribbean.
     */
    private val POINT_REGIONS = setOf("US", "MX", "PA", "PR", "DO", "GT", "NI", "SV", "HN", "PH")

    /**
     * Languages that write the point as the decimal separator. Only two of
     * these ship as translations; the rest are here because the phone's locale
     * decides the number, and an English fallback on a Japanese phone should
     * still show the number the way that phone writes it everywhere else.
     */
    private val POINT_LANGUAGES = setOf("en", "ja", "zh", "ko", "th", "he", "iw", "ms", "hi", "ta", "ur")

    /** Regions that put the month before the day. Very nearly only one. */
    private val MONTH_FIRST_REGIONS = setOf("US", "PH")

    /**
     * The style for a language tag's parts, as the UI reads them off the
     * platform. An unknown language gets comma decimals and the day first,
     * because that is what most of the world writes and the strings it will
     * be reading are the English fallback, not an American build.
     */
    fun styleOf(language: String, region: String): Style {
        val lang = language.lowercase()
        val reg = region.uppercase()
        val point = reg in POINT_REGIONS || lang in POINT_LANGUAGES
        // English with no region at all is American: a British or Australian
        // phone says so in its tag, a bare "en" is the default nobody set.
        val monthFirst = reg in MONTH_FIRST_REGIONS || (reg.isEmpty() && lang == "en")
        return when {
            monthFirst -> AMERICAN
            point -> BRITISH
            else -> EUROPEAN
        }
    }

    /**
     * How many decimal places a currency has.
     *
     * A property of the currency, not of the reader: a yen has no cents for
     * anybody and a dinar has three everywhere. Kept as a table rather than
     * asked of a platform formatter so that the phone and the server agree on
     * what a stored integer means.
     */
    fun minorDigits(currency: String): Int = when (currency.uppercase()) {
        "JPY", "KRW", "CLP", "ISK", "VND", "XAF", "XOF", "PYG", "UGX" -> 0
        "BHD", "KWD", "TND", "JOD", "OMR", "IQD", "LYD" -> 3
        else -> 2
    }

    /**
     * Minor units as text, grouped and with the code after it.
     *
     * The ISO code rather than a symbol, deliberately: a debt in a currency
     * whose symbol the phone would place before the number is still a debt,
     * and three letters that are never wrong beat a symbol table that is
     * wrong for the one person holding francs.
     */
    fun money(minor: Long?, currency: String?, style: Style): String {
        if (minor == null) return ""
        val code = currency?.ifBlank { null }?.uppercase() ?: "EUR"
        val digits = minorDigits(code)
        val negative = minor < 0
        // -Long.MIN_VALUE is still negative, so the digits are taken off the
        // string rather than off a negated number.
        val abs = if (negative) minor.toString().drop(1) else minor.toString()
        val padded = abs.padStart(digits + 1, '0')
        val whole = padded.dropLast(digits)
        val fraction = padded.takeLast(digits)
        val sign = if (negative) "-" else ""
        val decimals = if (digits == 0) "" else style.decimal + fraction
        return sign + group(whole, style.group) + decimals + " " + code
    }

    /** Thousands separators into a run of digits, from the right. */
    private fun group(whole: String, separator: Char): String =
        whole.reversed().chunked(3).joinToString(separator.toString()).reversed()

    /**
     * Typed text as minor units, or null when it is not an amount.
     *
     * Deliberately not driven by [Style]: a Spanish keyboard types `12,50` and
     * a numeric keypad types `12.50` for the same amount, and refusing one of
     * them because of the phone's language would make the field unusable for
     * whoever has the other keyboard. The rules, in order:
     *
     *  - with both separators present, the **last** one is the decimal point
     *    and the other is grouping, which is true of `1.234,56` and of
     *    `1,234.56` alike;
     *  - with one separator, it is grouping only when it could be: exactly
     *    three digits after it and one to three before. So `1.234` euros is a
     *    thousand two hundred and thirty four, while `1.23` is one and a bit;
     *  - in a currency with three decimals, three digits is the precision, so
     *    `1.500` dinars is one and a half rather than fifteen hundred;
     *  - in a currency with no decimals, every separator is grouping.
     *
     * Extra precision is rounded rather than refused, because the field shows
     * the stored value back and the reader sees what was kept.
     *
     * These are the rules the web app's `parseMoney` already follows, so the
     * same typing means the same amount on both clients.
     */
    fun parseMoney(text: String, currency: String): Long? {
        val cleaned = text.filterNot { it.isWhitespace() }.filter { it.isDigit() || it == ',' || it == '.' || it == '-' }
        if (cleaned.isEmpty() || cleaned == "-") return null
        val negative = cleaned.startsWith("-")
        val body = if (negative) cleaned.drop(1) else cleaned
        // A sign anywhere other than in front is not a number.
        if (body.contains('-')) return null

        val digits = minorDigits(currency)
        val lastComma = body.lastIndexOf(',')
        val lastDot = body.lastIndexOf('.')
        val lastSeparator = maxOf(lastComma, lastDot)

        var whole = body
        var fraction = ""
        if (lastSeparator >= 0 && digits > 0) {
            val head = body.substring(0, lastSeparator)
            val tail = body.substring(lastSeparator + 1)
            val bothPresent = lastComma >= 0 && lastDot >= 0
            val couldBeGrouping = tail.length == 3 && digits != 3 &&
                head.isNotEmpty() && head.length <= 3 && head.all { it.isDigit() }
            if (tail.isNotEmpty() && (bothPresent || !couldBeGrouping)) {
                whole = head
                fraction = tail
            }
        }

        // Whatever is left of the decimal point is digits and grouping only.
        whole = whole.filter { it != '.' && it != ',' }
        if (!whole.all { it.isDigit() } || !fraction.all { it.isDigit() }) return null
        if (whole.isEmpty() && fraction.isEmpty()) return null

        var unit = 1L
        repeat(digits) { unit *= 10 }
        val minor = (whole.ifEmpty { "0" }.toLongOrNull() ?: return null) * unit + scaleFraction(fraction, digits)
        return if (negative) -minor else minor
    }

    /** Decimal digits as minor units, rounding half up when there are too many. */
    private fun scaleFraction(fraction: String, digits: Int): Long {
        if (digits == 0 || fraction.isEmpty()) return 0
        val kept = fraction.take(digits).padEnd(digits, '0').toLongOrNull() ?: 0
        val next = fraction.getOrNull(digits)
        return if (next != null && next >= '5') kept + 1 else kept
    }

    /**
     * A day as it is typed: `17/5/1980`, or `17/5` when the year is unknown.
     *
     * The same function builds the field's own example, so the placeholder
     * cannot drift away from what the parser accepts.
     */
    fun formatDay(year: Int?, month: Int, day: Int, style: Style): String {
        val first = if (style.dayFirst) day else month
        val second = if (style.dayFirst) month else day
        return if (year != null) "$first/$second/$year" else "$first/$second"
    }

    /**
     * As much of a date as is remembered, the way the life event field takes
     * it back: `1998`, `6/1998`, `5/6/1998`. The year is always last, so only
     * the complete form has an order to get right.
     */
    fun formatWhen(year: Int, month: Int?, day: Int?, style: Style): String = when {
        month == null -> "$year"
        day == null -> "$month/$year"
        else -> formatDay(year, month, day, style)
    }

    /**
     * A typed day as year (or null), month, day; null when it is not a real
     * day. Never goes through a time zone.
     *
     * Accepts the reader's order first and ISO always. When the reader's order
     * gives a day that cannot exist and the other order gives one that can,
     * the other order is taken: somebody who learnt to write `17/5` and reads
     * the app in English was told "that is not a real day", which is true of
     * the 17th month and useless as an answer. The swap only happens where
     * there is nothing to be ambiguous about - `5/6` is read as the field says
     * it will be read, and the example above it says which that is.
     */
    fun parseDay(text: String, style: Style): Triple<Int?, Int, Int>? {
        val t = text.trim()
        isoDay(t)?.let { return it }
        val m = Regex("^(\\d{1,2})[/.-](\\d{1,2})(?:[/.-](\\d{4}))?$").find(t) ?: return null
        val (a, b, y) = m.destructured
        val year = y.toIntOrNull()
        val first = a.toInt()
        val second = b.toInt()
        val asRead = if (style.dayFirst) valid(year, second, first) else valid(year, first, second)
        if (asRead != null) return asRead
        return if (style.dayFirst) valid(year, first, second) else valid(year, second, first)
    }

    /** `1980-05-17`, which is unambiguous in every locale and is what a machine wrote. */
    private fun isoDay(t: String): Triple<Int?, Int, Int>? =
        Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(t)?.let { m ->
            val (y, mo, d) = m.destructured
            valid(y.toInt(), mo.toInt(), d.toInt())
        }

    private fun valid(year: Int?, month: Int, day: Int): Triple<Int?, Int, Int>? =
        if (month in 1..12 && day in 1..CivilDate.daysInMonth(year ?: 2000, month)) Triple(year, month, day) else null
}
