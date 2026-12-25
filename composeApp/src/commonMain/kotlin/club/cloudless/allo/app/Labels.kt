package club.cloudless.allo.app

import androidx.compose.runtime.Composable
import club.cloudless.allo.app.resources.*
import androidx.compose.ui.text.intl.Locale
import club.cloudless.allo.core.Cadence
import club.cloudless.allo.core.Export
import club.cloudless.allo.core.Formats
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LifeEvents
import club.cloudless.allo.core.Relationships
import club.cloudless.allo.core.Titles
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// Wording for the server's slugs. The web app's catalogue
// (`relationship-types`, `pet-species`) has more; these cover the lists.

/** How often somebody is worth hearing from. Null is the default and is
 *  worded as a choice ("never remind me") rather than as a blank. */
@Composable
fun cadenceLabel(c: Cadence?): String = stringResource(when (c) {
    null -> Res.string.cadence_none
    Cadence.WEEKLY -> Res.string.cadence_weekly
    Cadence.MONTHLY -> Res.string.cadence_monthly
    Cadence.QUARTERLY -> Res.string.cadence_quarterly
    Cadence.YEARLY -> Res.string.cadence_yearly
})

/** The days of the week, 1 Monday to 7 Sunday, as the digest counts them. */
@Composable
fun weekdayName(d: Int): String = stringResource(when (d) {
    1 -> Res.string.weekday_monday
    2 -> Res.string.weekday_tuesday
    3 -> Res.string.weekday_wednesday
    4 -> Res.string.weekday_thursday
    5 -> Res.string.weekday_friday
    6 -> Res.string.weekday_saturday
    else -> Res.string.weekday_sunday
})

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

/**
 * What an important date is, as the form offers it. The same four as
 * `ItemForm` and `ReminderWorker`; unknown wire values read as a birthday,
 * which is what the server defaults to and the overwhelming majority of them.
 */
@Composable
fun dateKindLabel(slug: String?): String = when (slug) {
    "anniversary" -> stringResource(Res.string.date_kind_anniversary)
    "deceased" -> stringResource(Res.string.date_kind_deceased)
    "custom" -> stringResource(Res.string.date_kind_other)
    else -> stringResource(Res.string.date_kind_birthday)
}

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

/**
 * How this reader writes numbers and days, read off the platform the same way
 * the strings themselves are picked.
 *
 * Not a `CompositionLocal` and not a parameter: the rules are in [Formats] and
 * what is needed here is only which locale is in front of us, which is the
 * same question Compose Resources answers when it chooses `values-es`. Doing
 * it as a plain call also keeps it usable inside `remember {}`, where a form
 * builds its initial text and a `@Composable` cannot be called.
 */
fun formats(): Formats.Style = Locale.current.let { Formats.styleOf(it.language, it.region) }

/** Amounts are integer minor units with an ISO code, as on the server and
 *  in the web app (`src/utils/money.ts`); never a float. */
fun minorDigits(currency: String): Int = Formats.minorDigits(currency)

fun money(amount: Long?, currency: String?): String = Formats.money(amount, currency, formats())

/** "12,50", "12.50" or "1.234,56" in the currency's minor units; null when not a number. */
fun parseMoney(text: String, currency: String): Long? = Formats.parseMoney(text, currency)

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
fun eventDate(d: JsonValue.Obj?): String = when (val when_ = Titles.eventDate(d)) {
    Titles.EventDate.None -> ""
    is Titles.EventDate.Year -> "${when_.year}"
    is Titles.EventDate.MonthYear ->
        stringResource(Res.string.date_month_year, longMonth(when_.month), when_.year)
    is Titles.EventDate.DayMonthYear ->
        stringResource(Res.string.date_day_month_year, when_.day, longMonth(when_.month), when_.year)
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
 * A one-line title for any row, in this phone's language.
 *
 * The rule - which field wins, and what a blank one falls back to - is
 * `Titles.of`, in `shared`, where a test can reach it. This is the part that
 * needs resources, and it is all this is: #51 happened because the two were
 * the same function and only the drawing half was ever looked at.
 */
@Composable
fun itemTitle(i: Item, nameOf: (String) -> String? = { null }): String {
    val slugs = slugLabels()
    val unknownEnd = stringResource(Res.string.rel_unknown_end)
    val name = { fallback: String ->
        Titles.of(i, nameOf = nameOf, slug = { slugs[it] ?: it }, unknownEnd = unknownEnd, fallback = fallback)
    }
    // A debt is read for its amount before anything else, and the subtitle
    // underneath carries the direction rather than the money, so the title is
    // the only place it appears in a list. The export puts it in a field of
    // its own instead, where there is room.
    if (i.kind != Kind.DEBT) return name(kindLabel(i.kind))
    val amount = money(i.data.long("amount"), i.data.string("currency"))
    return listOf(amount, name("")).filter { it.isNotBlank() }
        .joinToString(" · ").ifBlank { kindLabel(i.kind) }
}

/**
 * Every slug the server uses, named, in one map.
 *
 * A map rather than a function because the answer is needed from inside plain
 * lambdas - `Titles.of` takes one - and `stringResource` can only be read
 * while there is a composition to read it in. Built from the same catalogues
 * the forms offer, so a type somebody can record is a type that can be named,
 * and an unknown slug comes back as itself rather than as a blank.
 */
@Composable
fun slugLabels(): Map<String, String> = buildMap {
    ACTIVITY_KINDS.forEach { put(it.first, stringResource(it.second)) }
    SPECIES.forEach { put(it.first, stringResource(it.second)) }
    FREQUENCIES.forEach { put(it.first, stringResource(it.second)) }
    Relationships.catalogue.forEach { put(it.slug, relationshipLabel(it.slug)) }
    LifeEvents.catalogue.forEach { put(it.slug, eventTypeLabel(it.slug)) }
    for (slug in listOf("birthday", "anniversary", "deceased", "custom")) put(slug, dateKindLabel(slug))
    put("idea", stringResource(Res.string.gift_status_idea))
    put("given", stringResource(Res.string.gift_status_given))
    put("received", stringResource(Res.string.gift_status_received))
    put("they_owe", stringResource(Res.string.debt_they_owe))
    put("i_owe", stringResource(Res.string.debt_i_owe))
}

/**
 * Every word the export needs, in this phone's language.
 *
 * The document's structure lives in `core/Export.kt`, which is where it can be
 * tested; the wording lives here, which is where the resources are.
 */
@Composable
fun exportWords(): Export.Words {
    val slugs = slugLabels()
    // The plural forms the sheets already use, read once with their `%1$d`
    // still in them: the number is per row, so it is put in per row, while
    // which words to put it between is decided here, where the words live.
    val everyOf = mapOf(
        "daily" to pluralStringResource(Res.plurals.every_n_days, 2),
        "weekly" to pluralStringResource(Res.plurals.every_n_weeks, 2),
        "monthly" to pluralStringResource(Res.plurals.every_n_months, 2),
        "yearly" to pluralStringResource(Res.plurals.every_n_years, 2),
    )
    return Export.Words(
        title = stringResource(Res.string.app_name),
        exportedOn = stringResource(Res.string.export_made_on),
        people = stringResource(Res.string.export_people),
        entries = stringResource(Res.string.export_entries),
        contents = stringResource(Res.string.export_contents),
        withoutPerson = stringResource(Res.string.export_without_person),
        phone = stringResource(Res.string.export_phone),
        email = stringResource(Res.string.export_email),
        organization = stringResource(Res.string.export_organization),
        address = stringResource(Res.string.export_address),
        website = stringResource(Res.string.export_website),
        nickname = stringResource(Res.string.export_nickname),
        groups = stringResource(Res.string.export_groups),
        note = stringResource(Res.string.export_note),
        type = stringResource(Res.string.export_type),
        due = stringResource(Res.string.export_date),
        next = stringResource(Res.string.export_next),
        amount = stringResource(Res.string.export_amount),
        status = stringResource(Res.string.export_status),
        settled = stringResource(Res.string.export_settled),
        done = stringResource(Res.string.export_finished),
        born = stringResource(Res.string.export_born),
        repeats = stringResource(Res.string.export_repeats),
        about = stringResource(Res.string.export_about),
        nobody = stringResource(Res.string.export_no_name),
        howOften = stringResource(Res.string.cadence_title),
        cadences = Cadence.entries.associateWith { cadenceLabel(it) },
        unknownEnd = stringResource(Res.string.rel_unknown_end),
        kinds = Kind.entries.associateWith { kindLabel(it) },
        moods = Journal.moods.associateWith { moodLabel(it) },
        mood = stringResource(Res.string.export_mood),
        place = stringResource(Res.string.export_place),
        breed = stringResource(Res.string.export_breed),
        whoWasThere = stringResource(Res.string.ev_who_was_there),
        mentions = stringResource(Res.string.jr_mentions),
        every = { slug, n -> everyOf[slug]?.replace("%1${'$'}d", n.toString()) },
        slug = { slugs[it] ?: it },
    )
}

/** `{year, month, day}` objects the server uses for pets' and events' dates. */
fun civilObj(year: Int?, month: Int, day: Int): JsonValue.Obj =
    club.cloudless.allo.core.jsonObj("year" to year, "month" to month, "day" to day)

/**
 * A date typed in the reader's order - `17/5/1980` or `5/17/1980` - or ISO
 * `1980-05-17`. Returns year (or null), month, day; null if it is not a real
 * day. Never goes through a time zone. Rules and the fallback between the two
 * orders: [Formats.parseDay].
 */
fun parseDayInput(text: String): Triple<Int?, Int, Int>? = Formats.parseDay(text, formats())

fun formatDayInput(y: Int?, m: Int, d: Int) = Formats.formatDay(y, m, d, formats())

/**
 * The example a date field shows, built by the formatter itself so that the
 * two cannot disagree. 17 May 1980 reads differently in each order, which is
 * the point of showing it.
 */
fun dayExample(withYear: Boolean): String = formatDayInput(if (withYear) 1980 else null, 5, 17)
