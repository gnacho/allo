package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Formats
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.LifeEvents
import org.jetbrains.compose.resources.stringResource

/**
 * The form for a life event, kept apart from [ItemForm] for two reasons the
 * generic form cannot carry: the date may be a year, a month or a day, and who
 * was there is a list of people rather than a field.
 *
 * As in [RelationshipForm], what the server would refuse is refused here, with
 * the reason said out loud: a create the server rejects is deleted rather than
 * parked, so a bad row is typing that vanishes a sync later.
 *
 * [book] is the address book, so somebody at the event can be named by their
 * sheet. [writtenFrom] is the contact whose sheet this was opened from, listed
 * as a participant from the start because that is who it is being recorded
 * about; it is still removable, since an event can be about somebody else's
 * wedding.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LifeEventForm(
    book: List<Feed.Person>,
    writtenFrom: String?,
    item: Item?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (JsonValue.Obj) -> Unit,
) {
    val d = item?.data
    var type by remember { mutableStateOf(d?.string("type") ?: "other") }
    var title by remember { mutableStateOf(d?.string("title").orEmpty()) }
    var place by remember { mutableStateOf(d?.string("place").orEmpty()) }
    var description by remember { mutableStateOf(d?.string("description").orEmpty()) }
    val style = formats()
    var whenText by remember { mutableStateOf(initialWhen(d)) }
    var query by remember { mutableStateOf("") }
    var guest by remember { mutableStateOf("") }

    // The list the server replaces wholesale on a PUT, so an edit offers the
    // same choices a new event does.
    val people = remember(item) {
        mutableStateListOf<LifeEvents.Participant>().also { list ->
            val stored = d?.let(LifeEvents::participantsOf).orEmpty()
            if (stored.isNotEmpty()) list.addAll(stored)
            else if (writtenFrom != null) list.add(LifeEvents.Participant(writtenFrom, null, null))
        }
    }

    val parsed = LifeEvents.parseWhen(whenText, style)
    val problem = LifeEvents.check(type, parsed?.first, parsed?.second, parsed?.third, people)
    val nameOf = { uid: String -> book.firstOrNull { it.uid == uid }?.name }
    val matches = remember(query, book, people.size) {
        val q = query.trim().lowercase()
        val already = people.mapNotNull { it.contact }.toSet()
        book.filter { it.uid !in already }.filter { q.isEmpty() || it.name.lowercase().contains(q) }.take(6)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        // The reason Save is dead goes in the title: it is the only part of the
        // dialog that does not scroll, and this form is long.
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text((if (item == null) stringResource(Res.string.form_new_prefix) else "") + stringResource(Res.string.contact_sheet_life_event).lowercase().replaceFirstChar { it.uppercase() })
                val reason = when (problem) {
                    LifeEvents.Problem.NO_PARTICIPANTS -> stringResource(Res.string.ev_error_no_one)
                    LifeEvents.Problem.BAD_DATE -> stringResource(Res.string.ev_error_date)
                    LifeEvents.Problem.DAY_WITHOUT_MONTH -> stringResource(Res.string.ev_error_day_without_month)
                    LifeEvents.Problem.PARTICIPANT_TWICE -> stringResource(Res.string.ev_error_twice)
                    // NO_YEAR is an empty or half-typed field rather than a
                    // mistake, and the other two cannot be reached: the type
                    // comes from the catalogue and a guest is added as a
                    // contact or as a name, never as both.
                    else -> ""
                }
                if (reason.isNotEmpty()) Text(reason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(Res.string.ev_what_happened), style = MaterialTheme.typography.labelLarge)
                for (group in LifeEvents.groups) {
                    Text(eventGroupLabel(group), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (t in LifeEvents.catalogue.filter { it.group == group }) {
                            FilterChip(selected = type == t.slug, onClick = { type = t.slug }, label = { Text("${t.emoji} ${eventTypeLabel(t.slug)}") })
                        }
                    }
                }

                OutlinedTextField(
                    whenText, { whenText = it },
                    label = { Text(stringResource(Res.string.ev_when)) },
                    // The examples come from the formatter, so the field
                    // cannot promise an order the parser does not read.
                    supportingText = { Text(stringResource(Res.string.ev_when_hint, "1998", Formats.formatWhen(1998, 6, null, style), Formats.formatWhen(1998, 6, 5, style))) },
                    isError = whenText.isNotBlank() && parsed == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(Res.string.ev_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(place, { place = it }, label = { Text(stringResource(Res.string.ev_place)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(description, { description = it }, label = { Text(stringResource(Res.string.form_details)) }, minLines = 2, modifier = Modifier.fillMaxWidth())

                Text(stringResource(Res.string.ev_who_was_there), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                for ((index, p) in people.withIndex()) {
                    ListItem(
                        headlineContent = { Text(p.contact?.let(nameOf) ?: p.name ?: p.contact.orEmpty()) },
                        supportingContent = {
                            OutlinedTextField(
                                p.role.orEmpty(), { people[index] = p.copy(role = it) },
                                label = { Text(stringResource(Res.string.ev_role)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            )
                        },
                        trailingContent = {
                            TextButton(onClick = { people.removeAt(index) }) { Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error) }
                        },
                    )
                }

                Text(stringResource(Res.string.ev_add_person), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(Res.string.rel_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in matches) {
                        AssistChip(onClick = { people.add(LifeEvents.Participant(p.uid, null, null)); query = "" }, label = { Text(p.name) })
                    }
                }
                // Somebody with no sheet, the same compromise a relationship
                // makes: the app cannot create a vCard from here, and refusing
                // the guest loses the fact that they were there.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(guest, { guest = it }, label = { Text(stringResource(Res.string.rel_name)) }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(enabled = guest.isNotBlank(), onClick = { people.add(LifeEvents.Participant(null, guest.trim(), null)); guest = "" }) {
                        Text(stringResource(Res.string.ev_add_person))
                    }
                }

                if (item != null && item.serverId == null) {
                    Text(stringResource(Res.string.form_not_sent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = problem == null, onClick = {
                val (y, m, day) = parsed!!
                onSave(LifeEvents.input(type, y, m, day, title, place, description, people.toList()))
            }) { Text(stringResource(Res.string.action_save)) }
        },
        dismissButton = {
            if (onDelete != null) TextButton(onClick = onDelete) { Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error) }
            else TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
        },
    )
}

/** The stored date back in the field's own wording, so an edit starts where
 *  the event was left rather than empty. */
private fun initialWhen(d: JsonValue.Obj?): String {
    val date = d?.obj("date") ?: return ""
    val year = date.long("year") ?: return ""
    // Written back the way this reader types it, which is also the way the
    // field will read it again when the event is saved unchanged.
    return Formats.formatWhen(year.toInt(), date.long("month")?.toInt(), date.long("day")?.toInt(), formats())
}
