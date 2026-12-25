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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Cadence
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Groups
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Rhythm
import club.cloudless.allo.data.Ocrm
import club.cloudless.allo.data.SqlStore
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** What the list is narrowed to while nobody in particular is being looked for. */
private enum class PeopleFilter(val label: StringResource) {
    ALL(Res.string.people_all),
    FAVORITES(Res.string.people_favorites),
    QUIET(Res.string.people_quiet),
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PeopleScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, notify: (String) -> Unit, modifier: Modifier) {
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(PeopleFilter.ALL) }
    val found = load(ocrm, query, initial = emptyList<Ocrm.ContactRow>()) { ocrm.contactList(query) }
    // Every book's, though the list is one book's: a lunch filed under a card
    // in another one was still a lunch with them (#127).
    val last = load(ocrm, initial = emptyMap<String, Long>()) { Feed.lastActivity(ocrm.itemsOfKindEverywhere(Kind.ACTIVITY)) }
    val now = ocrm.nowSeconds()
    val rhythms = remember(found, last) { found.associate { it.href to Rhythm.of(Cadence.of(it.card), last[it.uid], now) } }
    // The groups written on this book's cards (#337), from the list already on
    // screen rather than a read of their own: a group is a word on the cards
    // of one address book, and the list is that book. Only while browsing,
    // which is when the chips are shown.
    val groups = remember(found, query) { if (query.isBlank()) Groups.inBook(found.map { it.card }) else emptyList() }
    var group by remember { mutableStateOf<String?>(null) }
    // A group nobody is in any more - the last card left it, or the book
    // changed under it - is no filter at all, rather than an empty list.
    val inGroup = group?.let { g -> groups.firstOrNull { Groups.same(it, g) } }
    // A filter narrows what is being browsed and steps aside for a search,
    // which is after somebody in particular: finding nobody because a chip was
    // left on is a search that lies.
    val rows = if (query.isNotBlank()) found else found.filter {
        when (filter) {
            PeopleFilter.ALL -> true
            PeopleFilter.FAVORITES -> it.favorite
            PeopleFilter.QUIET -> rhythms[it.href] is Rhythm.State.Past || rhythms[it.href] == Rhythm.State.Unknown
        } && (inGroup == null || Groups.has(it.card, inGroup))
    }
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
    LaunchedEffect(book) { picked = emptySet(); group = null }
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
                ScreenTitle(stringResource(Res.string.tab_contacts))
                if (books.size > 1) BookPicker(books, book, ocrm::selectBook)
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    placeholder = { Text(stringResource(Res.string.people_search_placeholder)) },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = Allo.card,
                        unfocusedContainerColor = Allo.card,
                        unfocusedBorderColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp),
                )
                if (query.isBlank() && found.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (f in PeopleFilter.entries) {
                            FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(stringResource(f.label)) })
                        }
                        // After the three above and on top of them, so "the
                        // family I have not called in a while" is two taps. A
                        // second tap on a group lets go of it.
                        for (g in groups) {
                            val on = inGroup != null && Groups.same(inGroup, g)
                            FilterChip(selected = on, onClick = { group = if (on) null else g }, label = { Text(g) })
                        }
                    }
                }
            }
            if (query.isBlank() && found.isNotEmpty() && rows.isEmpty()) {
                EmptyState(
                    stringResource(Res.string.people_filter_empty),
                    // A group is only offered when somebody is in it, so an
                    // empty list with one picked is the other chip's doing.
                    if (inGroup != null) stringResource(Res.string.people_filter_empty_group, inGroup)
                    else stringResource(if (filter == PeopleFilter.QUIET) Res.string.people_filter_empty_quiet else Res.string.people_filter_empty_favorites),
                )
            } else if (rows.isEmpty()) {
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
            LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                // Letters once there are enough people to get lost among. Under
                // that they are a header for every one or two rows, and the
                // screen is more headers than people.
                val lettered = query.isBlank() && rows.size > 15
                // Grouped by the same accent-folded key the list is sorted by,
                // so "Álvaro" sits under A and no header repeats.
                val groups = if (lettered) rows.groupBy { SqlStore.sortKey(it.name).take(1).uppercase() } else mapOf("" to rows)
                for ((letter, group) in groups) {
                    if (letter.isNotEmpty()) {
                        item(key = "h$letter") {
                            Text(letter, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 28.dp, top = 16.dp, bottom = 6.dp))
                        }
                    } else {
                        item(key = "top") { Box(Modifier.padding(top = 8.dp)) }
                    }
                    itemsIndexed(group, key = { _, c -> c.href }) { i, c ->
                        GroupRow(
                            i, group.size,
                            Modifier.combinedClickable(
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
                        ) {
                            PersonLine(c, rhythms[c.href] ?: Rhythm.State.None, ticked = if (selecting) c.href in picked else null)
                        }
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
            FloatingActionButton(onClick = { adding = true }, containerColor = floating(), contentColor = onFloating(), modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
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

/**
 * Somebody in the list: who they are, and how things stand with them.
 *
 * [ticked] is null outside a selection. In one, the avatar becomes the tick,
 * rather than the tick appearing next to it: two marks for one person reads as
 * two things to understand.
 */
@Composable
private fun PersonLine(c: Ocrm.ContactRow, rhythm: Rhythm.State, ticked: Boolean?) {
    val cadence = Cadence.of(c.card)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
            if (ticked != null) Checkbox(checked = ticked, onCheckedChange = null) else RhythmAvatar(c.name, c.uid, rhythm)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(c.name.ifBlank { stringResource(Res.string.contact_no_name) }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The number only when there is no rhythm to show in its place. A
            // line with everything on it is a line nobody finds anything in.
            val sub = listOfNotNull(
                c.card.organization?.takeIf { it.isNotBlank() },
                if (cadence != null) cadenceLabel(cadence) else c.card.phones.firstOrNull() ?: c.card.emails.firstOrNull(),
            ).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (rhythm) {
            Rhythm.State.None -> Unit
            Rhythm.State.Unknown -> Said(stringResource(Res.string.rhythm_nothing), MaterialTheme.colorScheme.onSurfaceVariant)
            is Rhythm.State.Past -> Said(pluralStringResource(Res.plurals.days_count, rhythm.days.toInt(), rhythm.days.toInt()), MaterialTheme.colorScheme.tertiary)
            is Rhythm.State.Within ->
                Said(if (rhythm.days == 0L) stringResource(Res.string.date_today) else pluralStringResource(Res.plurals.days_count, rhythm.days.toInt(), rhythm.days.toInt()), MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            c.conflict -> Icon(Icons.Filled.Warning, stringResource(Res.string.contact_conflict_icon), Modifier.padding(start = 10.dp).size(20.dp), tint = MaterialTheme.colorScheme.tertiary)
            c.favorite -> Icon(Icons.Filled.Star, stringResource(Res.string.contact_favorite_icon), Modifier.padding(start = 10.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun Said(text: String, color: Color) = Text(text, style = MaterialTheme.typography.labelMedium, color = color)
