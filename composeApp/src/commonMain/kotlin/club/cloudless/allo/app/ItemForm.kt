package club.cloudless.allo.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Names
import club.cloudless.allo.core.Participants
import club.cloudless.allo.core.Rhythm
import club.cloudless.allo.core.Tasks
import club.cloudless.allo.core.jsonObj
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The form for one row, in a sheet of its own: every place that opens a row to
 * change it, and the screen that files what another app shared.
 */
@OptIn(ExperimentalTime::class)
@Composable
fun ItemForm(
    kind: Kind,
    existing: Item?,
    today: CivilDate,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    /**
     * Fields to open with, for a row that does not exist yet: text shared from
     * another app arrives this way. Not an [existing] row with a blank id,
     * because "is this row new" is what decides the heading, the buttons and
     * whether the form says the row is not synced yet - and the answer here is
     * yes, it is new.
     */
    prefill: JsonValue.Obj? = null,
    book: List<Feed.Person> = emptyList(),
    owner: String? = null,
    onSave: (JsonValue.Obj) -> Unit,
) = FormSheet(onDismiss) {
    Text(kindLabel(kind), style = MaterialTheme.typography.titleLarge)
    ItemFields(
        kind = kind, existing = existing, today = today, now = remember { Clock.System.now().epochSeconds },
        prefill = prefill, book = book, owner = owner, onDelete = onDelete, onSave = onSave,
    )
}

/**
 * One form for every kind of row, writing the server's input fields. Used to
 * add (existing = null) and to edit; a row is only ever saved whole.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.ItemFields(
    kind: Kind,
    existing: Item?,
    today: CivilDate,
    now: Long,
    /** As in [ItemForm]. */
    prefill: JsonValue.Obj? = null,
    /**
     * The address book, so an activity's "with" picker can name people. Empty
     * for kinds and callers that never need it.
     */
    book: List<Feed.Person> = emptyList(),
    /**
     * The contact the row is filed under, for an activity: the owner, who is
     * always one of the participants and is not offered again by the picker.
     */
    owner: String? = null,
    /**
     * The title and the text somebody has already typed, when the form is one
     * of several they can move between, and where to put what they type next.
     */
    typed: Pair<String, String> = "" to "",
    onTyped: (Pair<String, String>) -> Unit = {},
    onDelete: (() -> Unit)? = null,
    onSave: (JsonValue.Obj) -> Unit,
) {
    val d = existing?.asWritten ?: prefill
    fun s(key: String) = d?.string(key).orEmpty()
    /** `{year, month, day}` stored under [key] (pets' born and died). */
    fun civilField(key: String): String = d?.obj(key)?.let { o ->
        val m = o.long("month")?.toInt() ?: return@let null
        formatDayInput(o.long("year")?.toInt(), m, o.long("day")?.toInt() ?: 1)
    }.orEmpty()
    /** year, month, day as fields of the row (dates and reminders). */
    fun flatDate(): String {
        val m = d?.long("month")?.toInt() ?: return ""
        return formatDayInput(d.long("year")?.toInt(), m, d.long("day")?.toInt() ?: 1)
    }

    var text1 by remember { mutableStateOf(when (kind) {
        Kind.ACTIVITY -> s("summary"); Kind.NOTE, Kind.TASK -> s("title"); Kind.REMINDER, Kind.DATE -> s("label")
        Kind.PET, Kind.GIFT -> s("name"); Kind.DEBT -> s("reason"); else -> "" }.ifEmpty { typed.first }) }
    var text2 by remember { mutableStateOf(when (kind) {
        Kind.ACTIVITY, Kind.TASK -> s("description"); Kind.NOTE -> s("body"); Kind.PET, Kind.GIFT -> s("note")
        Kind.DEBT -> d?.long("amount")?.let { money(it, s("currency")).substringBefore(' ') }.orEmpty()
        else -> "" }.ifEmpty { typed.second }) }
    var choice by remember { mutableStateOf(when (kind) {
        Kind.ACTIVITY -> s("kind").ifEmpty { "call" }; Kind.REMINDER -> s("frequency").ifEmpty { "yearly" }
        Kind.DATE -> s("kind").ifEmpty { "birthday" }; Kind.PET -> s("species").ifEmpty { "dog" }
        Kind.GIFT -> s("status").ifEmpty { "idea" }; Kind.DEBT -> s("direction").ifEmpty { "they_owe" }; else -> "" }) }
    var date by remember { mutableStateOf(when (kind) {
        Kind.REMINDER, Kind.DATE -> flatDate()
        Kind.PET -> civilField("born")
        Kind.TASK -> d?.long("due_at")?.let { CivilDate.ofEpochSecond(it) }?.let { formatDayInput(it.year, it.month, it.day) }.orEmpty()
        else -> "" }) }
    // The day of an interaction, which used to be the moment it was typed: a
    // call written down the morning after moved to the morning after, and the
    // rhythm it was meant to reset was reset a day late.
    val heldAt = d?.long("happened_at")
    var happened by remember { mutableStateOf(heldAt?.let { Rhythm.dayOf(it, today, now) } ?: today) }
    var picking by remember { mutableStateOf(false) }
    var settled by remember { mutableStateOf(s("status") == "settled") }

    // Who else was at an activity, besides the sheet's person (#59). The list
    // the server replaces wholesale on a PUT, so an edit offers the same
    // choices a new activity does.
    val ownerUid = owner ?: d?.string("contact")
    val guests = remember(existing) {
        mutableStateListOf<String>().also { list -> list.addAll(d?.let { Participants.guests(it, ownerUid) }.orEmpty()) }
    }
    var withQuery by remember { mutableStateOf("") }

    val withMatches = remember(withQuery, book, guests.size) {
        val already = guests.toSet() + listOfNotNull(ownerUid)
        Names.search(withQuery, book.filter { it.uid !in already }, limit = 6) { it.name }
    }

    val parsedDate = if (date.isBlank()) null else parseDayInput(date)
    val dateBad = date.isNotBlank() && parsedDate == null
    val currency = s("currency").ifEmpty { "EUR" }
    val amount = if (kind == Kind.DEBT) parseMoney(text2, currency) else null

    val ready = when (kind) {
        Kind.REMINDER, Kind.DATE -> text1.isNotBlank() && parsedDate != null && (choice != "once" || parsedDate.first != null)
        Kind.DEBT -> amount != null && amount > 0
        Kind.NOTE -> text1.isNotBlank() || text2.isNotBlank()
        else -> text1.isNotBlank()
    } && !dateBad

    fun build(): JsonValue.Obj {
        val base = d ?: jsonObj()
        fun put(vararg p: Pair<String, Any?>) = JsonValue.Obj(LinkedHashMap(base.fields).also { m -> p.forEach { (k, v) -> m[k] = club.cloudless.allo.core.toJson(v) } })
        return when (kind) {
            Kind.ACTIVITY -> put("kind" to choice, "summary" to text1.trim(), "description" to text2.trim(), 
                // Left exactly as it was when the day was not touched: the
                // server's own time of day is not this form's to round.
                "happened_at" to (heldAt?.takeIf { Rhythm.dayOf(it, today, now) == happened } ?: Rhythm.happenedOn(happened, today, now)),
                "participants" to Participants.list(ownerUid, guests))
            Kind.NOTE -> put("title" to text1.trim(), "body" to text2.trim())
            Kind.TASK -> put("title" to text1.trim(), "description" to text2.trim(),
                "due_at" to parsedDate?.let { (y, m, dd) -> Tasks.dueAt(y, m, dd, today) },
                "completed" to (d?.long("completed_at") != null))
            Kind.REMINDER -> put("label" to text1.trim(), "frequency" to choice, "recur_every" to (d?.long("recur_every") ?: 1),
                "year" to parsedDate!!.first, "month" to parsedDate.second, "day" to parsedDate.third)
            Kind.DATE -> put("label" to text1.trim(), "kind" to choice, "year" to parsedDate!!.first, "month" to parsedDate.second, "day" to parsedDate.third)
            Kind.PET -> put("name" to text1.trim(), "species" to choice, "note" to text2.trim(),
                "born" to parsedDate?.let { (y, m, dd) -> civilObj(y, m, dd) })
            Kind.GIFT -> put("name" to text1.trim(), "status" to choice, "note" to text2.trim())
            Kind.DEBT -> put("direction" to choice, "amount" to amount, "currency" to currency, "reason" to text1.trim(),
                "status" to if (settled) "settled" else "outstanding")
            else -> base
        }
    }

    val chips: List<Pair<String, StringResource>> = when (kind) {
        Kind.ACTIVITY -> ACTIVITY_KINDS
        Kind.REMINDER -> FREQUENCIES
        Kind.DATE -> listOf("birthday" to Res.string.date_kind_birthday, "anniversary" to Res.string.date_kind_anniversary, "deceased" to Res.string.date_kind_deceased, "custom" to Res.string.date_kind_other)
        Kind.PET -> SPECIES
        Kind.GIFT -> listOf("idea" to Res.string.gift_status_idea, "given" to Res.string.gift_status_given, "received" to Res.string.gift_status_received)
        Kind.DEBT -> listOf("they_owe" to Res.string.debt_they_owe, "i_owe" to Res.string.debt_i_owe)
        else -> emptyList()
    }
    if (kind == Kind.ACTIVITY) {
        WayPicker(choice) { choice = it }
        FieldLabel(stringResource(Res.string.log_when))
        DayPicker(happened, today, onPick = { happened = it }, onOther = { picking = true })
    } else if (chips.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((slug, label) in chips) FilterChip(selected = choice == slug, onClick = { choice = slug }, label = { Text(stringResource(label)) })
        }
    }
    val label1 = when (kind) {
        Kind.ACTIVITY -> stringResource(Res.string.form_what_happened); Kind.NOTE, Kind.TASK -> stringResource(Res.string.form_title); Kind.REMINDER -> stringResource(Res.string.form_remind_me)
        Kind.DATE -> stringResource(Res.string.form_date_name); Kind.PET -> stringResource(Res.string.form_name); Kind.GIFT -> stringResource(Res.string.form_gift); Kind.DEBT -> stringResource(Res.string.form_reason); else -> ""
    }
    OutlinedTextField(text1, { text1 = it; onTyped(it to typed.second) }, label = { Text(label1) }, shape = FIELD, modifier = Modifier.fillMaxWidth())
    if (kind in setOf(Kind.REMINDER, Kind.DATE, Kind.PET, Kind.TASK)) {
        OutlinedTextField(
            date, { date = it },
            label = { Text(when (kind) { Kind.PET -> stringResource(Res.string.form_born); Kind.TASK -> stringResource(Res.string.form_due); else -> stringResource(Res.string.form_date) }) },
            // Built by the formatter: 17 May reads one way round
            // or the other, and the field has to say which.
            placeholder = { Text(stringResource(Res.string.form_date_placeholder, dayExample(withYear = true), dayExample(withYear = false))) },
            isError = dateBad || (kind == Kind.REMINDER && choice == "once" && parsedDate != null && parsedDate.first == null),
            supportingText = { if (kind == Kind.REMINDER && choice == "once") Text(stringResource(Res.string.form_once_needs_year)) },
            // Typed or pointed at. Typing stays because it is the only one of
            // the two that takes a day with no year.
            trailingIcon = { IconButton(onClick = { picking = true }) { Icon(AlloIcons.Calendar, stringResource(Res.string.form_pick_day)) } },
            singleLine = true,
            shape = FIELD,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    when (kind) {
        Kind.DEBT -> {
            OutlinedTextField(text2, { text2 = it }, label = { Text(stringResource(Res.string.form_amount, currency)) }, singleLine = true,
                isError = text2.isNotBlank() && amount == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), shape = FIELD, modifier = Modifier.fillMaxWidth())
            if (existing != null) FilterChip(selected = settled, onClick = { settled = !settled }, label = { Text(stringResource(Res.string.form_settled)) })
        }
        Kind.REMINDER, Kind.DATE -> {}
        else -> OutlinedTextField(text2, { text2 = it; onTyped(text1 to it) }, label = { Text(if (kind == Kind.NOTE) stringResource(Res.string.form_text) else stringResource(Res.string.form_details)) },
            minLines = 3, shape = FIELD, modifier = Modifier.fillMaxWidth())
    }
    if (kind == Kind.ACTIVITY && book.isNotEmpty()) {
        FieldLabel(stringResource(Res.string.form_who_else))
        for ((index, uid) in guests.withIndex()) {
            ListItem(
                colors = onCard(),
                headlineContent = { Text(book.firstOrNull { it.uid == uid }?.name ?: uid) },
                trailingContent = {
                    TextButton(onClick = { guests.removeAt(index) }) { Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error) }
                },
            )
        }
        OutlinedTextField(withQuery, { withQuery = it }, label = { Text(stringResource(Res.string.rel_search)) }, singleLine = true, shape = FIELD, modifier = Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (p in withMatches) {
                AssistChip(onClick = { guests.add(p.uid); withQuery = "" }, label = { Text(p.name) })
            }
        }
    }
    SendStateNote(existing)
    Button(enabled = ready, onClick = { onSave(build()) }, shape = FIELD, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
        Text(stringResource(Res.string.action_save))
    }
    if (onDelete != null) {
        TextButton(onClick = onDelete, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error)
        }
    }

    if (picking) {
        PickDay(
            initial = if (kind == Kind.ACTIVITY) happened else parsedDate?.let { (y, m, day) -> CivilDate.clamped(y ?: today.year, m, day) } ?: today,
            // Nothing has happened tomorrow yet, and nobody was born then.
            latest = today.takeIf { kind == Kind.ACTIVITY || kind == Kind.PET },
            onDismiss = { picking = false },
        ) {
            if (kind == Kind.ACTIVITY) happened = it else date = formatDayInput(it.year, it.month, it.day)
            picking = false
        }
    }
}

private val FIELD = RoundedCornerShape(16.dp)

@Composable
private fun FieldLabel(text: String) = Text(text, style = MaterialTheme.typography.labelLarge)

/** How it happened, as the first thing on the form and the largest: it is the
 *  one answer an interaction always has. */
@Composable
private fun WayPicker(choice: String, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in ACTIVITY_KINDS.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((slug, label) in row) {
                    val on = choice == slug
                    val ink = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                    Column(
                        Modifier.weight(1f).clip(FIELD)
                            .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                            .selectable(selected = on, role = Role.RadioButton) { onPick(slug) }
                            .padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(activityIcon(slug), null, Modifier.size(22.dp), tint = ink)
                        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = ink)
                    }
                }
            }
        }
    }
}

/** Today, yesterday, or a day in the calendar, which then says which. */
@Composable
private fun DayPicker(day: CivilDate, today: CivilDate, onPick: (CivilDate) -> Unit, onOther: () -> Unit) {
    val yesterday = today.plusDays(-1)
    val other = day != today && day != yesterday
    val options: List<Triple<String, Boolean, () -> Unit>> = listOf(
        Triple(stringResource(Res.string.date_today), day == today) { onPick(today) },
        Triple(stringResource(Res.string.date_yesterday), day == yesterday) { onPick(yesterday) },
        Triple(if (other) shortDate(day, today) else stringResource(Res.string.log_other_day), other, onOther),
    )
    Row(Modifier.fillMaxWidth().clip(FIELD).background(MaterialTheme.colorScheme.surface).padding(3.dp)) {
        for ((label, on, pick) in options) {
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(13.dp))
                    .background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .selectable(selected = on, role = Role.RadioButton, onClick = pick).padding(vertical = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelLarge,
                    color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
