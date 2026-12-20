package dev.ocrm.app

import androidx.compose.runtime.Composable
import dev.ocrm.app.resources.*
import dev.ocrm.core.Item
import dev.ocrm.core.JsonValue
import dev.ocrm.core.Kind
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Wording for the server's slugs. The web app's catalogue
 *  (`relationship-types`, `pet-species`) has more; these cover the lists. */

@Composable
fun kindLabel(k: Kind): String = stringResource(when (k) {
    Kind.NOTE -> Res.string.kind_note
    Kind.DATE -> Res.string.kind_date
    Kind.REMINDER -> Res.string.kind_reminder
    Kind.ACTIVITY -> Res.string.kind_interaction
    Kind.TASK -> Res.string.kind_task
    Kind.RELATIONSHIP -> Res.string.kind_relationship
    Kind.GIFT -> Res.string.kind_gift
    Kind.DEBT -> Res.string.kind_debt
    Kind.PET -> Res.string.kind_pet
    Kind.LIFE_EVENT -> Res.string.kind_life_event
    Kind.JOURNAL_ENTRY -> Res.string.kind_journal
})

val ACTIVITY_KINDS: List<Pair<String, StringResource>> = listOf(
    "call" to Res.string.activity_kind_call,
    "meeting" to Res.string.activity_kind_meeting,
    "message" to Res.string.activity_kind_message,
    "email" to Res.string.activity_kind_email,
    "letter" to Res.string.activity_kind_letter,
    "other" to Res.string.activity_kind_other,
)

@Composable
fun activityLabel(slug: String?): String =
    stringResource(ACTIVITY_KINDS.firstOrNull { it.first == slug }?.second ?: Res.string.kind_interaction)

val SPECIES: List<Pair<String, StringResource>> = listOf(
    "dog" to Res.string.species_dog,
    "cat" to Res.string.species_cat,
    "bird" to Res.string.species_bird,
    "fish" to Res.string.species_fish,
    "reptile" to Res.string.species_reptile,
    "rabbit" to Res.string.species_rabbit,
    "rodent" to Res.string.species_rodent,
    "horse" to Res.string.species_horse,
    "other" to Res.string.species_other,
)

@Composable
fun speciesLabel(slug: String?): String =
    stringResource(SPECIES.firstOrNull { it.first == slug }?.second ?: Res.string.kind_pet)

val FREQUENCIES: List<Pair<String, StringResource>> = listOf(
    "once" to Res.string.frequency_once,
    "weekly" to Res.string.frequency_weekly,
    "monthly" to Res.string.frequency_monthly,
    "yearly" to Res.string.frequency_yearly,
)

@Composable
fun frequencyLabel(slug: String?, every: Long?): String {
    val n = (every ?: 1).toInt()
    return when (slug) {
        "daily" -> pluralStringResource(Res.plurals.every_n_days, n, n)
        "weekly" -> pluralStringResource(Res.plurals.every_n_weeks, n, n)
        "monthly" -> pluralStringResource(Res.plurals.every_n_months, n, n)
        "yearly" -> pluralStringResource(Res.plurals.every_n_years, n, n)
        else -> stringResource(Res.string.frequency_once)
    }
}

/** Amounts are integer minor units with an ISO code, as on the server and
 *  in the web app (`src/utils/money.ts`); never a float. */
fun minorDigits(currency: String): Int = when (currency.uppercase()) {
    "JPY", "KRW", "CLP", "ISK", "VND", "XAF", "XOF", "PYG", "UGX" -> 0
    "BHD", "KWD", "TND", "JOD", "OMR", "IQD", "LYD" -> 3
    else -> 2
}

fun money(amount: Long?, currency: String?): String {
    if (amount == null) return ""
    val code = currency?.ifBlank { null } ?: "EUR"
    val digits = minorDigits(code)
    val neg = amount < 0
    val abs = if (neg) -amount else amount
    var div = 1L
    repeat(digits) { div *= 10 }
    val whole = (abs / div).toString()
    val frac = if (digits == 0) "" else "," + (abs % div).toString().padStart(digits, '0')
    return (if (neg) "-" else "") + whole + frac + " " + code
}

/** "12,50" or "12.5" in the currency's minor units; null when not a number. */
fun parseMoney(text: String, currency: String): Long? {
    val t = text.trim().replace(" ", "").replace(',', '.')
    val m = Regex("^(\\d+)(?:\\.(\\d+))?$").find(t) ?: return null
    val digits = minorDigits(currency)
    val frac = m.groupValues[2]
    if (frac.length > digits) return null
    var div = 1L
    repeat(digits) { div *= 10 }
    return m.groupValues[1].toLong() * div + (frac.padEnd(digits, '0').ifEmpty { "0" }).toLong()
}

/** A one-line title for any row. */
@Composable
fun itemTitle(i: Item): String {
    val d = i.data
    val raw = when (i.kind) {
        Kind.NOTE -> d.string("title")?.ifBlank { null } ?: d.string("body").orEmpty().lineSequence().firstOrNull().orEmpty()
        Kind.ACTIVITY -> d.string("summary")?.ifBlank { null } ?: activityLabel(d.string("kind"))
        Kind.TASK -> d.string("title").orEmpty()
        Kind.DATE, Kind.REMINDER -> d.string("label").orEmpty()
        Kind.GIFT -> d.string("name").orEmpty()
        Kind.DEBT -> listOf(money(d.long("amount"), d.string("currency")), d.string("reason").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        Kind.PET -> d.string("name").orEmpty()
        Kind.RELATIONSHIP -> d.string("other_name") ?: d.string("type").orEmpty()
        Kind.LIFE_EVENT, Kind.JOURNAL_ENTRY -> d.string("title").orEmpty()
    }
    return if (raw.isBlank()) kindLabel(i.kind) else raw
}

/** `{year, month, day}` objects the server uses for pets' and events' dates. */
fun civilObj(year: Int?, month: Int, day: Int): JsonValue.Obj =
    dev.ocrm.core.jsonObj("year" to year, "month" to month, "day" to day)

/**
 * A date typed the Spanish way: `17/5/1980`, `17/05` (no year) or ISO
 * `1980-05-17`. Returns year (or null), month, day; null if it is not a real
 * day. Never goes through a time zone.
 */
fun parseDayInput(text: String): Triple<Int?, Int, Int>? {
    val t = text.trim()
    Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(t)?.let { m ->
        val (y, mo, d) = m.destructured
        return valid(y.toInt(), mo.toInt(), d.toInt())
    }
    val m = Regex("^(\\d{1,2})[/.-](\\d{1,2})(?:[/.-](\\d{4}))?$").find(t) ?: return null
    val (d, mo, y) = m.destructured
    return valid(y.toIntOrNull(), mo.toInt(), d.toInt())
}

private fun valid(y: Int?, m: Int, d: Int): Triple<Int?, Int, Int>? =
    if (m in 1..12 && d in 1..dev.ocrm.core.CivilDate.daysInMonth(y ?: 2000, m)) Triple(y, m, d) else null

fun formatDayInput(y: Int?, m: Int, d: Int) = if (y != null) "$d/$m/$y" else "$d/$m"
