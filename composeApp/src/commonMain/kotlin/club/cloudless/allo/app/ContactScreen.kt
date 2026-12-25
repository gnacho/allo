package club.cloudless.allo.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Cadence
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Groups
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LifeEvents
import club.cloudless.allo.core.Participants
import club.cloudless.allo.core.Relationships
import club.cloudless.allo.core.Rhythm
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The two halves of a sheet: what has happened with somebody, and what is true
 * of them.
 *
 * There were seven tabs, one for each family of kinds, in a strip that scrolled
 * sideways with four of them out of sight. What is worth telling apart is
 * whether a row is read in order or looked up.
 */
private enum class Half { HISTORY, ABOUT }

/** What is read in order, newest first. A journal entry that names this person
 *  is part of what happened with them; the server's own journal filter takes a
 *  contact for the same reason. It is read here and written from the journal
 *  screen, which is where a diary is kept. */
private val HISTORY = listOf(Kind.ACTIVITY, Kind.NOTE, Kind.TASK, Kind.LIFE_EVENT, Kind.JOURNAL_ENTRY)

/** What is looked up: a heading, the kinds under it, and the one its + adds. */
private data class Shelf(val label: StringResource, val kinds: Set<Kind>, val adds: Kind)

private val SHELVES = listOf(
    Shelf(Res.string.contact_tab_dates, setOf(Kind.DATE, Kind.REMINDER), Kind.DATE),
    Shelf(Res.string.contact_tab_people, setOf(Kind.RELATIONSHIP), Kind.RELATIONSHIP),
    Shelf(Res.string.contact_tab_pets, setOf(Kind.PET), Kind.PET),
    Shelf(Res.string.contact_tab_things, setOf(Kind.GIFT, Kind.DEBT), Kind.GIFT),
)

/**
 * A line of the details tab, and what a tap on it does, if anything (#198).
 *
 * The action rather than the value's kind, because the row is not the only
 * thing that knows: whether a tap can be answered at all is the platform's
 * answer, and saying so is the screen's (#196).
 */
private data class Detail(val label: String, val value: String, val icon: ImageVector, val onTap: (() -> Unit)? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, href: String, notify: (String) -> Unit, modifier: Modifier) {
    val sync by ocrm.sync.collectAsState()
    val contact = load(ocrm, href, initial = null) { ocrm.contact(href) }
    val items = load(ocrm, href, contact?.uid, initial = emptyList<Item>()) { contact?.uid?.let(ocrm::itemsOf).orEmpty() }
    // The rest of the address book: a relationship points at the other end by
    // UID, and the screen has to turn that into a person's name. Read once for
    // the screen rather than once per row, and reused by the form's picker.
    val book = load(ocrm, href, initial = emptyList<Feed.Person>()) { ocrm.people() }
    // Naming the other end of a relationship is not a question about a book.
    // The picker above offers this book, because that is where writing
    // happens; putting a name to a UID asks everybody the phone has, because
    // `Somebody not in this address book` about somebody sitting in the book
    // next door is a sentence the app had the answer to and did not use
    // (#133). Read once for the screen, as `book` is, rather than a query per
    // row.
    val everybody = load(ocrm, href, initial = emptyList<Feed.Person>()) { ocrm.peopleEverywhere() }
    val nameOf: (String) -> String? = { uid -> everybody.firstOrNull { it.uid == uid }?.name }
    // What is already recorded, for the rule that the same pair and type is
    // one relationship. Both directions, because the server checks both.
    val related = load(ocrm, href, contact?.uid, initial = emptyList<club.cloudless.allo.core.Relationships.Existing>()) {
        contact?.uid?.let(ocrm::relationshipsAbout).orEmpty()
    }
    // The groups used in the book this card is in, to suggest from (#337).
    // That book and no other: a group is a word on one address book's cards.
    val bookGroups = load(ocrm, href, contact?.book, initial = emptyList<String>()) { contact?.book?.let(ocrm::groupsIn).orEmpty() }
    var half by remember { mutableStateOf(Half.HISTORY) }
    var only by remember { mutableStateOf<Kind?>(null) }
    var sheet by remember(href) { mutableStateOf(nav.takeLog(href)) }
    var choosingRhythm by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf<Kind?>(null) }
    var editing by remember { mutableStateOf<Item?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var editingGroups by remember { mutableStateOf(false) }

    // Their book, not the one that happened to be open (#127). The sheet is
    // reached from screens that span books now, and everything on it except the
    // card itself is read from the open book: without this it opened with the
    // right name and none of the rows.
    LaunchedEffect(href) { ocrm.showBookOf(href); ocrm.viewed(href) }
    val c = contact ?: return
    // Both halves, on every server. Until #61 a server without the `prm`
    // module left a contact with nothing but their phone number: no history,
    // no reminders, nothing anybody had written about them. The rows are now
    // kept as files when the module is not there, and a contact has their
    // notebook either way.
    val now = ocrm.nowSeconds()
    val today = ocrm.today()

    val noName = stringResource(Res.string.contact_no_name)
    val callLabel = stringResource(Res.string.contact_call)
    val messageLabel = stringResource(Res.string.contact_message)
    val emailLabel = stringResource(Res.string.contact_email)
    // What to say when the button had nowhere to go (#196). Read here with
    // every other label, because `notify` is called from a click rather than
    // from composition, where `stringResource` cannot be asked.
    val noDialer = stringResource(Res.string.contact_no_dialer)
    val noMessages = stringResource(Res.string.contact_no_messages)
    val noMail = stringResource(Res.string.contact_no_mail)
    val sendMineMsg = stringResource(Res.string.contact_send_mine)
    val doneMsg = stringResource(Res.string.action_done)
    val savedMsg = stringResource(Res.string.action_saved)
    val deletedMsg = stringResource(Res.string.action_deleted)
    val contactDeletedMsg = stringResource(Res.string.contact_deleted)

    val phoneLabel = stringResource(Res.string.contact_phone)
    // Read by the search since #190 and written into the archive, and until
    // #200 shown nowhere: searching for a street found somebody whose sheet
    // then had nothing to show for it.
    val addressLabel = stringResource(Res.string.contact_address)
    val websiteLabel = stringResource(Res.string.contact_website)
    val nicknameLabel = stringResource(Res.string.contact_nickname)
    val birthdayLabel = stringResource(Res.string.contact_birthday)
    val noteLabel = stringResource(Res.string.kind_note)
    val birthday = c.card.birthday
    val birthdayValue: String? = if (birthday != null) {
        val (y, m, d) = birthday
        if (y != null) stringResource(Res.string.date_day_month_year, d, longMonth(m), y) else stringResource(Res.string.date_day_month, d, longMonth(m))
    } else null
    // Each line with what a tap on it should do, which for a number or an
    // address is the obvious thing (#198). Before this the buttons at the top
    // took the first of each and everything below was printed and nothing
    // more, so a person with a mobile and a landline had a landline this app
    // would not ring - legible, right there, and only usable by reading it out
    // to another app by hand.
    //
    // A birthday and a note have nothing to open, so they stay as they were: a
    // row that reacts to a tap by doing nothing is what #196 was about.
    val detailRows = buildList {
        // First, like in the archive: what somebody is called is not a detail
        // about them.
        c.card.nickname?.takeIf { it.isNotBlank() }?.let { add(Detail(nicknameLabel, it, AlloIcons.Person)) }
        c.card.phones.forEach { phone -> add(Detail(phoneLabel, phone, AlloIcons.Phone) { if (!platform.dial(phone)) notify(noDialer) }) }
        c.card.emails.forEach { mail -> add(Detail(emailLabel, mail, AlloIcons.Mail) { if (!platform.email(mail)) notify(noMail) }) }
        c.card.addresses.filter { it.isNotBlank() }.forEach { add(Detail(addressLabel, it, AlloIcons.Pin)) }
        c.card.websites.filter { it.isNotBlank() }.forEach { add(Detail(websiteLabel, it, AlloIcons.Link)) }
        birthdayValue?.let { add(Detail(birthdayLabel, it, AlloIcons.Cake)) }
        c.card.note?.takeIf { it.isNotBlank() }?.let { add(Detail(noteLabel, it, AlloIcons.Note)) }
    }

    val cadence = Cadence.of(c.card)
    // What a sheet's rows know, which includes a lunch somebody else is the
    // owner of: `itemsOf` reads those in, and `Participants` finds them.
    val last = remember(items, c.uid) { Feed.lastActivity(items)[c.uid] }
    val rhythm = Rhythm.of(cadence, last, now)
    val marks = remember(items, c.uid, today) { Rhythm.marks(items, c.uid, now) }
    val history = remember(items, only) { Feed.inOrder(items.filter { if (only != null) it.kind == only else it.kind in HISTORY }) }
    val row: @Composable (Item, Boolean) -> Unit = { i, dated ->
        ItemRow(i, now, today, onClick = { editing = i }, onToggle = if (i.kind == Kind.TASK) {
            { done -> ocrm.edit(i.localId, jsonObj("completed" to done)) }
        } else null, onDismiss = if (i.kind == Kind.REMINDER && Feed.nextAt(i) != null) {
            { ocrm.dismiss(i.localId); notify(doneMsg) }
        } else null, nameOf = nameOf, viewer = c.uid, on = if (dated) ocrm.dayOf(i) else null)
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                TopAppBar(
                    title = {},
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
                    actions = {
                        IconButton(onClick = { ocrm.setFavorite(href, !c.favorite) }) {
                            Icon(Icons.Filled.Star, if (c.favorite) stringResource(Res.string.contact_unfavorite) else stringResource(Res.string.contact_favorite),
                                tint = if (c.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                        }
                        IconButton(onClick = { renaming = true }) { Icon(Icons.Filled.Edit, stringResource(Res.string.action_edit)) }
                        // Deleting somebody is one tap further than it was. It
                        // sat beside the pencil, the same size, and takes
                        // everything ever written about them with it.
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(Res.string.action_more)) }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.action_delete), color = MaterialTheme.colorScheme.error) },
                                    onClick = { menu = false; confirmDelete = true },
                                )
                            }
                        }
                    },
                )
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    RhythmAvatar(c.name, c.uid, rhythm, 84.dp)
                    Column(Modifier.weight(1f)) {
                        Text(c.name.ifBlank { noName }, style = MaterialTheme.typography.headlineSmall)
                        c.card.organization?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            item {
                Box(Modifier.padding(top = 16.dp)) {
                    RhythmCard(rhythm, cadence, last?.let { ago(it, now) }, marks, today) { choosingRhythm = true }
                }
            }
            if (c.card.phones.isNotEmpty() || c.card.emails.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        c.card.phones.firstOrNull()?.let { phone ->
                            // Said rather than swallowed: a tablet has no
                            // dialer and a phone from F-Droid often has no
                            // mail client, and before this the button simply
                            // did nothing at all (#196).
                            QuickAction(callLabel, AlloIcons.Phone) { if (!platform.dial(phone)) notify(noDialer) }
                            QuickAction(messageLabel, AlloIcons.Message) { if (!platform.message(phone)) notify(noMessages) }
                        }
                        c.card.emails.firstOrNull()?.let { mail ->
                            QuickAction(emailLabel, AlloIcons.Mail) { if (!platform.email(mail)) notify(noMail) }
                        }
                    }
                }
            }
            if (c.conflict) {
                item {
                    Card(
                        Modifier.fillMaxWidth().padding(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f)),
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(stringResource(Res.string.contact_conflict_body), style = MaterialTheme.typography.bodyMedium)
                            Text(stringResource(Res.string.contact_conflict_hint), style = MaterialTheme.typography.bodySmall)
                            Row {
                                TextButton(onClick = { ocrm.keepMine(href); notify(sendMineMsg) }) { Text(stringResource(Res.string.contact_keep_mine)) }
                                TextButton(onClick = { ocrm.keepServer(href) }) { Text(stringResource(Res.string.contact_keep_server)) }
                            }
                        }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp)) {
                    HalfTab(stringResource(Res.string.contact_tab_history), half == Half.HISTORY) { half = Half.HISTORY }
                    HalfTab(stringResource(Res.string.contact_tab_about, c.name.substringBefore(' ').ifBlank { noName }), half == Half.ABOUT) { half = Half.ABOUT }
                }
            }
            when (half) {
                Half.HISTORY -> {
                    // A filter for each kind there is a row of, and none at
                    // all when that is one kind or fewer: a chip that empties
                    // the list, or changes nothing, is a chip to be ignored.
                    val there = HISTORY.filter { k -> items.any { it.kind == k } }
                    if (there.size > 1 || only != null) item {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = only == null, onClick = { only = null }, label = { Text(stringResource(Res.string.filter_all)) })
                            for (k in there) FilterChip(selected = only == k, onClick = { only = if (only == k) null else k }, label = { Text(kindLabel(k)) })
                        }
                    }
                    if (history.isEmpty()) item { EmptyState(stringResource(Res.string.contact_nothing), stringResource(Res.string.contact_nothing_hint)) }
                    var month: Pair<Int, Int>? = null
                    for (i in history) {
                        val at = ocrm.dayOf(i)
                        if (at.year to at.month != month) {
                            month = at.year to at.month
                            // Keyed by the row under it and not by the month. Rows
                            // are ordered by the moment and headed by the day,
                            // and near midnight on the last of a month the two
                            // can disagree: a second heading is a wrinkle, a
                            // second key is a crash.
                            item(key = "month-" + i.localId) {
                                val name = longMonth(at.month).replaceFirstChar { it.uppercase() }
                                Text(
                                    if (at.year == today.year) name else stringResource(Res.string.date_month_year, name, at.year),
                                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 20.dp, top = 18.dp, bottom = 4.dp),
                                )
                            }
                        }
                        item(key = i.localId) { row(i, true) }
                    }
                }
                Half.ABOUT -> {
                    item { SectionTitle(stringResource(Res.string.contact_tab_details)) }
                    // Where phones and emails come from depends on the card: a
                    // local one has no web copy to edit (#316).
                    if (detailRows.isEmpty()) item {
                        EmptyState(
                            stringResource(Res.string.contact_empty),
                            stringResource(
                                when (detailsWay(c.book, platform.canImportContacts)) {
                                    DetailsWay.WEB -> Res.string.contact_empty_hint
                                    DetailsWay.IMPORT -> Res.string.contact_empty_hint_import
                                    DetailsWay.NOWHERE -> Res.string.contact_empty_hint_nowhere
                                },
                            ),
                        )
                    }
                    itemsIndexed(detailRows) { n, row ->
                        GroupRow(n, detailRows.size, row.onTap?.let { Modifier.clickable(onClick = it) } ?: Modifier, inset = 56.dp) {
                            DetailLine(row)
                        }
                    }
                    // The card's own CATEGORIES (#337), which the search
                    // finds somebody by and People filters on: shown where
                    // the rest of the card is, and edited from here.
                    val groups = Groups.of(c.card)
                    item(key = "groups") { ShelfTitle(stringResource(Res.string.contact_groups)) { editingGroups = true } }
                    if (groups.isNotEmpty()) item(key = "groups-list") {
                        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (g in groups) FilterChip(selected = true, onClick = { editingGroups = true }, label = { Text(g) })
                        }
                    }
                    for (shelf in SHELVES) {
                        val on = Feed.inOrder(items.filter { it.kind in shelf.kinds })
                        item(key = shelf.adds.name) { ShelfTitle(stringResource(shelf.label)) { form = shelf.adds } }
                        itemsIndexed(on, key = { _, i -> i.localId }) { n, i -> GroupRow(n, on.size, inset = 68.dp) { row(i, false) } }
                    }
                }
            }
            item { Box(Modifier.padding(48.dp)) }
        }
        LogButton(Modifier.align(Alignment.BottomEnd)) { sheet = true }
    }

    if (choosingRhythm) {
        FormSheet(onDismiss = { choosingRhythm = false }) {
            CadencePicker(cadence) { picked ->
                ocrm.editContact(href) { card -> Cadence.put(card, picked) }
                choosingRhythm = false
            }
        }
    }

    if (sheet) {
        LogSheet(
            who = c, book = book, today = today, now = now,
            onDismiss = { sheet = false },
            onOther = { sheet = false; form = it },
        ) { k, input ->
            ocrm.add(k, c.uid, input)
            sheet = false
            notify(savedMsg)
            // Where the row went, or saving it looks like losing it.
            half = if (k in HISTORY) Half.HISTORY else Half.ABOUT
            only = null
        }
    }

    form?.let { k ->
        val save: (JsonValue.Obj) -> Unit = { input ->
            ocrm.add(k, c.uid, input)
            form = null
            notify(savedMsg)
            half = if (k in HISTORY) Half.HISTORY else Half.ABOUT
            only = null
        }
        when (k) {
            Kind.RELATIONSHIP -> RelationshipForm(contactUid = c.uid, contactName = c.name, book = book, existing = related, item = null, onDismiss = { form = null }, onSave = save)
            Kind.LIFE_EVENT -> LifeEventForm(book = book, writtenFrom = c.uid, item = null, onDismiss = { form = null }, onSave = save)
            else -> ItemForm(kind = k, existing = null, today = today, onDismiss = { form = null }, onSave = save, book = book, owner = c.uid)
        }
    }
    editing?.let { i ->
        val remove = { ocrm.remove(i.localId); editing = null; notify(deletedMsg) }
        val save: (JsonValue.Obj) -> Unit = { input -> ocrm.edit(i.localId, input); editing = null }
        when (i.kind) {
            Kind.RELATIONSHIP -> RelationshipForm(contactUid = c.uid, contactName = c.name, book = book, existing = related, item = i, onDismiss = { editing = null }, onDelete = remove, onSave = save)
            Kind.LIFE_EVENT -> LifeEventForm(book = book, writtenFrom = c.uid, item = i, onDismiss = { editing = null }, onDelete = remove, onSave = save)
            Kind.JOURNAL_ENTRY -> JournalForm(people = book, today = today, item = i, onDismiss = { editing = null }, onDelete = remove, onSave = save)
            else -> ItemForm(kind = i.kind, existing = i, today = today, onDismiss = { editing = null }, onDelete = remove, onSave = save, book = book, owner = i.contact)
        }
    }
    if (renaming) {
        var name by remember { mutableStateOf(c.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(Res.string.contact_name)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    ocrm.editContact(href) { it.rename(name) }
                    renaming = false
                }) { Text(stringResource(Res.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    if (editingGroups) {
        GroupsEditor(
            current = Groups.of(c.card),
            offered = bookGroups,
            onDismiss = { editingGroups = false },
        ) { picked ->
            ocrm.setGroups(href, picked)
            editingGroups = false
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(Res.string.contact_delete_confirm, c.name)) },
            // The book this person is in, not the open one and not "the server":
            // the sheet reaches across books, and it had a sentence of its own
            // that named a server on every phone (#300).
            text = { Text(deleteHint(c.book, 1)) },
            confirmButton = {
                TextButton(onClick = { ocrm.deleteContact(href); confirmDelete = false; nav.back(); notify(contactDeletedMsg) }) { Text(stringResource(Res.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
}

/**
 * Which groups somebody is in (#337): the ones they are in, to take them out
 * of, a field for a new one, and the book's others to pick from, narrowed by
 * what is typed.
 *
 * A name typed that the book already has in other capitals becomes that
 * group, spelt as the book spells it: `familia` typed next to an existing
 * `Familia` is somebody meaning the same people, and a second spelling would
 * only be told apart from the first by the filter treating them as one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupsEditor(current: List<String>, offered: List<String>, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    var chosen by remember { mutableStateOf(current) }
    var typed by remember { mutableStateOf("") }
    fun withTyped(): List<String> {
        val name = typed.trim()
        if (name.isEmpty()) return chosen
        val spelt = offered.firstOrNull { Groups.same(it, name) } ?: name
        return if (chosen.any { Groups.same(it, spelt) }) chosen else chosen + spelt
    }
    val add = { chosen = withTyped(); typed = "" }
    val left = offered.filter { g ->
        chosen.none { Groups.same(it, g) } && (typed.isBlank() || Groups.key(g).contains(Groups.key(typed)))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.contact_groups)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(Res.string.contact_groups_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (chosen.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (g in chosen) {
                        FilterChip(
                            selected = true,
                            onClick = { chosen = chosen.filterNot { Groups.same(it, g) } },
                            label = { Text(g) },
                            trailingIcon = { Icon(Icons.Filled.Close, stringResource(Res.string.contact_groups_remove, g), Modifier.size(18.dp)) },
                        )
                    }
                }
                OutlinedTextField(
                    typed, { typed = it },
                    label = { Text(stringResource(Res.string.contact_groups_new)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    trailingIcon = { TextButton(enabled = typed.isNotBlank(), onClick = add) { Text(stringResource(Res.string.contact_groups_add)) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (left.isNotEmpty()) {
                    Text(stringResource(Res.string.contact_groups_existing), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (g in left) FilterChip(selected = false, onClick = { chosen = chosen + g; typed = "" }, label = { Text(g) })
                    }
                }
            }
        },
        confirmButton = {
            // What is typed and not yet added counts: Save is how most people
            // finish, and dropping the group they just wrote would be a save
            // that did not save.
            TextButton(onClick = { onSave(withTyped()) }) { Text(stringResource(Res.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

@Composable
private fun RowScope.QuickAction(label: String, icon: ImageVector, onClick: () -> Unit) {
    FilledTonalButton(onClick, Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(icon, null, Modifier.size(19.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 7.dp))
    }
}

@Composable
private fun RowScope.HalfTab(label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.weight(1f).clip(RoundedCornerShape(13.dp)).background(if (on) Allo.card else Color.Transparent)
            .selectable(selected = on, role = Role.Tab, onClick = onClick).padding(vertical = 12.dp, horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * How things stand with somebody, and the year behind it.
 *
 * The first thing on the sheet, because it is the question the app exists for.
 * It was four taps in, under the phone numbers of the first tab.
 */
@Composable
private fun RhythmCard(state: Rhythm.State, cadence: Cadence?, spoke: String?, marks: List<Float>, today: CivilDate, onRhythm: () -> Unit) {
    Panel {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    state is Rhythm.State.Past -> pluralStringResource(Res.plurals.rhythm_silent, state.days.toInt(), state.days.toInt())
                    spoke != null -> stringResource(Res.string.rhythm_spoke, spoke)
                    else -> stringResource(Res.string.rhythm_nothing)
                },
                style = MaterialTheme.typography.titleMedium,
                color = if (state is Rhythm.State.Past) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRhythm) { Text(if (cadence == null) stringResource(Res.string.rhythm_set) else cadenceLabel(cadence)) }
        }
        // No strip with nothing on it: a flat line reads as a year of silence,
        // and what it would mean is that nobody has written anything down.
        if (marks.isNotEmpty()) YearPulse(marks, state is Rhythm.State.Past, today, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp))
    }
}

@Composable
private fun DetailLine(row: Detail) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(row.icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(row.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(row.value, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ShelfTitle(label: String, onAdd: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(label, Modifier.weight(1f))
        IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, stringResource(Res.string.action_add_to, label), tint = MaterialTheme.colorScheme.primary) }
    }
}

/**
 * One logged thing, as a row.
 *
 * The only row for an [Item] in the app, on purpose. #188 was a second one,
 * written by hand for the task list, which drew a tick that was decoration
 * while this row has drawn a working checkbox all along: the same data, one
 * screen away, offering the action and not offering it.
 *
 * [extra] is for a list that crosses the sheet it was written on - the task
 * list has to say whose task this is - and goes after whatever the kind puts
 * in the supporting line.
 *
 * [on] is for a history: the day goes at the right edge, where a column of
 * them can be read down, and out of the supporting line.
 */
@Composable
fun ItemRow(i: Item, now: Long, today: CivilDate, onClick: () -> Unit, onToggle: ((Boolean) -> Unit)? = null, onDismiss: (() -> Unit)? = null, nameOf: (String) -> String? = { null }, extra: String? = null, viewer: String? = null, on: CivilDate? = null) {
    val d = i.data
    val sub = when (i.kind) {
        Kind.ACTIVITY -> {
            val at = d.long("happened_at")
            val agoText = if (at != null && on == null) ago(at, now) else ""
            // Who else was there: the participants besides whoever's sheet this
            // row is on, named, with UIDs that no longer resolve dropped (#59).
            val self = viewer ?: i.contact
            val others = Participants.of(i.data, i.contact).filter { it != self }.mapNotNull(nameOf).filter { it.isNotBlank() }
            // The details too. They were typed into the form, written to the
            // archive and shown by no screen until the form was opened again.
            listOf(activityLabel(d.string("kind")), others.joinToString(", "), agoText, d.string("description").orEmpty())
                .filter { it.isNotBlank() }.joinToString(" · ")
        }
        Kind.NOTE -> d.string("body").orEmpty().takeIf { d.string("title")?.isNotBlank() == true }.orEmpty()
        Kind.TASK -> {
            val due = d.long("due_at")
            if (due != null) stringResource(Res.string.item_due, shortDate(CivilDate.ofEpochSecond(due), today)) else ""
        }
        Kind.REMINDER -> {
            val next = Feed.nextAt(i)
            val nextText = if (next != null) "${shortDate(next, today)} (${countdown(next.toEpochDay() - today.toEpochDay())})" else stringResource(Res.string.item_finished)
            listOf(frequencyLabel(d.string("frequency"), d.long("recur_every")), nextText).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        Kind.DATE -> {
            val m = d.long("month")?.toInt()
            if (m != null) {
                val day = d.long("day") ?: 1
                val y = d.long("year")?.toInt()
                if (y != null) stringResource(Res.string.date_day_month_year, day, longMonth(m), y) else stringResource(Res.string.date_day_month, day, longMonth(m))
            } else ""
        }
        Kind.PET -> listOf(speciesLabel(d.string("species")), d.string("breed").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        Kind.GIFT -> {
            val status = when (d.string("status")) {
                "given" -> stringResource(Res.string.gift_status_given)
                "received" -> stringResource(Res.string.gift_status_received)
                else -> stringResource(Res.string.gift_status_idea)
            }
            listOf(status, money(d.long("amount"), d.string("currency"))).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        Kind.DEBT -> {
            val dir = if (d.string("direction") == "i_owe") stringResource(Res.string.debt_i_owe) else stringResource(Res.string.debt_they_owe)
            dir + if (d.string("status") == "settled") stringResource(Res.string.debt_settled) else ""
        }
        Kind.RELATIONSHIP -> {
            // The type, which is the half the title does not carry. Dropped
            // only when the title is showing the type itself, which is the row
            // with no other end recorded at all: a UID this phone cannot
            // resolve still needs its type here, since the title now says the
            // person cannot be named rather than naming the relationship.
            val type = if (Relationships.otherEnd(d, nameOf) is Relationships.OtherEnd.Missing) {
                ""
            } else {
                relationshipLabel(d.string("type"))
            }
            listOf(type, d.string("note").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        Kind.LIFE_EVENT -> {
            // When, where, and who else was there, because an event belongs to
            // several people and a row on one sheet that does not name the
            // others reads as something that happened alone.
            val type = if (d.string("title")?.isNotBlank() == true) eventTypeLabel(d.string("type")) else ""
            val others = LifeEvents.participantsOf(d)
                .mapNotNull { p -> p.contact?.let(nameOf) ?: p.name }
                .filter { it.isNotBlank() }
            listOf(type, eventDate(d.obj("date")), d.string("place").orEmpty(), others.joinToString(", "))
                .filter { it.isNotEmpty() }.joinToString(" · ")
        }
        Kind.JOURNAL_ENTRY -> {
            val day = Journal.writtenAbout(d)?.let { shortDate(CivilDate.ofEpochSecond(it), today) }.orEmpty()
            // The glyph is already the row's leading content, so the word on
            // its own: "🙂 · 🙂 Good" is one mood said twice.
            val mood = if (d.string("mood").isNullOrBlank()) "" else moodLabel(d.string("mood"))
            val body = d.string("body").orEmpty().takeIf { d.string("title")?.isNotBlank() == true }.orEmpty()
            listOf(if (on != null) "" else day, mood, body).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        else -> ""
    }
    val line = listOf(sub, extra.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
    // Three states, and the one that matters is the middle one: refused is not
    // waiting. A row the server has already turned down showing "not synced"
    // reads as "give it a minute", when what it needs is somebody to change it
    // - which is what tapping it does (#138).
    val state = when {
        i.rejected -> stringResource(Res.string.item_refused)
        i.waitingToSend -> stringResource(Res.string.item_unsynced)
        else -> null
    }
    val done = i.kind == Kind.TASK && d.long("completed_at") != null
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(if (on != null && onToggle == null) Allo.card else Color.Transparent), contentAlignment = Alignment.Center) {
            when {
                onToggle != null -> Checkbox(checked = done, onCheckedChange = onToggle)
                // The glyph the web app uses, for the reason it gives: a
                // history read down its left edge, instead of a column of
                // identical rows.
                i.kind == Kind.LIFE_EVENT -> Text(LifeEvents.emojiOf(d.string("type")), style = MaterialTheme.typography.titleLarge)
                i.kind == Kind.JOURNAL_ENTRY && !d.string("mood").isNullOrBlank() ->
                    Text(Journal.emojiOf(d.string("mood")), style = MaterialTheme.typography.titleLarge)
                // Named, since the word for the kind is no longer written
                // over the row: the icon is the only thing saying it.
                else -> Icon(
                    if (i.kind == Kind.ACTIVITY) activityIcon(d.string("kind")) else kindIcon(i.kind),
                    kindLabel(i.kind), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    itemTitle(i, nameOf), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
                    color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (on != null) {
                    Text(
                        shortDate(on, today),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (line.isNotEmpty()) Text(line, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state != null) Text(state, style = MaterialTheme.typography.labelMedium, color = if (i.rejected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onDismiss != null) TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_done)) }
    }
}

/**
 * How often this person is worth hearing from.
 *
 * Shown as chips with "never" among them rather than as a switch plus a
 * length: not being chased is a choice of the same kind as being chased
 * monthly, and it is the default, so it reads better as the first option than
 * as the absence of the others.
 *
 * Written straight to the card on every tap, with no confirmation. There is
 * nothing to lose by it - the previous value was one chip away - and a
 * "save" on a single choice is a step that only exists to be forgotten.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CadencePicker(current: Cadence?, onPick: (Cadence?) -> Unit) {
    Column {
        Text(stringResource(Res.string.cadence_title), style = MaterialTheme.typography.titleLarge)
        Text(
            stringResource(Res.string.cadence_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
            for (option in listOf(null) + Cadence.entries) {
                FilterChip(selected = current == option, onClick = { onPick(option) }, label = { Text(cadenceLabel(option)) })
            }
        }
    }
}
