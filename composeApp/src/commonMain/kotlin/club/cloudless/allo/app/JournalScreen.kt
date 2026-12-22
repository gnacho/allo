package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Names
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.stringResource

/**
 * The journal of the address book, newest first.
 *
 * A screen of its own rather than a tab of a contact, the way the web app has
 * it: an entry belongs to the book and to a day, and the people in it are
 * mentions rather than owners, so filing it under one of them would be filing
 * a diary under whoever happens to appear in it. The entries that name
 * somebody show up on that person's sheet as well.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JournalScreen(ocrm: Ocrm, nav: Navigator, notify: (String) -> Unit, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    val data = load(ocrm, book, initial = null) {
        // Newest day first, and the day it is about rather than the day it was
        // typed: an entry written up a week later belongs to the week it is
        // about.
        val entries = ocrm.itemsOfKind(Kind.JOURNAL_ENTRY)
            .sortedByDescending { Journal.writtenAbout(it.data) ?: it.data.long("created_at") ?: 0 }
        entries to ocrm.people()
    } ?: return
    val (entries, people) = data
    val today = ocrm.today()
    val savedMsg = stringResource(Res.string.action_saved)
    val deletedMsg = stringResource(Res.string.action_deleted)
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Item?>(null) }
    val nameOf = { uid: String -> people.firstOrNull { it.uid == uid }?.name }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(stringResource(Res.string.jr_title)) },
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
            )
            if (entries.isEmpty()) EmptyState(stringResource(Res.string.jr_empty), stringResource(Res.string.jr_empty_hint))
            LazyColumn {
                items(entries, key = { it.localId }) { e ->
                    val d = e.data
                    val day = Journal.writtenAbout(d)?.let { shortDate(CivilDate.ofEpochSecond(it), today) }.orEmpty()
                    val who = Journal.mentionsOf(d).mapNotNull(nameOf)
                    ListItem(
                        // Refused is not waiting, and a diary entry is the kind
                        // of thing somebody would least like quietly dropped
                        // (#138).
                        overlineContent = {
                            Text(
                                day + when {
                                    e.rejected -> " · " + stringResource(Res.string.item_refused)
                                    e.waitingToSend -> " · " + stringResource(Res.string.item_unsynced)
                                    else -> ""
                                },
                                color = if (e.rejected) MaterialTheme.colorScheme.error else Color.Unspecified,
                            )
                        },
                        headlineContent = { Text(itemTitle(e), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            val sub = listOf(
                                if (d.string("mood").isNullOrBlank()) "" else moodLabel(d.string("mood")),
                                d.string("body").orEmpty().takeIf { d.string("title")?.isNotBlank() == true }.orEmpty(),
                                who.joinToString(", "),
                            ).filter { it.isNotEmpty() }.joinToString(" · ")
                            if (sub.isNotEmpty()) Text(sub, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        },
                        leadingContent = { Text(Journal.emojiOf(d.string("mood")), style = MaterialTheme.typography.headlineSmall) },
                        modifier = Modifier.clickable { editing = e },
                    )
                }
                item { Box(Modifier.padding(48.dp)) }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { adding = true },
            icon = { Icon(Icons.Filled.Add, null) },
            text = { Text(stringResource(Res.string.jr_new)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }

    if (adding) {
        JournalForm(people, today, item = null, onDismiss = { adding = false }) { input ->
            ocrm.add(Kind.JOURNAL_ENTRY, null, input); adding = false; notify(savedMsg)
        }
    }
    editing?.let { e ->
        JournalForm(
            people, today, item = e,
            onDismiss = { editing = null },
            onDelete = { ocrm.remove(e.localId); editing = null; notify(deletedMsg) },
        ) { input -> ocrm.edit(e.localId, input); editing = null }
    }
}

/**
 * The form for a journal entry.
 *
 * The date defaults to today because that is what a journal is usually about,
 * and the mood is left unanswered rather than preset: the server refuses to
 * file an entry written without one as "ok", and so does this.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun JournalForm(
    people: List<Feed.Person>,
    today: CivilDate,
    item: Item?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (JsonValue.Obj) -> Unit,
) {
    val d = item?.data
    var dayText by remember {
        mutableStateOf(
            // An entry is about a whole day, so all three parts are there; a
            // row missing one is a broken row, not a reason to crash the form.
            d?.obj("date")?.let { o ->
                val month = o.long("month")?.toInt()
                val day = o.long("day")?.toInt()
                if (month != null && day != null) formatDayInput(o.long("year")?.toInt(), month, day) else null
            } ?: formatDayInput(today.year, today.month, today.day),
        )
    }
    var title by remember { mutableStateOf(d?.string("title").orEmpty()) }
    var body by remember { mutableStateOf(d?.string("body").orEmpty()) }
    var mood by remember { mutableStateOf(d?.string("mood").orEmpty()) }
    var query by remember { mutableStateOf("") }
    val mentions = remember(item) { mutableStateListOf<String>().also { it.addAll(d?.let(Journal::mentionsOf).orEmpty()) } }

    val parsed = parseDayInput(dayText)?.takeIf { it.first != null }
    val problem = Journal.check(parsed?.first, parsed?.second, parsed?.third, title, body, mood)
    val nameOf = { uid: String -> people.firstOrNull { it.uid == uid }?.name }
    val matches = remember(query, people, mentions.size) {
        Names.search(query, people.filter { it.uid !in mentions }, limit = 6) { it.name }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (item == null) stringResource(Res.string.jr_new) else stringResource(Res.string.jr_title))
                val reason = when (problem) {
                    Journal.Problem.EMPTY -> stringResource(Res.string.jr_error_empty)
                    Journal.Problem.BAD_DATE, Journal.Problem.NO_DATE -> if (dayText.isBlank()) "" else stringResource(Res.string.jr_error_date)
                    // The mood comes from the row of five, so there is no way
                    // to type one the server does not know.
                    else -> ""
                }
                if (reason.isNotEmpty()) Text(reason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    dayText, { dayText = it },
                    label = { Text(stringResource(Res.string.jr_day)) },
                    isError = dayText.isNotBlank() && parsed == null,
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(Res.string.jr_entry_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(body, { body = it }, label = { Text(stringResource(Res.string.jr_body)) }, minLines = 4, modifier = Modifier.fillMaxWidth())

                Text(stringResource(Res.string.jr_mood), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in Journal.moods) {
                        // Tapping the chosen one again clears it, because an
                        // entry with no mood is a real answer and the row has
                        // no other way back to it.
                        FilterChip(
                            selected = mood == m,
                            onClick = { mood = if (mood == m) "" else m },
                            label = { Text("${Journal.emojiOf(m)} ${moodLabel(m)}") },
                        )
                    }
                }

                Text(stringResource(Res.string.jr_mentions), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                if (mentions.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (uid in mentions.toList()) {
                            InputChip(selected = true, onClick = { mentions.remove(uid) }, label = { Text(nameOf(uid) ?: uid) })
                        }
                    }
                }
                if (people.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(query, { query = it }, label = { Text(stringResource(Res.string.rel_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (p in matches) {
                            AssistChip(onClick = { mentions.add(p.uid); query = "" }, label = { Text(p.name) })
                        }
                    }
                }

                if (item != null && item.remoteId == null) {
                    Text(stringResource(Res.string.form_not_sent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = problem == null, onClick = {
                val (y, m, day) = parsed!!
                onSave(Journal.input(y!!, m, day, title, body, mood, mentions.toList()))
            }) { Text(stringResource(Res.string.action_save)) }
        },
        dismissButton = {
            if (onDelete != null) TextButton(onClick = onDelete) { Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error) }
            else TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
        },
    )
}
