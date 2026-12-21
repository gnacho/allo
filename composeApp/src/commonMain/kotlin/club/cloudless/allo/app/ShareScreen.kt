package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Names
import club.cloudless.allo.core.Share
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.stringResource

/**
 * Filing something another app handed over.
 *
 * A note by default, not an activity, and that is the one decision on this
 * screen worth explaining. An activity says "we were in contact on this date",
 * and that is what the recall features count: the whole point of the staleness
 * numbers is to answer "you have not spoken in five months" from them. Filing a
 * link somebody sent as an activity invents contact that did not happen. A note
 * is the honest default - something kept about this person, with no claim about
 * when they were last spoken to - and the activity is one tap away for the case
 * where the share really is the record of a conversation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareScreen(ocrm: Ocrm, nav: Navigator, shared: Share.Text, notify: (String) -> Unit, modifier: Modifier) {
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(Kind.NOTE) }
    var picked by remember { mutableStateOf<Ocrm.ContactRow?>(null) }
    val book by ocrm.book.collectAsState()
    // Every book, not the one on screen: a share comes from outside the app,
    // about whoever was being read about, and which address book that card is
    // in is not something the person sharing is thinking about (#121).
    val people = load(ocrm, book, initial = emptyList<Ocrm.ContactRow>()) { ocrm.contactListEverywhere() }
    // Somebody sharing a link is usually sharing it about whoever they were
    // just reading about, so those come first until something is typed.
    val recents = load(ocrm, book, initial = emptyList<Ocrm.ContactRow>()) { ocrm.recentsEverywhere() }
    val matches = remember(query, people) { Names.search(query, people) { it.name } }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(Res.string.share_title)) },
            navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
        )
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (shared.title.isNotBlank()) {
                    Text(shared.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (shared.body.isNotBlank()) {
                    Text(shared.body, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            // Which kind it is filed as, chosen before the person rather than
            // inside the form, so the choice is visible rather than buried.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                for (k in listOf(Kind.NOTE, Kind.ACTIVITY)) {
                    FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(kindLabel(k)) })
                }
            }
            Text(stringResource(Res.string.share_who), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                placeholder = { Text(stringResource(Res.string.share_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
        }
        if (people.isEmpty()) {
            EmptyState(stringResource(Res.string.people_empty), stringResource(Res.string.share_nobody_hint))
        } else if (matches.isEmpty()) {
            EmptyState(stringResource(Res.string.people_no_match, query), stringResource(Res.string.people_no_match_hint))
        }
        LazyColumn {
            // Deliberately only while the box is empty: once something is
            // typed, two lists of the same people answering the same search is
            // a screen that cannot say which of two identical rows to tap.
            if (query.isBlank() && recents.isNotEmpty()) {
                item(key = "recent-header") { SectionTitle(stringResource(Res.string.home_recent)) }
                items(recents.size, key = { "recent-" + recents[it].href }) { i -> PersonRow(recents[i]) { picked = recents[i] } }
                if (matches.isNotEmpty()) item(key = "all-header") { SectionTitle(stringResource(Res.string.share_everybody)) }
            }
            items(matches.size, key = { matches[it].href }) { i -> PersonRow(matches[i]) { picked = matches[i] } }
        }
    }

    picked?.let { who ->
        val prefill = when (kind) {
            // The same text, under the field name each kind keeps its title
            // in. The form does the rest, including the date an activity needs.
            Kind.ACTIVITY -> shared.titled().let { jsonObj("summary" to it.title, "description" to it.body) }
            else -> jsonObj("title" to shared.title, "body" to shared.body)
        }
        val savedMessage = stringResource(Res.string.share_saved, who.name.ifBlank { stringResource(Res.string.contact_no_name) })
        ItemForm(
            kind = kind,
            existing = null,
            prefill = prefill,
            today = ocrm.today(),
            onDismiss = { picked = null },
        ) { data ->
            // Filed in their book, which is opened if it is not the one on
            // screen: a row in one book about a card in another is an orphan,
            // and their own sheet reads the open book.
            ocrm.addAbout(who, kind, data)
            picked = null
            notify(savedMessage)
            // The filing screen is replaced rather than stacked on: going back
            // from the person must not reopen a form holding the same text,
            // which is how the same link gets filed twice.
            nav.back()
            nav.go(Screen.Contact(who.href))
        }
    }
}

@Composable
private fun PersonRow(c: Ocrm.ContactRow, onPick: () -> Unit) {
    ListItem(
        headlineContent = { Text(c.name.ifBlank { stringResource(Res.string.contact_no_name) }) },
        leadingContent = { Avatar(c.name, c.uid) },
        modifier = Modifier.clickable(onClick = onPick),
    )
}
