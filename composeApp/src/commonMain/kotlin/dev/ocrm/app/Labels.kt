package dev.ocrm.app

import androidx.compose.runtime.Composable
import dev.ocrm.app.resources.*
import dev.ocrm.core.Item
import dev.ocrm.core.JsonValue
import dev.ocrm.core.Kind
import dev.ocrm.core.LifeEvents
import dev.ocrm.core.Relationships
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

/**
 * Wording for a relationship type. Unknown slugs come back as they are: a row
 * written by a newer server has to stay readable and deletable, not blank.
 */
@Composable
fun relationshipLabel(slug: String?): String = when (slug) {
    "parent" -> stringResource(Res.string.rel_parent)
    "child" -> stringResource(Res.string.rel_child)
    "sibling" -> stringResource(Res.string.rel_sibling)
    "grandparent" -> stringResource(Res.string.rel_grandparent)
    "grandchild" -> stringResource(Res.string.rel_grandchild)
    "uncle_aunt" -> stringResource(Res.string.rel_uncle_aunt)
    "nephew_niece" -> stringResource(Res.string.rel_nephew_niece)
    "cousin" -> stringResource(Res.string.rel_cousin)
    "godparent" -> stringResource(Res.string.rel_godparent)
    "godchild" -> stringResource(Res.string.rel_godchild)
    "spouse" -> stringResource(Res.string.rel_spouse)
    "partner" -> stringResource(Res.string.rel_partner)
    "ex_spouse" -> stringResource(Res.string.rel_ex_spouse)
    "friend" -> stringResource(Res.string.rel_friend)
    "best_friend" -> stringResource(Res.string.rel_best_friend)
    "boss" -> stringResource(Res.string.rel_boss)
    "subordinate" -> stringResource(Res.string.rel_subordinate)
    "colleague" -> stringResource(Res.string.rel_colleague)
    "mentor" -> stringResource(Res.string.rel_mentor)
    "mentee" -> stringResource(Res.string.rel_mentee)
    "neighbour" -> stringResource(Res.string.rel_neighbour)
    "teacher" -> stringResource(Res.string.rel_teacher)
    "student" -> stringResource(Res.string.rel_student)
    else -> slug.orEmpty()
}

/**
 * The wording of the life event catalogue, the web app's word for word
 * (`event-labels.ts`), so the two clients do not name the same event twice.
 */
@Composable
fun eventTypeLabel(slug: String?): String = when (slug) {
    "new_job" -> stringResource(Res.string.ev_new_job)
    "left_job" -> stringResource(Res.string.ev_left_job)
    "promotion" -> stringResource(Res.string.ev_promotion)
    "retired" -> stringResource(Res.string.ev_retired)
    "moved" -> stringResource(Res.string.ev_moved)
    "bought_home" -> stringResource(Res.string.ev_bought_home)
    "married" -> stringResource(Res.string.ev_married)
    "engaged" -> stringResource(Res.string.ev_engaged)
    "separated" -> stringResource(Res.string.ev_separated)
    "child_born" -> stringResource(Res.string.ev_child_born)
    "bereavement" -> stringResource(Res.string.ev_bereavement)
    "surgery" -> stringResource(Res.string.ev_surgery)
    "diagnosis" -> stringResource(Res.string.ev_diagnosis)
    "recovered" -> stringResource(Res.string.ev_recovered)
    "started_studies" -> stringResource(Res.string.ev_started_studies)
    "graduated" -> stringResource(Res.string.ev_graduated)
    "trip" -> stringResource(Res.string.ev_trip)
    "other" -> stringResource(Res.string.ev_other)
    // Somebody's data, from a server that knows an event this build does not.
    else -> slug.orEmpty()
}

@Composable
fun eventGroupLabel(group: String): String = when (group) {
    LifeEvents.WORK -> stringResource(Res.string.ev_group_work)
    LifeEvents.HOME -> stringResource(Res.string.ev_group_home)
    LifeEvents.FAMILY -> stringResource(Res.string.ev_group_family)
    LifeEvents.HEALTH -> stringResource(Res.string.ev_group_health)
    LifeEvents.EDUCATION -> stringResource(Res.string.ev_group_education)
    LifeEvents.TRAVEL -> stringResource(Res.string.ev_group_travel)
    else -> stringResource(Res.string.ev_group_other)
}

@Composable
fun moodLabel(mood: String?): String = when (mood) {
    "great" -> stringResource(Res.string.mood_great)
    "good" -> stringResource(Res.string.mood_good)
    "ok" -> stringResource(Res.string.mood_ok)
    "down" -> stringResource(Res.string.mood_down)
    "awful" -> stringResource(Res.string.mood_awful)
    else -> mood.orEmpty()
}

/**
 * The date of a life event, which may be a year, a month or a day. Shown as
 * what is known and no more: padding a year out to the first of January reads
 * as a date somebody gave.
 */
@Composable
fun eventDate(d: JsonValue.Obj?): String {
    val year = d?.long("year") ?: return ""
    val month = d.long("month")?.toInt() ?: return "$year"
    val day = d.long("day")?.toInt()
        ?: return stringResource(Res.string.date_month_year, longMonth(month), year.toInt())
    return stringResource(Res.string.date_day_month_year, day, longMonth(month), year.toInt())
}

@Composable
fun relationshipGroupLabel(group: String): String = when (group) {
    Relationships.FAMILY -> stringResource(Res.string.rel_group_family)
    Relationships.ROMANTIC -> stringResource(Res.string.rel_group_romantic)
    Relationships.FRIENDSHIP -> stringResource(Res.string.rel_group_friendship)
    Relationships.WORK -> stringResource(Res.string.rel_group_work)
    else -> stringResource(Res.string.rel_group_other)
}

/**
 * A one-line title for any row.
 *
 * [nameOf] resolves a vCard UID to a name. A relationship stores the other end
 * as a UID when that person has a contact sheet, and a UID is not a title:
 * without this the row showed the slug instead of the person.
 */
@Composable
fun itemTitle(i: Item, nameOf: (String) -> String? = { null }): String {
    val d = i.data
    val raw = when (i.kind) {
        Kind.NOTE -> d.string("title")?.ifBlank { null } ?: d.string("body").orEmpty().lineSequence().firstOrNull().orEmpty()
        Kind.ACTIVITY -> d.string("summary")?.ifBlank { null } ?: activityLabel(d.string("kind"))
        Kind.TASK -> d.string("title").orEmpty()
        Kind.DATE, Kind.REMINDER -> d.string("label").orEmpty()
        Kind.GIFT -> d.string("name").orEmpty()
        Kind.DEBT -> listOf(money(d.long("amount"), d.string("currency")), d.string("reason").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        Kind.PET -> d.string("name").orEmpty()
        // The other person, which is what the row is about. The type goes in
        // the subtitle; when there is no name to show at all - a UID whose
        // contact has not synced yet - the type is better than nothing.
        Kind.RELATIONSHIP -> otherEnd(d, nameOf) ?: relationshipLabel(d.string("type"))
        // A title is optional on both: "Moved house" or the day it is about
        // says more than the word "life event" repeated down a list.
        Kind.LIFE_EVENT -> d.string("title")?.ifBlank { null } ?: eventTypeLabel(d.string("type"))
        Kind.JOURNAL_ENTRY -> d.string("title")?.ifBlank { null }
            ?: d.string("body").orEmpty().lineSequence().firstOrNull().orEmpty()
    }
    return if (raw.isBlank()) kindLabel(i.kind) else raw
}

/**
 * The person at the other end of a relationship row: the name of the contact
 * it points at, or the free text name for somebody with no contact sheet.
 * Null when neither can be shown.
 */
fun otherEnd(d: JsonValue.Obj, nameOf: (String) -> String?): String? =
    d.string("other")?.takeIf { it.isNotBlank() }?.let(nameOf)?.takeIf { it.isNotBlank() }
        ?: d.string("other_name")?.takeIf { it.isNotBlank() }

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
