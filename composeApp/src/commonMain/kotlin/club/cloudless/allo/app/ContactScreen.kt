package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Cadence
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Journal
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.LifeEvents
import club.cloudless.allo.core.Participants
import club.cloudless.allo.core.Relationships
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The tabs of a contact, the same split as the web app's PRM panel. */
private enum class ContactTab(val label: StringResource, val kinds: Set<Kind>) {
    DETAILS(Res.string.contact_tab_details, emptySet()),
    // A journal entry that names this person is part of what happened with
    // them; the server's own journal filter takes a contact for the same
    // reason. It is read here and written from the journal screen, which is
    // where a diary is kept.
    ACTIVITY(Res.string.contact_tab_activity, setOf(Kind.ACTIVITY, Kind.NOTE, Kind.TASK, Kind.JOURNAL_ENTRY)),
    DATES(Res.string.contact_tab_dates, setOf(Kind.DATE, Kind.REMINDER)),
    PEOPLE(Res.string.contact_tab_people, setOf(Kind.RELATIONSHIP)),
    EVENTS(Res.string.contact_tab_events, setOf(Kind.LIFE_EVENT)),
    PETS(Res.string.contact_tab_pets, setOf(Kind.PET)),
    THINGS(Res.string.contact_tab_things, setOf(Kind.GIFT, Kind.DEBT)),
}

/**
 * A line of the details tab, and what a tap on it does, if anything (#198).
 *
 * The action rather than the value's kind, because the row is not the only
 * thing that knows: whether a tap can be answered at all is the platform's
 * answer, and saying so is the screen's (#196).
 */
private data class Detail(val label: String, val value: String, val onTap: (() -> Unit)? = null)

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
    var tab by remember { mutableStateOf(ContactTab.ACTIVITY) }
    var sheet by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf<Kind?>(null) }
    var editing by remember { mutableStateOf<Item?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }

    // Their book, not the one that happened to be open (#127). The sheet is
    // reached from screens that span books now, and everything on it except the
    // card itself is read from the open book: without this it opened with the
    // right name and none of the rows.
    LaunchedEffect(href) { ocrm.showBookOf(href); ocrm.viewed(href) }
    val c = contact ?: return
    // Every tab, on every server. Until #61 a server without the `prm` module
    // left a contact with nothing but their phone number: no history, no
    // reminders, nothing anybody had written about them. The rows are now kept
    // as files when the module is not there, and a contact has their notebook
    // either way.
    val tabs = ContactTab.entries
    val shownTab = if (tab in tabs) tab else ContactTab.DETAILS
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
        c.card.nickname?.takeIf { it.isNotBlank() }?.let { add(Detail(nicknameLabel, it)) }
        c.card.phones.forEach { phone -> add(Detail(phoneLabel, phone) { if (!platform.dial(phone)) notify(noDialer) }) }
        c.card.emails.forEach { mail -> add(Detail(emailLabel, mail) { if (!platform.email(mail)) notify(noMail) }) }
        c.card.addresses.filter { it.isNotBlank() }.forEach { add(Detail(addressLabel, it)) }
        c.card.websites.filter { it.isNotBlank() }.forEach { add(Detail(websiteLabel, it)) }
        birthdayValue?.let { add(Detail(birthdayLabel, it)) }
        c.card.note?.takeIf { it.isNotBlank() }?.let { add(Detail(noteLabel, it)) }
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
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, stringResource(Res.string.action_delete)) }
                    },
                )
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(c.name, c.uid, 88.dp)
                    Text(c.name.ifBlank { noName }, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 12.dp))
                    c.card.organization?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        c.card.phones.firstOrNull()?.let { phone ->
                            // Said rather than swallowed: a tablet has no
                            // dialer and a phone from F-Droid often has no
                            // mail client, and before this the button simply
                            // did nothing at all (#196).
                            QuickAction(callLabel) { FilledTonalIconButton(onClick = { if (!platform.dial(phone)) notify(noDialer) }) { Icon(Icons.Filled.Call, null) } }
                            QuickAction(messageLabel) { FilledTonalIconButton(onClick = { if (!platform.message(phone)) notify(noMessages) }) { Text("✉︎") } }
                        }
                        c.card.emails.firstOrNull()?.let { mail ->
                            QuickAction(emailLabel) { FilledTonalIconButton(onClick = { if (!platform.email(mail)) notify(noMail) }) { Icon(Icons.Filled.Email, null) } }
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
            if (tabs.size > 1) {
                item {
                    ScrollableTabRow(selectedTabIndex = tabs.indexOf(shownTab), edgePadding = 16.dp, modifier = Modifier.padding(top = 16.dp)) {
                        for (t in tabs) {
                            val n = items.count { it.kind in t.kinds }
                            Tab(selected = t == shownTab, onClick = { tab = t }, text = { Text(if (n > 0) "${stringResource(t.label)} · $n" else stringResource(t.label)) })
                        }
                    }
                }
            }
            when (shownTab) {
                ContactTab.DETAILS -> {
                    // Above the fields read off the card rather than below
                    // them: it is the one thing on this tab that is a decision
                    // rather than a fact, and a card with no phone and no
                    // birthday would otherwise bury it under an empty state.
                    item {
                        CadencePicker(Cadence.of(c.card)) { picked ->
                            ocrm.editContact(href) { card -> Cadence.put(card, picked) }
                        }
                    }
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
                    items(detailRows) { row ->
                        ListItem(
                            overlineContent = { Text(row.label) },
                            headlineContent = { Text(row.value) },
                            modifier = row.onTap?.let { Modifier.clickable(onClick = it) } ?: Modifier,
                        )
                    }
                }
                else -> {
                    val shown = Feed.inOrder(items.filter { it.kind in shownTab.kinds })
                    if (shown.isEmpty()) item { EmptyState(stringResource(Res.string.contact_nothing), stringResource(Res.string.contact_nothing_hint)) }
                    items(shown, key = { it.localId }) { i ->
                        ItemRow(i, now, today, onClick = { editing = i }, onToggle = if (i.kind == Kind.TASK) {
                            { done -> ocrm.edit(i.localId, jsonObj("completed" to done)) }
                        } else null, onDismiss = if (i.kind == Kind.REMINDER && Feed.nextAt(i) != null) {
                            { ocrm.dismiss(i.localId); notify(doneMsg) }
                        } else null, nameOf = nameOf, viewer = c.uid)
                    }
                }
            }
            item { Box(Modifier.padding(48.dp)) }
        }
        ExtendedFloatingActionButton(
            onClick = { sheet = true },
            icon = { Icon(Icons.Filled.Add, null) },
            text = { Text(stringResource(Res.string.contact_log)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }

    if (sheet) {
        ModalBottomSheet(onDismissRequest = { sheet = false }) {
            Text(stringResource(Res.string.contact_log_for, c.name.substringBefore(' ')), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, bottom = 8.dp))
            for ((k, label) in listOf(
                Kind.ACTIVITY to Res.string.contact_sheet_activity,
                Kind.NOTE to Res.string.kind_note,
                Kind.TASK to Res.string.kind_task,
                Kind.REMINDER to Res.string.kind_reminder,
                Kind.DATE to Res.string.contact_sheet_date,
                Kind.RELATIONSHIP to Res.string.contact_sheet_relationship,
                Kind.LIFE_EVENT to Res.string.contact_sheet_life_event,
                Kind.PET to Res.string.kind_pet,
                Kind.GIFT to Res.string.kind_gift,
                Kind.DEBT to Res.string.kind_debt,
            )) {
                ListItem(headlineContent = { Text(stringResource(label)) }, modifier = Modifier.clickable { sheet = false; form = k })
            }
            Box(Modifier.padding(16.dp))
        }
    }

    form?.let { k ->
        val save: (JsonValue.Obj) -> Unit = { input ->
            ocrm.add(k, c.uid, input)
            form = null
            notify(savedMsg)
            tab = ContactTab.entries.first { k in it.kinds }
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

@Composable
private fun QuickAction(label: String, button: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        button()
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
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
 */
fun ItemRow(i: Item, now: Long, today: club.cloudless.allo.core.CivilDate, onClick: () -> Unit, onToggle: ((Boolean) -> Unit)? = null, onDismiss: (() -> Unit)? = null, nameOf: (String) -> String? = { null }, extra: String? = null, viewer: String? = null) {
    val d = i.data
    val sub = when (i.kind) {
        Kind.ACTIVITY -> {
            val at = d.long("happened_at")
            val agoText = if (at != null) ago(at, now) else ""
            // Who else was there: the participants besides whoever's sheet this
            // row is on, named, with UIDs that no longer resolve dropped (#59).
            val self = viewer ?: i.contact
            val others = Participants.of(i.data, i.contact).filter { it != self }.mapNotNull(nameOf).filter { it.isNotBlank() }
            listOf(activityLabel(d.string("kind")), others.joinToString(", "), agoText).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        Kind.NOTE -> d.string("body").orEmpty().takeIf { d.string("title")?.isNotBlank() == true }.orEmpty()
        Kind.TASK -> {
            val due = d.long("due_at")
            if (due != null) stringResource(Res.string.item_due, shortDate(club.cloudless.allo.core.CivilDate.ofEpochSecond(due), today)) else ""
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
            val day = Journal.writtenAbout(d)?.let { shortDate(club.cloudless.allo.core.CivilDate.ofEpochSecond(it), today) }.orEmpty()
            // The glyph is already the row's leading content, so the word on
            // its own: "🙂 · 🙂 Good" is one mood said twice.
            val mood = if (d.string("mood").isNullOrBlank()) "" else moodLabel(d.string("mood"))
            val body = d.string("body").orEmpty().takeIf { d.string("title")?.isNotBlank() == true }.orEmpty()
            listOf(day, mood, body).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        else -> ""
    }
    val line = listOf(sub, extra.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
    ListItem(
        headlineContent = { Text(itemTitle(i, nameOf), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (line.isNotEmpty()) { { Text(line, maxLines = 3, overflow = TextOverflow.Ellipsis) } } else null,
        // Three states, and the one that matters is the middle one: refused is
        // not waiting. A row the server has already turned down showing "not
        // synced" reads as "give it a minute", when what it needs is somebody
        // to change it - which is what tapping it does (#138).
        overlineContent = {
            Text(
                kindLabel(i.kind) + when {
                    i.rejected -> " · " + stringResource(Res.string.item_refused)
                    i.waitingToSend -> " · " + stringResource(Res.string.item_unsynced)
                    else -> ""
                },
                color = if (i.rejected) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
        },
        leadingContent = when {
            onToggle != null -> { { Checkbox(checked = d.long("completed_at") != null, onCheckedChange = onToggle) } }
            // The glyph the web app uses, for the reason it gives: a history
            // read down its left edge, instead of a column of identical rows.
            i.kind == Kind.LIFE_EVENT -> { { Text(LifeEvents.emojiOf(d.string("type")), style = MaterialTheme.typography.headlineSmall) } }
            i.kind == Kind.JOURNAL_ENTRY && !d.string("mood").isNullOrBlank() ->
                { { Text(Journal.emojiOf(d.string("mood")), style = MaterialTheme.typography.headlineSmall) } }
            else -> null
        },
        trailingContent = if (onDismiss != null) {
            { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_done)) } }
        } else null,
        modifier = Modifier.clickable(onClick = onClick),
    )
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
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(Res.string.cadence_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(Res.string.cadence_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
            for (option in listOf(null) + Cadence.entries) {
                FilterChip(selected = current == option, onClick = { onPick(option) }, label = { Text(cadenceLabel(option)) })
            }
        }
    }
}
