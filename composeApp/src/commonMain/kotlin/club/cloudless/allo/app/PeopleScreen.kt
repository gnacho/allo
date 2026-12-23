package club.cloudless.allo.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.data.Ocrm
import club.cloudless.allo.data.SqlStore
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PeopleScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, notify: (String) -> Unit, modifier: Modifier) {
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    val rows = load(ocrm, query, initial = emptyList<Ocrm.ContactRow>()) { ocrm.contactList(query) }
    // Who is in the other books, for the moment this screen would otherwise
    // say "try another part of the name" about somebody the phone is holding
    // (#192). Asked while typing rather than after the fact, so the answer is
    // there with the empty state instead of a beat later.
    val elsewhere = load(ocrm, query, initial = emptyList<Ocrm.ContactRow>()) { ocrm.contactsInOtherBooks(query) }
    val book by ocrm.book.collectAsState()
    val connection by ocrm.connection.collectAsState()
    val version by ocrm.version.collectAsState()
    val books = remember(version, book) { ocrm.visibleBooks() }
    // Who is selected, by href, which is what a deletion needs and what stays
    // right when the list redraws underneath (#118).
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var confirmMany by remember { mutableStateOf(false) }
    val selecting = picked.isNotEmpty()
    // A selection does not outlive the book it was made in: the list is one
    // address book's, and hrefs from the old one would be deleted from under
    // somebody who thought they had left.
    LaunchedEffect(book) { picked = emptySet() }
    // Back closes the selection instead of leaving the screen. Cleared on the
    // way out so back works normally everywhere else, including on this screen
    // once the mode is off.
    DisposableEffect(selecting) {
        val close: () -> Boolean = { picked = emptySet(); true }
        if (selecting) nav.closeFirst = close
        onDispose { if (nav.closeFirst === close) nav.closeFirst = null }
    }

    Box(modifier.fillMaxSize()) {
        Column {
            if (selecting) {
                SelectionBar(
                    count = picked.size,
                    onClear = { picked = emptySet() },
                    onAll = { picked = rows.map { it.href }.toSet() },
                ) {
                    IconButton(onClick = { confirmMany = true }) {
                        Icon(Icons.Filled.Delete, stringResource(Res.string.action_delete), tint = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                if (books.size > 1) BookPicker(books, book, ocrm::selectBook)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    placeholder = { Text(stringResource(Res.string.people_search_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
            if (rows.isEmpty()) {
                EmptyState(
                    if (query.isBlank()) stringResource(Res.string.people_empty)
                    // "No one matches Nina" over "she is in another book" is
                    // the screen contradicting itself in two lines. The book
                    // is what has nobody, and the title is where that is said.
                    else if (elsewhere.isNotEmpty()) stringResource(Res.string.people_no_match_here, query)
                    else stringResource(Res.string.people_no_match, query),
                    if (query.isBlank())
                        stringResource(if (connection != null) Res.string.people_empty_hint else Res.string.people_empty_hint_no_account)
                    // Telling somebody to try another part of the name is
                    // wrong when the name was right and the book was not. And
                    // saying it was their *name* is wrong when the match was a
                    // phone, an email or anything else on the card (#314), so
                    // which of the two is asked where it can be tested.
                    else if (elsewhere.isNotEmpty()) stringResource(
                        if (foundByName(query, elsewhere.map { it.name })) Res.string.people_no_match_hint_elsewhere
                        else Res.string.people_no_match_hint_elsewhere_match,
                    )
                    else stringResource(Res.string.people_no_match_hint),
                )
                // An empty list is when somebody needs this most: they have
                // just arrived and the alternative is typing their address book
                // in by hand. Not offered while searching, where an empty list
                // means the search found nothing, not that there is nobody.
                if (query.isBlank() && platform.canImportContacts) {
                    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                        Button(onClick = { nav.go(Screen.Import) }) { Text(stringResource(Res.string.more_import)) }
                    }
                }
            }
            LazyColumn {
                var lastLetter = ""
                for (c in rows) {
                    // Grouped by the same accent-folded key the list is sorted by, so "Álvaro"
                    // sits under A and no header repeats.
                    val letter = SqlStore.sortKey(c.name).take(1).uppercase()
                    if (query.isBlank() && letter != lastLetter) {
                        lastLetter = letter
                        item(key = "h$letter") {
                            Text(letter, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 20.dp, top = 12.dp))
                        }
                    }
                    item(key = c.href) {
                        ListItem(
                            headlineContent = { Text(c.name.ifBlank { stringResource(Res.string.contact_no_name) }) },
                            supportingContent = {
                                val sub = listOfNotNull(c.card.organization, c.card.phones.firstOrNull() ?: c.card.emails.firstOrNull()).joinToString(" · ")
                                if (sub.isNotEmpty()) Text(sub)
                            },
                            leadingContent = {
                                // The avatar becomes the tick, rather than the
                                // tick appearing next to it: two marks for one
                                // person reads as two things to understand.
                                if (selecting) Checkbox(checked = c.href in picked, onCheckedChange = null)
                                else Avatar(c.name, c.uid)
                            },
                            trailingContent = {
                                when {
                                    c.conflict -> Icon(Icons.Filled.Warning, stringResource(Res.string.contact_conflict_icon), tint = MaterialTheme.colorScheme.tertiary)
                                    c.favorite -> Icon(Icons.Filled.Star, stringResource(Res.string.contact_favorite_icon), tint = MaterialTheme.colorScheme.primary)
                                }
                            },
                            modifier = Modifier.combinedClickable(
                                // A long press starts the mode and a tap works
                                // it, which is how every list on the phone
                                // behaves; while it is off, a tap still opens
                                // somebody, because that is what the list is
                                // for.
                                onLongClick = { picked = picked + c.href },
                                onClick = {
                                    if (selecting) picked = if (c.href in picked) picked - c.href else picked + c.href
                                    else nav.go(Screen.Contact(c.href))
                                },
                            ),
                        )
                    }
                }
                // Only when the open book had nothing: a merged list would
                // make the book picker decorative, and two people called the
                // same thing, one per book, is the normal case rather than the
                // corner one. Not offered while selecting either - these rows
                // are not in the book the selection is about.
                if (rows.isEmpty() && elsewhere.isNotEmpty() && !selecting) {
                    item(key = "elsewhere") {
                        Text(
                            stringResource(Res.string.people_elsewhere),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 20.dp, top = 12.dp),
                        )
                    }
                    for (c in elsewhere) {
                        item(key = "e${c.href}") {
                            ListItem(
                                headlineContent = { Text(c.name.ifBlank { stringResource(Res.string.contact_no_name) }) },
                                // Which book, because that is the whole point
                                // of this list: a name on its own would be the
                                // merged list this is not.
                                supportingContent = { Text(bookName(c.book)) },
                                leadingContent = { Avatar(c.name, c.uid) },
                                // Nothing but navigation: the sheet opens the
                                // book of whoever it is showing, for every
                                // screen that reaches it, and opening it here
                                // too was a second copy of that decision held
                                // in place by a gate rule (#194).
                                modifier = Modifier.clickable { nav.go(Screen.Contact(c.href)) },
                            )
                        }
                    }
                }
            }
        }
        // Not while selecting: the action on offer then is what to do with the
        // people already picked, and "add somebody" is the wrong button to have
        // under a thumb that is deleting.
        if (!selecting) {
            FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                Icon(Icons.Filled.Add, stringResource(Res.string.action_add_contact))
            }
        }
    }

    if (confirmMany) {
        val n = picked.size
        val deletedMsg = pluralStringResource(Res.plurals.people_deleted_many, n, n)
        AlertDialog(
            onDismissRequest = { confirmMany = false },
            title = { Text(pluralStringResource(Res.plurals.people_delete_many, n, n)) },
            // Which book, by name, and what that means there: deleting from an
            // account is deleting in every other client of that address book,
            // and deleting from the phone's own book is not. Shared with the
            // sheet's own delete, which used to answer it differently (#300).
            text = { Text(deleteHint(book, n)) },
            confirmButton = {
                TextButton(onClick = {
                    ocrm.deleteContacts(picked)
                    picked = emptySet()
                    confirmMany = false
                    notify(deletedMsg)
                }) { Text(stringResource(Res.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmMany = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        val newContactTitle = stringResource(Res.string.people_new_contact)
        val fullNameLabel = stringResource(Res.string.people_full_name)
        val createLabel = stringResource(Res.string.action_create)
        val cancelLabel = stringResource(Res.string.action_cancel)
        val createdMsg = stringResource(Res.string.contact_created)
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(newContactTitle) },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text(fullNameLabel) }, singleLine = true)
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val c = ocrm.newContact(name.trim())
                    adding = false
                    notify(createdMsg)
                    nav.go(Screen.Contact(c.href))
                }) { Text(createLabel) }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text(cancelLabel) } },
        )
    }
}
