package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Relationships
import org.jetbrains.compose.resources.stringResource

/**
 * The form for a relationship, kept apart from [ItemForm] because the other
 * end of a relationship is not text: it is either another sheet in this
 * address book or a name for somebody who has none, and the server takes
 * exactly one of the two.
 *
 * Everything the server would refuse is refused here instead, with the reason
 * said out loud. That is not belt and braces: a create the server rejects is
 * deleted rather than kept (`PrmSync.push`), so a row that goes out wrong is
 * typing that disappears a sync later, somewhere the user is not looking.
 *
 * [book] is the rest of the address book, [existing] the relationships already
 * recorded for this contact.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RelationshipForm(
    contactUid: String,
    contactName: String,
    book: List<Feed.Person>,
    existing: List<Relationships.Existing>,
    item: Item?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (JsonValue.Obj) -> Unit,
) {
    val d = item?.data
    val others = remember(book, contactUid) { book.filter { it.uid != contactUid } }
    // An edit cannot move the relationship to somebody else: the server's PUT
    // writes the type and the note and leaves the ends alone, so a picker here
    // would change this phone and nothing else.
    val editing = item != null
    val flipped = d != null && Relationships.isFlipped(d)

    var type by remember { mutableStateOf(d?.string("type") ?: "friend") }
    var byName by remember { mutableStateOf(others.isEmpty() || !d?.string("other_name").isNullOrBlank()) }
    var picked by remember { mutableStateOf(d?.string("other").orEmpty()) }
    var name by remember { mutableStateOf(d?.string("other_name").orEmpty()) }
    var note by remember { mutableStateOf(d?.string("note").orEmpty()) }
    var query by remember { mutableStateOf("") }

    val other = if (byName) null else picked.ifBlank { null }
    val otherName = if (byName) name else null
    // Everything already recorded except this row, which is not a duplicate of
    // itself however little the edit changed.
    val recorded = remember(existing, item) {
        existing.filterNot { item != null && it.other == d?.string("other") && it.type == d?.string("type") }
    }
    val problem = Relationships.check(type, other, otherName, contactUid, recorded)

    val matches = remember(query, others) {
        val q = query.trim().lowercase()
        (if (q.isEmpty()) others else others.filter { it.name.lowercase().contains(q) }).take(8)
    }

    fun build(): JsonValue.Obj =
        if (editing) Relationships.edit(type, note, flipped)
        else Relationships.input(type, other, otherName, note)

    AlertDialog(
        onDismissRequest = onDismiss,
        // The reason Save is dead goes in the title, the only part of the
        // dialog that does not scroll. At the foot of the fields it sat below
        // the fold, so the button looked broken rather than refusing.
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text((if (item == null) stringResource(Res.string.form_new_prefix) else "") + stringResource(Res.string.kind_relationship).lowercase().replaceFirstChar { it.uppercase() })
                when (problem) {
                    Relationships.Problem.DUPLICATE -> Text(stringResource(Res.string.rel_error_duplicate), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Relationships.Problem.SELF -> Text(stringResource(Res.string.rel_error_self), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    // The rest cannot be reached from here: the type comes from
                    // the catalogue, the two ends are a choice of one, and an
                    // end left empty just keeps Save switched off.
                    else -> {}
                }
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(Res.string.rel_who), style = MaterialTheme.typography.labelLarge)
                if (editing) {
                    // Shown, not offered: see [editing] above.
                    Text(
                        when (val end = Relationships.otherEnd(d!!) { uid -> book.firstOrNull { it.uid == uid }?.name }) {
                            is Relationships.OtherEnd.Named -> end.name
                            else -> stringResource(Res.string.rel_unknown_end)
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                } else {
                    if (others.isEmpty()) {
                        Text(stringResource(Res.string.rel_alone_in_book), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = !byName, onClick = { byName = false }, label = { Text(stringResource(Res.string.rel_in_address_book)) })
                            FilterChip(selected = byName, onClick = { byName = true }, label = { Text(stringResource(Res.string.rel_by_name)) })
                        }
                    }
                    if (byName) {
                        OutlinedTextField(name, { name = it }, label = { Text(stringResource(Res.string.rel_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    } else {
                        OutlinedTextField(query, { query = it }, label = { Text(stringResource(Res.string.rel_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (matches.isEmpty()) {
                            Text(stringResource(Res.string.rel_no_match), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        for (p in matches) {
                            ListItem(
                                headlineContent = { Text(p.name) },
                                leadingContent = { RadioButton(selected = picked == p.uid, onClick = { picked = p.uid }) },
                                modifier = Modifier.clickable { picked = p.uid },
                            )
                        }
                    }
                }

                // Named after the direction, because that is what gets recorded backwards:
                // a row on Ada's sheet reading Parent means Ada's parent.
                Text(stringResource(Res.string.rel_type_for, contactName.substringBefore(' ')), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                for (group in Relationships.groups) {
                    Text(relationshipGroupLabel(group), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (t in Relationships.catalogue.filter { it.group == group }) {
                            FilterChip(selected = type == t.slug, onClick = { type = t.slug }, label = { Text(relationshipLabel(t.slug)) })
                        }
                    }
                }

                OutlinedTextField(note, { note = it }, label = { Text(stringResource(Res.string.form_details)) }, minLines = 2, modifier = Modifier.fillMaxWidth())

                if (item?.serverId == null && item != null) {
                    Text(stringResource(Res.string.form_not_sent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(enabled = problem == null, onClick = { onSave(build()) }) { Text(stringResource(Res.string.action_save)) } },
        dismissButton = {
            if (onDelete != null) TextButton(onClick = onDelete) { Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error) }
            else TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
        },
    )
}
