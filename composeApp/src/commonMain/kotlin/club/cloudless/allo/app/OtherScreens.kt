package club.cloudless.allo.app

import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.RadioButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import club.cloudless.allo.core.CivilDate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import club.cloudless.allo.core.Palette
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.core.Backup
import club.cloudless.allo.core.SealedBackup
import club.cloudless.allo.data.sealingPrimitives
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import club.cloudless.allo.core.Export
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Transport
import club.cloudless.allo.core.TransportMove
import club.cloudless.allo.data.Ocrm
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
private fun sectionLabel(s: Feed.Section, today: CivilDate): String = when (s) {
    Feed.Section.Overdue -> stringResource(Res.string.bucket_overdue)
    Feed.Section.Week -> stringResource(Res.string.bucket_this_week)
    // The year only where the month alone would name the wrong one: a year
    // from now is the same month as today.
    is Feed.Section.Month -> longMonth(s.month).replaceFirstChar { it.uppercase() }.let { name ->
        if (s.year == today.year || s.month < today.month) name else stringResource(Res.string.date_month_year, name, s.year)
    }
}

/** Everything the book has coming - reminders, tasks with a day on them and the
 *  anniversaries of important dates - by when it falls. Marking a reminder done
 *  works offline: it moves to its next date at once. A date has nothing to
 *  mark: it is a fact about somebody, and it comes round again next year
 *  regardless. */
@Composable
fun UpcomingScreen(ocrm: Ocrm, nav: Navigator, notify: (String) -> Unit, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    val data = load(ocrm, book, initial = null) {
        val contacts = ocrm.contactListEverywhere()
        val items = (Feed.UPCOMING_KINDS + Kind.TASK).flatMap { ocrm.itemsOfKindEverywhere(it) }
        Triple(Feed.agenda(items, ocrm.peopleEverywhere(), ocrm.today()), contacts.associate { it.uid to it.name }, contacts.associate { it.uid to it.href })
    } ?: return
    val (groups, names, hrefs) = data
    val today = ocrm.today()
    val doneLabel = stringResource(Res.string.action_done)
    var choosing by remember { mutableStateOf(false) }
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item { ScreenTitle(stringResource(Res.string.upcoming_title)) }
            if (groups.isEmpty()) item { EmptyState(stringResource(Res.string.upcoming_empty), stringResource(Res.string.upcoming_empty_hint)) }
            for ((section, list) in groups) {
                item {
                    SectionTitle(sectionLabel(section, today))
                }
                itemsIndexed(list, key = { _, r -> Feed.plannedKey(r.what) }) { i, r ->
                    val uid = when (val w = r.what) {
                        is Feed.Attention.Reminder -> w.item.contact
                        is Feed.Attention.Task -> w.item.contact
                        is Feed.Attention.Birthday -> w.person.uid
                        is Feed.Attention.Stale -> w.person.uid
                    }
                    GroupRow(i, list.size, Modifier.clickable { hrefs[uid]?.let { nav.go(Screen.Contact(it)) } }, inset = 72.dp) {
                        PlannedLine(r, names[uid].orEmpty(), doneLabel) {
                            when (val w = r.what) {
                                is Feed.Attention.Reminder -> ocrm.dismiss(w.item.localId)
                                is Feed.Attention.Task -> ocrm.edit(w.item.localId, jsonObj("completed" to true))
                                else -> Unit
                            }
                            notify(doneLabel)
                        }
                    }
                }
            }
            item { Box(Modifier.padding(48.dp)) }
        }
        LogButton(Modifier.align(Alignment.BottomEnd)) { choosing = true }
    }
    if (choosing) WhoSheet(ocrm, onDismiss = { choosing = false }) { choosing = false; nav.log(it.href) }
}

/** One line of the agenda: the day, what it is, and the way to be done with it
 *  where there is one. */
@Composable
private fun PlannedLine(r: Feed.Planned, name: String, doneLabel: String, onDone: () -> Unit) {
    val what = r.what
    val item = when (what) {
        is Feed.Attention.Reminder -> what.item
        is Feed.Attention.Task -> what.item
        else -> null
    }
    val born = (what as? Feed.Attention.Birthday)?.person?.birthday?.first
    val age = born?.let { r.date.year - it }?.takeIf { it > 0 }
    val title = when (what) {
        // Said about the person, because the person is all there is: it is a
        // field on their card and has no name of its own.
        is Feed.Attention.Birthday -> when {
            name.isBlank() -> dateKindLabel("birthday")
            age != null -> pluralStringResource(Res.plurals.birthday_turns, age, name, age)
            else -> stringResource(Res.string.birthday_of, name)
        }
        is Feed.Attention.Task -> itemTitle(what.item)
        else -> item?.data?.string("label")?.takeIf { it.isNotBlank() } ?: dateKindLabel(item?.data?.string("kind"))
    }
    val kind = when (item?.kind) {
        Kind.DATE -> dateKindLabel(item.data.string("kind"))
        Kind.REMINDER -> frequencyLabel(item.data.string("frequency"), item.data.long("recur_every"))
        Kind.TASK -> kindLabel(Kind.TASK)
        else -> ""
    }
    val who = if (what is Feed.Attention.Birthday) "" else name
    val ink = when {
        r.days < 0 -> MaterialTheme.colorScheme.tertiary
        r.days == 0L -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) { DayMark(r.date, ink) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                // A label that is only the word for the kind is not said twice.
                listOf(who, countdown(r.days), kind.takeIf { !it.equals(title, ignoreCase = true) }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (item?.kind == Kind.REMINDER || item?.kind == Kind.TASK) {
            FilledTonalButton(onClick = onDone, shape = RoundedCornerShape(14.dp), contentPadding = PaddingValues(horizontal = 14.dp)) { Text(doneLabel) }
        } else {
            Icon(AlloIcons.Cake, null, Modifier.padding(end = 8.dp).size(21.dp), tint = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
fun MoreScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, accent: AccentChoice, notify: (String) -> Unit, modifier: Modifier) {
    val sync by ocrm.sync.collectAsState()
    val connection by ocrm.connection.collectAsState()
    val book by ocrm.book.collectAsState()
    val version by ocrm.version.collectAsState()
    // Counts rows, so it has to be read again after a write: the phone's own
    // book appears in this list the moment it holds its first contact.
    val books = remember(version, book, connection) { ocrm.visibleBooks() }
    val account = connection?.let { "${it.user} · ${it.server.removePrefix("https://")}" }
    // The rows of the card of their data, gathered first because which of them there are
    // depends on the platform, and a card has to know its last row to round it.
    val yours = buildList<@Composable () -> Unit> {
        if (platform.canImportContacts) add {
            ListItem(
                headlineContent = { Text(stringResource(Res.string.more_import)) },
                leadingContent = { RowIcon(AlloIcons.Download) }, colors = onCard(),
                modifier = Modifier.clickable { nav.go(Screen.Import) },
            )
        }
        // On every platform: two cards for one person come from typing
        // somebody twice as much as from importing them (#338).
        add {
            ListItem(
                headlineContent = { Text(stringResource(Res.string.more_duplicates)) },
                leadingContent = { RowIcon(AlloIcons.People) }, colors = onCard(),
                modifier = Modifier.clickable { nav.go(Screen.Duplicates) },
            )
        }
        if (platform.canSaveFile) {
            add { ExportRow(ocrm, platform, notify) }
            add { BackupRow(ocrm, platform, accent, notify) }
        }
        if (platform.canReadFile) add { RestoreRow(ocrm, platform, accent, notify) }
    }
    LazyColumn(modifier.fillMaxSize()) {
        item { ScreenTitle(stringResource(Res.string.more_title)) }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(AlloIcons.Book, stringResource(Res.string.more_journal)) { nav.go(Screen.Journal) }
                Tile(AlloIcons.Paw, stringResource(Res.string.more_pets)) { nav.go(Screen.Pets) }
                Tile(AlloIcons.Task, stringResource(Res.string.more_tasks)) { nav.go(Screen.Tasks) }
            }
        }
        if (books.size > 1) {
            item { SectionTitle(stringResource(Res.string.more_book)) }
            itemsIndexed(books) { i, b ->
                GroupRow(i, books.size, Modifier.selectable(selected = b == book, role = Role.RadioButton) { ocrm.selectBook(b) }, inset = 16.dp) {
                    ListItem(headlineContent = { Text(bookName(b)) }, trailingContent = { RadioButton(selected = b == book, onClick = null) }, colors = onCard())
                }
            }
        }
        if (yours.isNotEmpty()) {
            item { SectionTitle(stringResource(Res.string.more_things)) }
            itemsIndexed(yours) { i, content -> GroupRow(i, yours.size, inset = 56.dp) { content() } }
        }
        item { SectionTitle(stringResource(Res.string.more_settings)) }
        val updater = platform.updater
        val settingsRows = if (updater != null) 3 else 2
        item { GroupRow(0, settingsRows) { AccentRow(accent) } }
        item {
            GroupRow(1, settingsRows, inset = 16.dp) {
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.more_sync_account)) },
                    supportingContent = if (account != null) { { Text(account) } } else null,
                    trailingContent = { Icon(AlloIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline) },
                    colors = onCard(),
                    modifier = Modifier.clickable { nav.go(Screen.Sync) },
                )
            }
        }
        if (updater != null) item { GroupRow(2, settingsRows, inset = 16.dp) { UpdateRow(updater) } }
        // Which build this is, last and quiet: it is what somebody reporting a
        // problem is asked for, and nothing anybody does every day (#332).
        item {
            val name = stringResource(Res.string.app_title)
            Text(
                platform.appVersion?.let { "$name $it" } ?: name,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        }
    }
}

@Composable
private fun RowIcon(icon: ImageVector) = Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)

/** A list of its own that is not a tab. */
@Composable
private fun RowScope.Tile(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(22.dp)).background(Allo.card).clickable(onClick = onClick).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Icon(icon, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.titleSmall)
    }
}

/**
 * Every pet on the phone, with their people (Monica keeps pets too).
 *
 * Across books (#136). This is the only screen that lists pets, and a pet is
 * not something an address book has: it belongs to a person, which is why
 * [Kind.PET] is not `bookScoped` like the diary. Read from the open book, the
 * phone had two pets and this screen never showed more than one - and said
 * `No pets` with the hint about adding them from a person's card, to somebody
 * who had already done exactly that.
 *
 * The names widen with the rows, because a pet listed with nobody beside it is
 * the same bug one line further down.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetsScreen(ocrm: Ocrm, nav: Navigator, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    val data = load(ocrm, book, initial = null) {
        val contacts = ocrm.contactListEverywhere()
        ocrm.itemsOfKindEverywhere(Kind.PET).sortedBy { it.data.string("name")?.lowercase() } to contacts.associateBy { it.uid }
    } ?: return
    val (pets, people) = data
    var editing by remember { mutableStateOf<Item?>(null) }
    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(Res.string.pets_title)) }, navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } })
        if (pets.isEmpty()) EmptyState(stringResource(Res.string.pets_empty), stringResource(Res.string.pets_empty_hint))
        LazyColumn {
            items(pets, key = { it.localId }) { p ->
                val owner = people[p.contact]
                val died = p.data.obj("died") != null
                ListItem(
                    headlineContent = { Text(p.data.string("name").orEmpty() + if (died) " †" else "") },
                    supportingContent = { Text(listOfNotNull(speciesLabel(p.data.string("species")), p.data.string("breed")?.ifBlank { null }, owner?.name).joinToString(" · ")) },
                    leadingContent = { Avatar(p.data.string("name").orEmpty(), "pet" + p.localId, 40.dp, photo = false) },
                    modifier = Modifier.clickable { editing = p },
                )
            }
        }
    }
    editing?.let { p ->
        ItemForm(Kind.PET, p, ocrm.today(), onDismiss = { editing = null }, onDelete = { ocrm.remove(p.localId); editing = null }) {
            ocrm.edit(p.localId, it); editing = null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(ocrm: Ocrm, nav: Navigator, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    // Across books, like the number on the home screen that opens this: a task
    // is something to do, and which address book the person it hangs off
    // happens to live in is not part of the question (#127, #186).
    val data = load(ocrm, book, initial = null) {
        Feed.openTasks(ocrm.itemsOfKindEverywhere(Kind.TASK)) to
            ocrm.contactListEverywhere().associateBy { it.uid }
    } ?: return
    val (tasks, people) = data
    val today = ocrm.today()
    val now = ocrm.nowSeconds()
    var editing by remember { mutableStateOf<Item?>(null) }
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(Res.string.tasks_title)) },
            navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
        )
        if (tasks.isEmpty()) EmptyState(stringResource(Res.string.tasks_empty), stringResource(Res.string.tasks_empty_hint))
        LazyColumn {
            items(tasks, key = { it.localId }) { t ->
                // The row the sheet draws, not a second one. The hand-written
                // row this replaces put a tick in front of every task that
                // was decoration - the thing anybody reaches for first on a
                // to-do list - while the sheet has had a working checkbox all
                // along, one tap, on a row that looked the same (#188).
                ItemRow(
                    t, now, today,
                    onClick = { editing = t },
                    onToggle = { done -> ocrm.edit(t.localId, jsonObj("completed" to done)) },
                    // Whose it is: this list crosses books, so the person is
                    // not implied by the screen the way it is on a sheet.
                    extra = listOfNotNull(
                        if (t.data.long("due_at") == null) stringResource(Res.string.tasks_no_due) else null,
                        t.contact?.let { people[it]?.name },
                    ).joinToString(" · ").ifBlank { null },
                )
            }
        }
    }
    editing?.let { t ->
        ItemForm(Kind.TASK, t, today, onDismiss = { editing = null }, onDelete = { ocrm.remove(t.localId); editing = null }) {
            ocrm.edit(t.localId, it); editing = null
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, notify: (String) -> Unit, modifier: Modifier) {
    val sync by ocrm.sync.collectAsState()
    val connection by ocrm.connection.collectAsState()
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var moveConfirm by remember { mutableStateOf(false) }
    var skipped by remember { mutableStateOf<Int?>(null) }
    var lock by remember { mutableStateOf(platform.lockEnabled) }
    var hideScreen by remember { mutableStateOf(platform.hideScreen) }
    var notify by remember { mutableStateOf(platform.notifyEnabled) }
    var calls by remember { mutableStateOf(platform.callsEnabled) }
    var hour by remember { mutableStateOf(platform.notifyHour) }
    var pickingHour by remember { mutableStateOf(false) }
    var mirror by remember { mutableStateOf(platform.mirrorContacts) }
    // What the system allows, asked again whenever it may have changed (#178).
    // Granting a permission does not touch anything this screen holds, so the
    // notices below would otherwise go on saying the system is refusing until
    // somebody left the screen and came back - including right after they
    // granted it from the notice's own button.
    val answered = platform.permissionEpoch
    val callsAllowed = remember(answered, calls) { platform.callsAllowed }
    val mirrorAllowed = remember(answered, mirror) { platform.mirrorAllowed }
    val notifyAllowed = remember(answered, notify) { platform.notifyAllowed }
    var weekday by remember { mutableStateOf(platform.digestWeekday) }
    var pickingDay by remember { mutableStateOf(false) }
    val now = ocrm.nowSeconds()
    val version by ocrm.version.collectAsState()
    // Recomputed whenever anything is written, so the offer to move disappears
    // the moment there is nothing left to move.
    val local = remember(version) { ocrm.localCounts() }
    // Likewise recomputed on every write, so dealing with the last refused row
    // takes the line away.
    val refused = remember(version) { ocrm.rejectedRows() }

    // And the cards whose edit lost, read the same way and for the same reason.
    val conflicted = remember(version) { ocrm.conflictedCards() }

    // Which book the move would act on: the one open on this phone, and where
    // its rows live. Recomputed on every write so the offer follows a sync.
    val openBook by ocrm.book.collectAsState()
    val bookTransport = remember(openBook, version) { ocrm.transportOf(openBook) }

    val syncOfflineMsg = stringResource(Res.string.sync_offline)
    val syncFailedMsg = stringResource(Res.string.sync_failed)
    val syncDoneMsg = stringResource(Res.string.sync_done)
    val moveDoneMsg = stringResource(Res.string.move_transport_done)
    val moveRefusal = transportMoveRefusal()

    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text(stringResource(Res.string.sync_title)) }, navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } })
        // Scrolling, because how tall this gets depends on what is going on:
        // the offer to move the phone's own book in, the refused rows notice,
        // whether notifications are blocked, whether the device can lock. On a
        // phone it already overflowed, and what fell off the bottom was the
        // only way to sign out of an account (#156).
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // With no account there is nothing to say about syncing, and a
            // "Sync now" button would be a button that does nothing: `syncNow`
            // returns immediately without a connection.
            if (connection != null) {
                val syncError = sync.error
                val state = when {
                    sync.running -> stringResource(Res.string.sync_syncing)
                    syncError == "unauthorized" -> stringResource(Res.string.sync_unauthorized)
                    // Named, not "that address book": with more than one paired
                    // there was nothing to tell somebody which one to go and
                    // look at (#262).
                    syncError == "missing-book" ->
                        stringResource(Res.string.sync_missing_book, sync.missingBooks.joinToString(", "))
                    // Also named, and said instead of "Offline", which was what
                    // a book answering without listing anything used to read as
                    // - in a run where the server had just taken a card (#266).
                    syncError == "doubted-book" ->
                        stringResource(Res.string.sync_doubted_book, sync.doubtedBooks.joinToString(", "))
                    // The same about a book's notes and tasks rather than its
                    // cards, and said for the same reason: this one used to
                    // read as "Offline" too, in runs that had just put a note
                    // up and been answered 201 (#268).
                    syncError == "unfinished-book" ->
                        stringResource(Res.string.sync_unfinished_book, sync.unfinishedBooks.joinToString(", "))
                    syncError == "unreadable" -> stringResource(Res.string.sync_unreadable)
                    syncError != null -> stringResource(Res.string.sync_error, syncError)
                    sync.offline -> stringResource(Res.string.sync_offline_full)
                    // The same question Home asks, and it used to be missing
                    // the first rung here: "Up to date · last sync today" sat
                    // directly above this screen's own "1 change pending to
                    // send", about the same moment (#312). The count below
                    // says how many, so this says only that the last sync is
                    // not the whole story.
                    else -> when (syncRest(sync.pending, sync.lastSyncAt)) {
                        SyncRest.PENDING -> stringResource(Res.string.sync_last_sync, ago(sync.lastSyncAt!!, now))
                        SyncRest.PENDING_UNSYNCED -> stringResource(Res.string.sync_never)
                        SyncRest.UP_TO_DATE -> stringResource(Res.string.sync_up_to_date, ago(sync.lastSyncAt!!, now))
                        SyncRest.NEVER -> stringResource(Res.string.sync_never)
                    }
                }
                Text(state, style = MaterialTheme.typography.bodyLarge)
                Text(pluralStringResource(Res.plurals.changes_pending_send, sync.pending.toInt(), sync.pending.toInt()), color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Counted from the database and not from `sync.conflicts`,
                // which is what the last run happened to see: one more sync
                // with nothing new in it said there were none, while the edit
                // was still sitting in the column. The same bug #138 had about
                // refusals, and the same fix - and now it leads somewhere,
                // because a conflict on a card in a book that is not the open
                // one appeared in no list at all (#272).
                if (conflicted.isNotEmpty()) {
                    Text(
                        pluralStringResource(Res.plurals.contacts_conflict, conflicted.size, conflicted.size),
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.clickable { nav.go(Screen.Conflicts) },
                    )
                }
                // Read from the database rather than from the last run's
                // report, which was the bug: the report is in memory and the
                // next sync starts it at zero, so a refusal that happened
                // while nobody was looking left nothing behind (#138). The
                // rows themselves stay now, so this counts them.
                if (refused.isNotEmpty()) {
                    Text(
                        pluralStringResource(Res.plurals.changes_rejected, refused.size, refused.size),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.clickable { nav.go(Screen.Refused) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(enabled = !sync.running, onClick = {
                        scope.launch {
                            val r = ocrm.syncNow()
                            // Pressed with no network, the line under this
                            // button promises the change goes out when there
                            // is one. Nothing was making that true (#310).
                            if (askTheSystemForNetwork(r.offline, r.error)) platform.syncWhenOnline()
                            notify(if (r.offline) syncOfflineMsg else if (r.error != null) syncFailedMsg else syncDoneMsg)
                        }
                    }) {
                        if (sync.running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(Res.string.sync_now))
                    }
                }
                HorizontalDivider()
            }
            connection?.let { c ->
                ListItem(overlineContent = { Text(stringResource(Res.string.sync_server)) }, headlineContent = { Text(c.server) })
                ListItem(overlineContent = { Text(stringResource(Res.string.sync_user)) }, headlineContent = { Text(c.user) })
                c.expires?.let { ListItem(overlineContent = { Text(stringResource(Res.string.sync_token_expires)) }, headlineContent = { Text(it.substringBefore('T')) }) }
                // Where the rows are kept, which a server decides rather than
                // the user. Shown because it explains what somebody would
                // otherwise have to guess at - why a folder appeared in their
                // files, or why the app on another device and this one agree
                // about contacts but not yet about everything else - and
                // because it is the thing to say first when something is wrong.
                sync.transport?.let { t ->
                    ListItem(
                        overlineContent = { Text(stringResource(Res.string.sync_storage)) },
                        headlineContent = {
                            Text(
                                stringResource(
                                    if (t == Transport.MODULE) Res.string.sync_storage_module else Res.string.sync_storage_files,
                                ),
                            )
                        },
                        supportingContent = {
                            Text(
                                stringResource(
                                    if (t == Transport.MODULE) Res.string.sync_storage_module_hint else Res.string.sync_storage_files_hint,
                                ),
                            )
                        },
                    )
                }
                // The same choice offered as something to change, only while
                // there is an account and a transport to move away from. What
                // the move actually does is asked again in the dialog, so the
                // button says where to rather than the whole story (#89).
                bookTransport?.let { t ->
                    ListItem(
                        overlineContent = { Text(stringResource(Res.string.move_transport_title)) },
                        headlineContent = {
                            Text(
                                stringResource(
                                    if (t == Transport.MODULE) Res.string.move_transport_to_files else Res.string.move_transport_to_module,
                                ),
                            )
                        },
                        supportingContent = { Text(stringResource(Res.string.move_transport_note)) },
                        trailingContent = {
                            TextButton(enabled = !sync.running, onClick = { moveConfirm = true }) {
                                Text(stringResource(Res.string.move_transport_action))
                            }
                        },
                    )
                }
                // Only worth offering while there is something to offer, and
                // only with an account to offer it to.
                if (local.first > 0 || local.second > 0) {
                    ListItem(
                        overlineContent = { Text(stringResource(Res.string.local_move_title)) },
                        headlineContent = {
                            // Two counts, two plurals, composed into the
                            // sentence: this read "1 contacts, 1 entries" to
                            // anybody who had used the app without an account
                            // and written one of each, which is what somebody
                            // has the first time (#244).
                            Text(
                                stringResource(
                                    Res.string.local_move_counts,
                                    pluralStringResource(Res.plurals.local_move_contacts, local.first.toInt(), local.first),
                                    pluralStringResource(Res.plurals.local_move_entries, local.second.toInt(), local.second),
                                ),
                            )
                        },
                        supportingContent = { Text(stringResource(Res.string.local_move_note)) },
                        trailingContent = {
                            TextButton(onClick = { moving = true }) { Text(stringResource(Res.string.local_move_action)) }
                        },
                    )
                }
            }
            if (connection == null) {
                ListItem(
                    overlineContent = { Text(stringResource(Res.string.sync_no_account)) },
                    headlineContent = { Text(stringResource(Res.string.sync_no_account_hint)) },
                )
                Button(onClick = { nav.go(Screen.Connect()) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.sync_connect_account))
                }
            }
            // Who is ringing: a phone setting too, and the one feature here
            // that is about the phone being a phone.
            if (platform.canWatchCalls) {
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.calls_setting)) },
                    supportingContent = { Text(stringResource(Res.string.calls_setting_hint)) },
                    trailingContent = {
                        Switch(checked = calls, onCheckedChange = {
                            calls = it
                            platform.callsEnabled = it
                            if (it && !platform.callsAllowed) platform.askCalls()
                        })
                    },
                )
                // The same thing said about notifications below, for the same
                // reason: a switch that is on while the system refuses is how
                // somebody decides the app is broken. Measured on a device -
                // the permission revoked in the settings, the switch still
                // reading on, and nothing anywhere saying why (#176).
                if (calls && !callsAllowed) {
                    ListItem(
                        headlineContent = { Text(stringResource(Res.string.calls_blocked)) },
                        trailingContent = {
                            TextButton(onClick = { platform.askCalls() }) { Text(stringResource(Res.string.calls_allow)) }
                        },
                    )
                }
            }
            // The one setting that changes what other apps on the phone see,
            // which is why it is worded as what it does rather than as a
            // feature name, and why it is off until asked for.
            if (platform.canMirrorContacts) {
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.mirror_setting)) },
                    supportingContent = { Text(stringResource(Res.string.mirror_setting_hint)) },
                    trailingContent = {
                        Switch(checked = mirror, onCheckedChange = {
                            mirror = it
                            platform.mirrorContacts = it
                        })
                    },
                )
                // Worse here than anywhere else, because the hint above
                // promises something other apps on the phone are meant to
                // show: measured with the permission revoked, the sync adapter
                // met a SecurityException, somebody added after that never
                // reached the dialer, and this screen went on saying the
                // mirror was on (#176).
                if (mirror && !mirrorAllowed) {
                    ListItem(
                        headlineContent = { Text(stringResource(Res.string.mirror_blocked)) },
                        trailingContent = {
                            TextButton(onClick = { platform.askMirror() }) { Text(stringResource(Res.string.mirror_allow)) }
                        },
                    )
                }
            }
            // Reminders are a phone setting, not an account one: they are
            // worked out from local rows and are just as useful with no server.
            if (platform.canNotify) {
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.notify_setting)) },
                    supportingContent = { Text(stringResource(Res.string.notify_setting_hint)) },
                    trailingContent = {
                        Switch(checked = notify, onCheckedChange = {
                            notify = it
                            platform.notifyEnabled = it
                            // Asking here rather than on the first run only: the
                            // person has just said they want this, which is the
                            // one moment the system dialog makes sense.
                            if (it && !platform.notifyAllowed) platform.askNotify()
                        })
                    },
                )
                if (notify) {
                    ListItem(
                        headlineContent = { Text(stringResource(Res.string.notify_hour)) },
                        trailingContent = {
                            TextButton(onClick = { pickingHour = true }) {
                                Text(hour.toString().padStart(2, '0') + ":00")
                            }
                        },
                    )
                    ListItem(
                        headlineContent = { Text(stringResource(Res.string.notify_digest_day)) },
                        supportingContent = { Text(stringResource(Res.string.notify_digest_hint)) },
                        trailingContent = {
                            TextButton(onClick = { pickingDay = true }) { Text(weekdayName(weekday)) }
                        },
                    )
                    // Said plainly, because the switch above being on while the
                    // system is silencing the app is exactly the situation where
                    // somebody concludes the app is broken.
                    if (!notifyAllowed) {
                        ListItem(
                            headlineContent = { Text(stringResource(Res.string.notify_blocked)) },
                            trailingContent = {
                                TextButton(onClick = { platform.askNotify() }) { Text(stringResource(Res.string.notify_allow)) }
                            },
                        )
                    }
                }
            }
            if (platform.canLock) {
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.sync_lock)) },
                    supportingContent = { Text(stringResource(Res.string.sync_lock_hint)) },
                    trailingContent = { Switch(checked = lock, onCheckedChange = { lock = it; platform.lockEnabled = it }) },
                )
            }
            // Next to the lock, because it closes the gap the lock leaves: the
            // app asks to be unlocked, and the recents screen still shows the
            // last thing it had open (#340). Not behind `canLock`, which is
            // about the phone having a screen lock, not about this.
            if (platform.canHideScreen) {
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.sync_hide_screen)) },
                    supportingContent = { Text(stringResource(Res.string.sync_hide_screen_hint)) },
                    trailingContent = { Switch(checked = hideScreen, onCheckedChange = { hideScreen = it; platform.hideScreen = it }) },
                )
            }
            if (connection != null) {
                HorizontalDivider()
                OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.sync_disconnect_action), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (confirm) {
        val losing = remember(version, confirm) { ocrm.unsentLostOnDisconnect().toInt() }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(Res.string.disconnect_confirm_title)) },
            text = {
                Text(
                    listOf(
                        stringResource(Res.string.disconnect_confirm_body),
                        // What will actually be lost, which since #168 is less
                        // than the queue: a row the server never accepted is
                        // kept rather than deleted, so counting the queue here
                        // would promise to lose something that stays.
                        losing.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.disconnect_unsent, it, it) },
                        stringResource(Res.string.disconnect_confirm_revoke),
                    ).filterNotNull().joinToString(" "),
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; ocrm.disconnect() }) { Text(stringResource(Res.string.action_disconnect), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    if (pickingDay) {
        AlertDialog(
            onDismissRequest = { pickingDay = false },
            title = { Text(stringResource(Res.string.notify_digest_day)) },
            text = {
                Column {
                    for (d in 1..7) {
                        ListItem(
                            headlineContent = { Text(weekdayName(d)) },
                            modifier = Modifier.clickable {
                                weekday = d
                                platform.digestWeekday = d
                                pickingDay = false
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickingDay = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    if (pickingHour) {
        // A plain list of hours rather than a clock dial: the choice is which
        // hour, minutes would be false precision for a job the system is
        // allowed to delay anyway.
        AlertDialog(
            onDismissRequest = { pickingHour = false },
            title = { Text(stringResource(Res.string.notify_hour)) },
            text = {
                LazyColumn {
                    items(24) { h ->
                        ListItem(
                            headlineContent = { Text(h.toString().padStart(2, '0') + ":00") },
                            trailingContent = { if (h == hour) Text("✓", color = MaterialTheme.colorScheme.primary) },
                            modifier = Modifier.clickable {
                                hour = h
                                platform.notifyHour = h
                                pickingHour = false
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickingHour = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    if (moving) {
        val movedMsg = stringResource(Res.string.local_move_done)
        // Which book, asked only because an account can have several and the
        // app has no business guessing which one somebody's own notes belong
        // in. With one book there is still a tap, but it is a tap that shows
        // where things are about to go.
        AlertDialog(
            onDismissRequest = { moving = false },
            title = { Text(stringResource(Res.string.local_move_pick)) },
            text = {
                Column {
                    for (b in ocrm.books().filter { !club.cloudless.allo.core.LocalBook.isLocal(it) }) {
                        ListItem(
                            headlineContent = { Text(bookName(b)) },
                            modifier = Modifier.clickable {
                                moving = false
                                val r = ocrm.adoptLocal(b)
                                notify(movedMsg)
                                if (r.skipped > 0) skipped = r.skipped.toInt()
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moving = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    if (moveConfirm && bookTransport != null) {
        AlertDialog(
            onDismissRequest = { moveConfirm = false },
            title = { Text(stringResource(Res.string.move_transport_confirm_title)) },
            text = { Text(stringResource(Res.string.move_transport_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    moveConfirm = false
                    scope.launch {
                        when (val r = ocrm.moveTransport(openBook)) {
                            is TransportMove.Result.Moved -> {
                                notify(moveDoneMsg)
                                // The move is not a sync; this is the sync that
                                // reads the new place and sets "last synced" again.
                                ocrm.syncNow()
                            }
                            is TransportMove.Result.Refused -> notify(moveRefusal(r.reason))
                        }
                    }
                }) { Text(stringResource(Res.string.move_transport_action)) }
            },
            dismissButton = { TextButton(onClick = { moveConfirm = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    // Said in its own dialog rather than in the snackbar, because "two contacts
    // did not move and here is why" is not a sentence anybody reads in two
    // seconds at the bottom of a screen.
    skipped?.let { n ->
        AlertDialog(
            onDismissRequest = { skipped = null },
            title = { Text(stringResource(Res.string.local_move_title)) },
            text = { Text(pluralStringResource(Res.plurals.local_move_skipped, n, n)) },
            confirmButton = { TextButton(onClick = { skipped = null }) { Text(stringResource(Res.string.action_ok)) } },
        )
    }
}

/**
 * Why a move was refused, in words, as a function the button's coroutine can
 * call. The strings are resolved here, during composition, so the launch
 * lambda - which is not a composable - can just pick one.
 */
@Composable
private fun transportMoveRefusal(): (TransportMove.Reason) -> String {
    val pending = stringResource(Res.string.move_transport_refused_pending)
    val conflicts = stringResource(Res.string.move_transport_refused_conflicts)
    val syncRunning = stringResource(Res.string.move_transport_refused_sync_running)
    val offline = stringResource(Res.string.move_transport_refused_offline)
    val unknown = stringResource(Res.string.move_transport_refused_unknown_rows)
    val unavailable = stringResource(Res.string.move_transport_refused_destination_unavailable)
    val notEmpty = stringResource(Res.string.move_transport_refused_destination_not_empty)
    val writeFailed = stringResource(Res.string.move_transport_refused_write_failed)
    val cleanupFailed = stringResource(Res.string.move_transport_refused_cleanup_failed)
    return { reason ->
        when (reason) {
            TransportMove.Reason.PENDING -> pending
            TransportMove.Reason.CONFLICTS -> conflicts
            TransportMove.Reason.SYNC_RUNNING -> syncRunning
            TransportMove.Reason.OFFLINE -> offline
            TransportMove.Reason.UNKNOWN_ROWS -> unknown
            TransportMove.Reason.DESTINATION_UNAVAILABLE -> unavailable
            TransportMove.Reason.DESTINATION_NOT_EMPTY -> notEmpty
            TransportMove.Reason.WRITE_FAILED -> writeFailed
            TransportMove.Reason.CLEANUP_FAILED -> cleanupFailed
        }
    }
}

/** The name of a colour, for anybody who cannot tell them apart by looking. */
@Composable
private fun accentLabel(a: Palette.Accent): String = stringResource(
    when (a) {
        Palette.Accent.VIOLET -> Res.string.colour_violet
        Palette.Accent.BLUE -> Res.string.colour_blue
        Palette.Accent.GREEN -> Res.string.colour_green
        Palette.Accent.AMBER -> Res.string.colour_amber
    },
)

/**
 * The colour of the app, as the colours themselves rather than as a list of
 * their names. A swatch is its own label, and the one in use wears a ring:
 * a tick inside the circle would have to be readable on four backgrounds.
 *
 * Still named, in the content description, because somebody using a screen
 * reader is choosing a colour for the people who can see their phone.
 */
@Composable
private fun AccentRow(accent: AccentChoice) {
    // The swatch shows the tone of the scheme in force, not always the light
    // one: at night the app is painted in the lighter tone, and a row of
    // daytime colours on a black screen would be promising the wrong thing.
    val dark = isSystemInDarkTheme()
    ListItem(
        headlineContent = { Text(stringResource(Res.string.more_colour)) },
        supportingContent = { Text(accentLabel(accent.current)) },
        colors = onCard(),
        trailingContent = {
            Row {
                for (a in Palette.Accent.entries) {
                    val chosen = a == accent.current
                    val label = accentLabel(a)
                    Box(
                        Modifier
                            // The size of a finger, with the colour drawn
                            // smaller inside it.
                            .size(44.dp)
                            .clip(CircleShape)
                            .selectable(selected = chosen, role = Role.RadioButton) { accent.choose(a) }
                            .semantics { contentDescription = label }
                            .padding(6.dp)
                            .border(2.dp, if (chosen) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                            .padding(5.dp)
                            .clip(CircleShape)
                            .background(Color(a.swatch(dark))),
                    )
                }
            }
        },
    )
}

/** What a swatch shows: the colour the app would actually be painted in. */
private fun Palette.Accent.swatch(dark: Boolean): Long =
    if (dark) Palette.dark(this).primary else Palette.light(this).primary

/**
 * The one tap that gets everything out.
 *
 * Built where it is pressed rather than ahead of time: the whole book is read
 * and written in one go, which on an address book of any ordinary size is
 * quick, and which means the file is what the app held at that moment rather
 * than what it held when the screen opened.
 */
@Composable
private fun ExportRow(ocrm: Ocrm, platform: PlatformActions, notify: (String) -> Unit) {
    // Resolved while there is a composition to resolve them in, not inside the
    // click: by then this is a callback on a background thread.
    val words = exportWords()
    val done = stringResource(Res.string.export_done)
    val failed = stringResource(Res.string.export_failed)
    ListItem(
        headlineContent = { Text(stringResource(Res.string.more_export)) },
        supportingContent = { Text(stringResource(Res.string.more_export_hint)) },
        leadingContent = { RowIcon(AlloIcons.Note) },
        colors = onCard(),
        modifier = Modifier.clickable {
            val (people, items) = ocrm.everything()
            val today = ocrm.today()
            // Said honestly either way: somebody who backs out of the picker
            // must not be told their data is safely exported.
            platform.saveText(Export.fileName(today), Export.markdown(people, items, today, words, ocrm.zone), "text/markdown") { written ->
                notify(if (written) done else failed)
            }
        },
    )
}

/**
 * The copy that can be put back, next to the one that can be read.
 *
 * Two rows rather than one file doing both jobs: the Markdown export is for a
 * person to read in ten years, this is for the app to restore onto a new
 * phone, and a format that tried to be both would be bad at both.
 */
@Composable
private fun BackupRow(ocrm: Ocrm, platform: PlatformActions, accent: AccentChoice, notify: (String) -> Unit) {
    val done = stringResource(Res.string.backup_done)
    val failed = stringResource(Res.string.export_failed)
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(stringResource(Res.string.more_backup)) },
        supportingContent = { Text(stringResource(Res.string.more_backup_hint)) },
        leadingContent = { RowIcon(AlloIcons.Upload) },
        colors = onCard(),
        modifier = Modifier.clickable(enabled = !working) { asking = true },
    )
    if (asking) {
        BackupDialog(
            working = working,
            onDismiss = { asking = false },
            onSave = { passphrase ->
                working = true
                scope.launch {
                    // Off the main thread: the rounds that make a passphrase
                    // slow to guess are about a second on a phone (#339).
                    val (name, text) = withContext(Dispatchers.Default) {
                        val plain = Backup.write(ocrm.backup(platform.switches(accent)))
                        if (passphrase == null) Backup.fileName(ocrm.today()) to plain
                        else SealedBackup.fileName(ocrm.today()) to SealedBackup.seal(plain, passphrase, sealingPrimitives())
                    }
                    working = false
                    asking = false
                    platform.saveText(name, text, "application/json") { written ->
                        notify(if (written) done else failed)
                    }
                }
            },
        )
    }
}

/**
 * Asked before every backup, with the passphrase off: a plain file stays the
 * default, because a forgotten passphrase is a lost backup and that has to be
 * chosen rather than met (#339). Typed twice, since a typo here is found out
 * on the day the file is needed and not before.
 *
 * Answers `null` for a plain file.
 */
@Composable
private fun BackupDialog(working: Boolean, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    var locked by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val short = locked && passphrase.isNotEmpty() && !SealedBackup.acceptable(passphrase)
    val mismatch = locked && repeat.isNotEmpty() && repeat != passphrase
    val ready = !locked || (SealedBackup.acceptable(passphrase) && repeat == passphrase)
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(stringResource(Res.string.more_backup)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ListItem(
                    headlineContent = { Text(stringResource(Res.string.backup_lock)) },
                    supportingContent = { Text(stringResource(Res.string.backup_lock_hint)) },
                    trailingContent = { Switch(checked = locked, onCheckedChange = { locked = it }, enabled = !working) },
                )
                if (locked) {
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = { Text(stringResource(Res.string.backup_passphrase)) },
                        singleLine = true,
                        enabled = !working,
                        isError = short,
                        supportingText = { if (short) Text(pluralStringResource(Res.plurals.backup_passphrase_short, SealedBackup.MIN_PASSPHRASE, SealedBackup.MIN_PASSPHRASE)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = repeat,
                        onValueChange = { repeat = it },
                        label = { Text(stringResource(Res.string.backup_passphrase_repeat)) },
                        singleLine = true,
                        enabled = !working,
                        isError = mismatch,
                        supportingText = { if (mismatch) Text(stringResource(Res.string.backup_passphrase_mismatch)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (working) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            }
        },
        confirmButton = {
            TextButton(enabled = ready && !working, onClick = { onSave(if (locked) passphrase else null) }) {
                Text(stringResource(Res.string.action_save))
            }
        },
        dismissButton = { TextButton(enabled = !working, onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

/**
 * The phone's own switches, as the file carries them (#232).
 *
 * `takeIf` rather than the value on its own: a platform without the feature
 * says nothing about it, instead of saying `false`. Desktop has no mirror, and
 * a file written there must not arrive on a phone and switch its mirror off.
 */
private fun PlatformActions.switches(accent: AccentChoice) = Backup.Settings(
    accent = accent.current.name,
    notify = notifyEnabled.takeIf { canNotify },
    notifyHour = notifyHour,
    digestWeekday = digestWeekday,
    calls = callsEnabled.takeIf { canWatchCalls },
    mirror = mirrorContacts.takeIf { canMirrorContacts },
    lock = lockEnabled.takeIf { canLock },
    hideScreen = hideScreen.takeIf { canHideScreen },
)

/**
 * Puts back what this phone can be set to, and answers with what it could not.
 *
 * [Backup.restorable] decides, so the rule is in one place and under test:
 * switching off is always honoured, switching on only where this phone says it
 * is allowed. A switch written `true` with no permission behind it is a switch
 * that says ON and does nothing (#176, #224), and a restore is the worst
 * moment to make one - nobody is looking at that screen, they are looking at
 * the counts.
 */
private fun PlatformActions.put(s: Backup.Settings, accent: AccentChoice): List<Backup.Held> {
    val (apply, held) = Backup.restorable(
        s,
        Backup.Allowed(
            notify = canNotify && notifyAllowed,
            calls = canWatchCalls && callsAllowed,
            mirror = canMirrorContacts && mirrorAllowed,
            lock = canLock,
        ),
    )
    apply.accent?.let { accent.choose(Palette.Accent.of(it)) }
    apply.notifyHour?.let { notifyHour = it }
    apply.digestWeekday?.let { digestWeekday = it }
    apply.notify?.let { notifyEnabled = it }
    apply.calls?.let { callsEnabled = it }
    apply.mirror?.let { mirrorContacts = it }
    apply.lock?.let { lockEnabled = it }
    // Nothing can refuse it, so there is nothing to hold; only a platform
    // without the flag leaves it alone.
    if (canHideScreen) apply.hideScreen?.let { hideScreen = it }
    return held
}

/**
 * Putting a backup back.
 *
 * Asked about first, because this is the one row on the screen somebody taps
 * while already panicking, and because what it does needs saying in advance:
 * it adds and it skips, and it never deletes. Afterwards it reports counts -
 * a restore that says "done" and nothing else is a restore nobody can check.
 */
@Composable
private fun RestoreRow(ocrm: Ocrm, platform: PlatformActions, accent: AccentChoice, notify: (String) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Backup.Plan?>(null) }
    var held by remember { mutableStateOf<List<Backup.Held>>(emptyList()) }
    // Named with the same words as the switches themselves, which is the whole
    // point of saying it: somebody has to be able to find them.
    val heldNames = held.map { h ->
        stringResource(
            when (h) {
                Backup.Held.NOTIFY -> Res.string.notify_setting
                Backup.Held.CALLS -> Res.string.calls_setting
                Backup.Held.MIRROR -> Res.string.mirror_setting
                Backup.Held.LOCK -> Res.string.sync_lock
            },
        )
    }
    val notBackup = stringResource(Res.string.restore_not_a_backup)
    val cancelled = stringResource(Res.string.restore_nothing_chosen)
    val scope = rememberCoroutineScope()
    /** A locked file waiting for its passphrase. */
    var sealed by remember { mutableStateOf<String?>(null) }
    var wrong by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf(false) }
    fun restore(text: String) {
        val content = Backup.read(text)
        // Told apart on purpose: "you picked the wrong file" and "nothing
        // happened" are different things to have just done.
        if (content == null) {
            notify(notBackup)
        } else {
            result = ocrm.restore(content)
            held = platform.put(content.settings, accent)
        }
    }
    ListItem(
        headlineContent = { Text(stringResource(Res.string.more_restore)) },
        supportingContent = { Text(stringResource(Res.string.more_restore_hint)) },
        leadingContent = { RowIcon(AlloIcons.Book) },
        colors = onCard(),
        modifier = Modifier.clickable { asking = true },
    )
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(Res.string.restore_confirm_title)) },
            text = { Text(stringResource(Res.string.restore_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    platform.readTextFile("application/json") { text ->
                        when {
                            text == null -> notify(cancelled)
                            // Asked for before anything else is read: a
                            // locked file is a backup, it just is not one
                            // yet (#339).
                            SealedBackup.isSealed(text) -> sealed = text
                            else -> restore(text)
                        }
                    }
                }) { Text(stringResource(Res.string.action_restore)) }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    sealed?.let { text ->
        var passphrase by remember(text) { mutableStateOf("") }
        val close = { sealed = null; wrong = false }
        AlertDialog(
            onDismissRequest = { if (!opening) close() },
            title = { Text(stringResource(Res.string.restore_locked_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(Res.string.restore_locked_body))
                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it; wrong = false },
                        label = { Text(stringResource(Res.string.backup_passphrase)) },
                        singleLine = true,
                        enabled = !opening,
                        isError = wrong,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // Said in the dialog, which stays open for another try,
                    // and saying that nothing was touched: the file is
                    // somebody's only copy and the phone is what they have.
                    if (wrong) Text(stringResource(Res.string.restore_locked_wrong), color = MaterialTheme.colorScheme.error)
                    if (opening) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                }
            },
            confirmButton = {
                TextButton(enabled = passphrase.isNotEmpty() && !opening, onClick = {
                    opening = true
                    scope.launch {
                        val opened = withContext(Dispatchers.Default) { SealedBackup.open(text, passphrase, sealingPrimitives()) }
                        opening = false
                        when (opened) {
                            is SealedBackup.Opened.Text -> { close(); restore(opened.text) }
                            SealedBackup.Opened.WrongPassphrase -> wrong = true
                            SealedBackup.Opened.Unreadable -> { close(); notify(notBackup) }
                        }
                    }
                }) { Text(stringResource(Res.string.action_restore_open)) }
            },
            dismissButton = { TextButton(enabled = !opening, onClick = close) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
    result?.let { plan ->
        AlertDialog(
            onDismissRequest = { result = null },
            title = { Text(stringResource(Res.string.restore_done_title)) },
            text = {
                Text(
                    listOfNotNull(
                        // Added is the rows that were not here. A row the file
                        // had in a newer version is written over one that was
                        // here, so it is said rather than counted in with the
                        // rest (#296, and the same confusion #288 was).
                        //
                        // The dialog before this used to promise the opposite -
                        // *anything already here is kept as it is* - and #296
                        // reported the overwrite without going back for the
                        // sentence that denied it. Measured on a device: a row
                        // saying `LO QUE VEO EN PANTALLA` replaced by the
                        // file's version, under a confirmation read a second
                        // earlier saying nothing already here changes (#302).
                        // Both sentences now say which one wins.
                        (plan.items.size - plan.itemsOverwritten).let { added ->
                            stringResource(
                                Res.string.restore_done_added,
                                pluralStringResource(Res.plurals.restore_added_people, plan.people, plan.people),
                                pluralStringResource(Res.plurals.restore_added_entries, added, added),
                            )
                        },
                        plan.itemsOverwritten.takeIf { it > 0 }
                            ?.let { pluralStringResource(Res.plurals.restore_done_over, it, it) },
                        (plan.contactsKept + plan.itemsKept).let { pluralStringResource(Res.plurals.restore_done_kept, it, it) },
                        plan.orphans.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.restore_done_orphans, it, it) },
                        // Where to go and look, when it is not where the file
                        // said: a backup from another account lands in this
                        // phone's own book, and a count with no address is how
                        // somebody concludes the restore did nothing (#130).
                        plan.movedHere.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.restore_done_moved, it, it) },
                        // What the file asked for and this phone would not do
                        // unasked. A switch set to ON with no permission
                        // behind it is the bug #176 and #224 both were, so
                        // these are left off and named instead (#232).
                        heldNames.takeIf { it.isNotEmpty() }
                            ?.let { stringResource(Res.string.restore_done_held, it.joinToString(", ")) },
                    ).joinToString(" "),
                )
            },
            confirmButton = { TextButton(onClick = { result = null }) { Text(stringResource(Res.string.action_ok)) } },
        )
    }
}

/**
 * What the server refused, which is still here (#138).
 *
 * Reached from the sync screen, where the count used to be the only sign any
 * of this had happened - a count that lived in memory and was reset by the
 * next run, about rows that had already been deleted. Now the rows stay and
 * this is where somebody deals with them.
 *
 * Read from every book, with no orphan filter: a refused row needs somebody to
 * decide something, and one whose person has since gone needs it just as much.
 * Hiding it would be deleting it slowly, which is the bug this comes from.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefusedScreen(ocrm: Ocrm, nav: Navigator, notify: (String) -> Unit, modifier: Modifier) {
    val data = load(ocrm, initial = null) {
        ocrm.rejectedRows() to ocrm.contactListEverywhere().associate { it.uid to it.name }
    } ?: return
    val (rows, names) = data
    val nameOf = { uid: String -> names[uid] }
    var editing by remember { mutableStateOf<Item?>(null) }
    val deletedMsg = stringResource(Res.string.action_deleted)
    val savedMsg = stringResource(Res.string.action_saved)

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(Res.string.refused_title)) },
            navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
        )
        if (rows.isEmpty()) {
            // Reachable by leaving this open while the last one is dealt with,
            // and by nothing else: the way in only appears when there is
            // something to see.
            EmptyState(stringResource(Res.string.refused_title), stringResource(Res.string.refused_hint))
            return@Column
        }
        Text(
            stringResource(Res.string.refused_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(20.dp, 8.dp, 20.dp, 12.dp),
        )
        LazyColumn {
            items(rows, key = { it.localId }) { i ->
                ListItem(
                    overlineContent = { Text(kindLabel(i.kind), color = MaterialTheme.colorScheme.error) },
                    // Titled with what somebody wrote, not with what the
                    // server kept. This is the one list whose whole subject is
                    // wording the server turned down, and for a refused edit
                    // the row itself holds the older version, so the entry
                    // would be headed by words nobody here typed (#234).
                    headlineContent = { Text(itemTitle(i.copy(data = i.asWritten), nameOf), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    // What the server said, in words. Prose the module wrote
                    // is more use than anything this screen could guess, and a
                    // status on its own is not an explanation - but neither is
                    // the body of the response, which is what used to be
                    // printed here and arrived as a proxy's HTML (#236).
                    supportingContent = {
                        val why = i.refusalReason
                        Text(
                            if (why == null) stringResource(Res.string.refused_why_plain, i.rejectedStatus ?: 0)
                            else stringResource(Res.string.refused_why, i.rejectedStatus ?: 0, why),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier.clickable { editing = i },
                )
            }
            item { Box(Modifier.padding(48.dp)) }
        }
    }
    editing?.let { i ->
        ItemForm(
            i.kind, i, ocrm.today(),
            onDismiss = { editing = null },
            onDelete = { ocrm.remove(i.localId); editing = null; notify(deletedMsg) },
        ) {
            // Saving queues it again as a create, because that is what it is:
            // nothing of it ever reached the server. `Crm.update` does that
            // part, and clears the mark.
            ocrm.edit(i.localId, it); editing = null; notify(savedMsg)
        }
    }
}


/**
 * The cards holding an edit the server would not take (#272).
 *
 * `contact_conflict_hint` says the edit made here is saved, and it is - in
 * `contact.conflict`, which until this screen existed nothing listed. Measured
 * with a real `412`, two paired books and the conflict on a card in the book
 * that was not open:
 *
 * ```
 * justo despues         la cuenta=1  el icono de la lista=si   alcanzable=si
 * un sync mas tarde     la cuenta=0  el icono=si               alcanzable=si
 * mirando el otro libro la cuenta=0  no esta en ninguna lista  alcanzable=NO
 * ```
 *
 * So, every book, like the lists that already reach across them (#127, #192),
 * and read from the database rather than from the run's report, which is the
 * half of #138 conflicts never got.
 *
 * Nothing is decided here. Choosing a version is the card's own sheet, which
 * already does it and is the only place that can show both; this is the way of
 * finding out which card to open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConflictsScreen(ocrm: Ocrm, nav: Navigator, modifier: Modifier) {
    val rows = load(ocrm, initial = null) { ocrm.conflictedCards() } ?: return

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(Res.string.conflicts_title)) },
            navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
        )
        if (rows.isEmpty()) {
            // Reachable by leaving this open while the last one is dealt with,
            // and by nothing else: the way in only appears when there is
            // something to see.
            EmptyState(stringResource(Res.string.conflicts_title), stringResource(Res.string.conflicts_hint))
            return@Column
        }
        Text(
            stringResource(Res.string.conflicts_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(20.dp, 8.dp, 20.dp, 12.dp),
        )
        LazyColumn {
            items(rows, key = { it.href }) { c ->
                ListItem(
                    headlineContent = { Text(c.name.ifBlank { stringResource(Res.string.contact_no_name) }) },
                    // Which book, because this list crosses them and a name on
                    // its own would not say where the card is (#121).
                    supportingContent = { Text(bookName(c.book)) },
                    leadingContent = { Avatar(c.name, c.uid) },
                    trailingContent = {
                        Icon(
                            Icons.Filled.Warning,
                            stringResource(Res.string.contact_conflict_icon),
                            tint = MaterialTheme.colorScheme.tertiary,
                        )
                    },
                    // Navigation and nothing else: the sheet opens the book of
                    // whoever it is showing, for every screen that reaches it
                    // (#194).
                    modifier = Modifier.clickable { nav.go(Screen.Contact(c.href)) },
                )
            }
        }
    }
}
