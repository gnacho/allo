package club.cloudless.allo.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Rhythm
import club.cloudless.allo.core.Widget
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private data class HomeData(
    /** Every open task, dated or not: the number on the door to their list. */
    val tasks: Int,
    /** Whose birthday it is today. Above the rest, because it is the one thing
     *  here that is no use tomorrow. */
    val birthdays: List<Birthday>,
    val soon: List<Feed.Attention>,
    val quiet: List<Feed.Attention.Stale>,
    val timeline: List<Pair<Int, List<Feed.TimelineEntry>>>,
    val favorites: List<Ocrm.ContactRow>,
    val recents: List<Ocrm.ContactRow>,
    val people: Map<String, Ocrm.ContactRow>,
    /** Rows whose person this phone no longer has. Never mixed into the lists
     *  above: a row that belongs to nobody is not somebody's. */
    val orphans: List<Item>,
)

/** [age] is null when the year of birth is not written anywhere, and [gift] is
 *  an idea somebody already noted down, for the day it was noted for. */
private data class Birthday(val uid: String, val age: Int?, val gift: String?)

/** The birthday in [a], if that is what it is and today is the day. A card's
 *  and a row's are the same day to the person whose day it is. */
private fun birthdayToday(a: Feed.Attention, items: List<Item>): Birthday? {
    val (uid, born, on) = when (a) {
        is Feed.Attention.Birthday -> Triple(a.person.uid, a.person.birthday?.first, a.date)
        is Feed.Attention.Reminder ->
            if (a.item.kind == Kind.DATE && (a.item.data.string("kind") ?: "birthday") == "birthday")
                Triple(a.item.contact ?: return null, a.item.data.long("year")?.toInt(), a.date)
            else return null
        else -> return null
    }
    if ((a as Feed.Attention.Coming).days != 0L) return null
    val idea = items.firstOrNull { it.kind == Kind.GIFT && it.contact == uid && (it.data.string("status") ?: "idea") == "idea" }
    return Birthday(uid, born?.let { on.year - it }?.takeIf { it > 0 }, idea?.data?.string("name")?.takeIf { it.isNotBlank() })
}

/**
 * "Hoy": what there is to do, and who it has been a while with.
 *
 * It used to open with three counters, as a dashboard does. A count is not
 * something anybody can act on, so what is here instead is the things
 * themselves, each with the button that deals with it. The one count that is
 * left is the tasks', because a task with no date is on no other screen.
 */
@Composable
fun HomeScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, notify: (String) -> Unit, modifier: Modifier) {
    val sync by ocrm.sync.collectAsState()
    val book by ocrm.book.collectAsState()
    val data = load(ocrm, book, initial = null) {
        // Across books (#127). This screen answers "what do I have to do", and
        // so does the daily notification, which has always read every book:
        // with one book's rows, the phone announced a task due yesterday and
        // then opened onto a screen saying there was nothing to do.
        val contacts = ocrm.contactListEverywhere()
        val items = ocrm.allItemsEverywhere()
        // Theirs to build, not this screen's: a person carries the rhythm and
        // the birthday off their card, and a screen that assembled its own got
        // neither while looking exactly like a book with neither in it.
        val people = ocrm.peopleEverywhere()
        val attention = Feed.attention(items, people, ocrm.today(), ocrm.nowSeconds())
        val (birthdays, rest) = attention.partition { birthdayToday(it, items) != null }
        HomeData(
            // The same function the list behind this number uses, so the two
            // cannot disagree about what "open" means (#186).
            tasks = Feed.openTasks(items).size,
            birthdays = birthdays.mapNotNull { birthdayToday(it, items) }.distinctBy { it.uid },
            soon = rest.filter { it !is Feed.Attention.Stale },
            quiet = rest.filterIsInstance<Feed.Attention.Stale>(),
            timeline = Feed.timeline(items, ocrm.zone).map { (y, e) -> y to e.take(20) }.take(3),
            favorites = ocrm.favoritesEverywhere(),
            recents = ocrm.recentsEverywhere(),
            people = contacts.associateBy { it.uid },
            orphans = ocrm.orphansEverywhere(),
        )
    }
    if (data == null) return
    val now = ocrm.nowSeconds()
    val today = ocrm.today()
    val noDialer = stringResource(Res.string.contact_no_dialer)
    val noMessages = stringResource(Res.string.contact_no_messages)
    val doneMsg = stringResource(Res.string.action_done)
    val dial: (String) -> Unit = { if (!platform.dial(it)) notify(noDialer) }
    val message: (String) -> Unit = { if (!platform.message(it)) notify(noMessages) }
    val open: (String?) -> Unit = { uid -> data.people[uid]?.let { nav.go(Screen.Contact(it.href)) } }
    var reviewOrphans by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }

    val pendingCount = sync.pending.toInt()
    val status = when {
        sync.running -> stringResource(Res.string.sync_syncing)
        // Before the rest of them, because the rest are about an
        // app that is working. Measured with a revoked token: the
        // server refused every request and this line went on
        // saying `Synced today`, because `lastSyncAt` is left at
        // the last run that worked and nothing here looked at the
        // error (#181). Which thing is wrong is the sync screen's
        // job, and it says all four well; this is the line that
        // sends somebody there, and it is already a link.
        sync.error != null -> stringResource(Res.string.home_sync_problem)
        sync.offline -> stringResource(Res.string.home_offline_changes, pluralStringResource(Res.plurals.changes_pending, pendingCount, pendingCount))
        // The last three asked as one question, shared with the
        // sync screen, which used to answer it differently in the
        // same minute (#312).
        else -> when (syncRest(sync.pending, sync.lastSyncAt)) {
            // Both kinds of waiting read the same here: the
            // count is the point, and this line is a link to the
            // screen that explains the rest.
            SyncRest.PENDING, SyncRest.PENDING_UNSYNCED ->
                pluralStringResource(Res.plurals.changes_pending, pendingCount, pendingCount)
            SyncRest.UP_TO_DATE -> stringResource(Res.string.home_synced, ago(sync.lastSyncAt!!, now))
            SyncRest.NEVER -> ""
        }
    }
    // Worth a line of its own only when there is something to know. A sync that
    // worked is an icon; one that did not is a sentence, and both are the way
    // to the screen that explains it.
    val quietSync = !sync.running && sync.error == null && !sync.offline && syncRest(sync.pending, sync.lastSyncAt) == SyncRest.UP_TO_DATE

    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${weekdayName(weekdayOf(today))}, ${stringResource(Res.string.date_day_month, today.day, longMonth(today.month))}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(stringResource(Res.string.home_title), style = MaterialTheme.typography.headlineMedium)
                    }
                    if (quietSync) {
                        IconButton(onClick = { nav.go(Screen.Sync) }) {
                            Icon(AlloIcons.Cloud, status, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    IconButton(onClick = { nav.tab(Screen.People) }) {
                        Icon(Icons.Filled.Search, stringResource(Res.string.action_search))
                    }
                }
                if (!quietSync && status.isNotEmpty()) {
                    Text(
                        status, style = MaterialTheme.typography.bodySmall,
                        color = if (sync.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { nav.go(Screen.Sync) }.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }
            // Only here when there is something to say. These rows are kept out
            // of the lists above, so without this line they would be invisible,
            // and a row somebody typed should not disappear silently.
            if (data.orphans.isNotEmpty()) {
                item {
                    ListItem(
                        headlineContent = { Text(pluralStringResource(Res.plurals.orphans_found, data.orphans.size, data.orphans.size)) },
                        supportingContent = { Text(stringResource(Res.string.orphans_hint)) },
                        leadingContent = { Avatar("?", "?", photo = false) },
                        modifier = Modifier.clickable { reviewOrphans = true },
                    )
                }
            }
            items(data.birthdays, key = { "birthday-" + it.uid }) { b ->
                BirthdayCard(b, data.people[b.uid], onOpen = { open(b.uid) }, dial = dial, message = message)
            }
            if (data.birthdays.isEmpty() && data.soon.isEmpty() && data.quiet.isEmpty()) {
                item { EmptyState(stringResource(Res.string.home_all_clear), stringResource(Res.string.home_all_clear_hint)) }
            }
            // The door to the tasks is the last row of this card, so it is one
            // of the rows as far as the corners are concerned.
            val rows = data.soon.size + if (data.tasks > 0) 1 else 0
            if (rows > 0) item { Box(Modifier.padding(top = 10.dp)) }
            itemsIndexed(data.soon) { i, a ->
                GroupRow(i, rows, inset = 56.dp) {
                    SoonRow(
                        a, nameOf = { data.people[it]?.name }, open = open,
                        onDone = {
                            when (a) {
                                is Feed.Attention.Task -> ocrm.edit(a.item.localId, jsonObj("completed" to true))
                                is Feed.Attention.Reminder -> ocrm.dismiss(a.item.localId)
                                else -> Unit
                            }
                            notify(doneMsg)
                        },
                    )
                }
            }
            if (data.tasks > 0) {
                item {
                    GroupRow(rows - 1, rows, inset = 56.dp) {
                        Kpi(stringResource(Res.string.home_open_tasks), data.tasks) { nav.go(Screen.Tasks) }
                    }
                }
            }
            if (data.quiet.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.home_quiet)) }
                itemsIndexed(data.quiet, key = { _, a -> "quiet-" + a.person.uid }) { i, a ->
                    GroupRow(i, data.quiet.size, Modifier.clickable { open(a.person.uid) }) {
                        QuietRow(a, data.people[a.person.uid]?.card?.phones?.firstOrNull(), dial)
                    }
                }
            }
            if (data.favorites.isNotEmpty() || data.recents.isNotEmpty()) {
                item { SectionTitle(if (data.favorites.isNotEmpty()) stringResource(Res.string.home_favorites) else stringResource(Res.string.home_recent)) }
                item {
                    val list = (data.favorites + data.recents).distinctBy { it.href }.take(10)
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in list) {
                            Column(
                                Modifier.width(68.dp).clip(RoundedCornerShape(16.dp)).clickable { nav.go(Screen.Contact(c.href)) }.padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Avatar(c.name, c.uid, 52.dp)
                                Text(c.name.substringBefore(' '), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
            item { SectionTitle(stringResource(Res.string.home_timeline)) }
            if (data.timeline.isEmpty()) {
                item { EmptyState(stringResource(Res.string.home_empty_title), stringResource(Res.string.home_empty_hint)) }
            }
            for ((year, entries) in data.timeline) {
                // This year goes without saying, and it is nearly always the
                // first one.
                if (year != today.year) {
                    item { Text("$year", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp)) }
                }
                items(entries) { e ->
                    // Who the row is about: its sheet, or the people named
                    // inside a life event or a journal entry, which belong to
                    // the book and have no sheet of their own.
                    val about = Feed.peopleIn(e.item)
                    val name = about.mapNotNull { data.people[it]?.name }.joinToString(", ")
                    Row(
                        Modifier.fillMaxWidth().clickable { open(about.firstOrNull()) }.padding(horizontal = 20.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            shortDate(ocrm.dayOf(e.item, e.at), CivilDate(year, 1, 1)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(48.dp).padding(top = 1.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            // The timeline carries relationships too, and the
                            // other end of one is a UID until somebody resolves it.
                            Text(itemTitle(e.item) { data.people[it]?.name }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            Text(listOf(name, kindLabel(e.item.kind)).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            // Room for the button, which floats over the end of the list.
            item { Box(Modifier.padding(48.dp)) }
        }
        LogButton(Modifier.align(Alignment.BottomEnd)) { choosing = true }
    }
    if (choosing) WhoSheet(ocrm, onDismiss = { choosing = false }) { choosing = false; nav.log(it.href) }
    if (reviewOrphans) {
        // Named before removed: the point of asking rather than sweeping is
        // that somebody can see what they are about to lose.
        val titles = data.orphans.map { itemTitle(it) }
        AlertDialog(
            onDismissRequest = { reviewOrphans = false },
            title = { Text(stringResource(Res.string.orphans_title)) },
            text = {
                Column {
                    Text(stringResource(Res.string.orphans_body))
                    for (t in titles.take(12)) {
                        Text("· $t", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                    if (titles.size > 12) {
                        Text(stringResource(Res.string.orphans_and_more, titles.size - 12), style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { ocrm.removeOrphans(); reviewOrphans = false }) {
                    Text(stringResource(Res.string.action_delete))
                }
            },
            dismissButton = { TextButton(onClick = { reviewOrphans = false }) { Text(stringResource(Res.string.orphans_keep)) } },
        )
    }
}

/** 1 Monday to 7 Sunday, as [weekdayName] counts them. The epoch was a Thursday. */
private fun weekdayOf(d: CivilDate): Int = (d.toEpochDay() + 3).mod(7L).toInt() + 1

@Composable
private fun BirthdayCard(b: Birthday, who: Ocrm.ContactRow?, onOpen: () -> Unit, dial: (String) -> Unit, message: (String) -> Unit) {
    // The deep tone in both schemes. At night `primary` is the pale one, and a
    // card this size in it would be the brightest thing on the screen.
    val dark = Allo.dark
    val ground = if (dark) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.primary
    val ink = if (dark) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onPrimary
    val name = who?.name?.ifBlank { null } ?: stringResource(Res.string.home_this_person)
    Column(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth()
            .clip(RoundedCornerShape(24.dp)).background(ground).clickable(onClick = onOpen).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Avatar(who?.name.orEmpty().ifEmpty { "?" }, b.uid, 56.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    if (b.age != null) pluralStringResource(Res.plurals.birthday_turns, b.age, name, b.age) else stringResource(Res.string.birthday_of, name),
                    style = MaterialTheme.typography.titleLarge, color = ink,
                )
                b.gift?.let { Text(stringResource(Res.string.home_gift_idea, it), style = MaterialTheme.typography.bodySmall, color = ink) }
            }
        }
        who?.card?.phones?.firstOrNull()?.let { phone ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { dial(phone) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ink, contentColor = ground),
                ) { Text(stringResource(Res.string.contact_call)) }
                Button(
                    onClick = { message(phone) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Black.copy(alpha = 0.22f), contentColor = ink),
                ) { Text(stringResource(Res.string.contact_message)) }
            }
        }
    }
}

/** Something due inside a week. A task and a reminder can be done with from
 *  here; a date cannot, and shows what it is where the others have a box. */
@Composable
private fun SoonRow(a: Feed.Attention, nameOf: (String?) -> String?, open: (String?) -> Unit, onDone: () -> Unit) {
    if (a is Feed.Attention.Stale) return
    // Which field a row is called by is the widget's too (#335), so it is read
    // from the one place both draw from: a home screen and a widget naming the
    // same reminder differently would be two answers to one question.
    val line = Widget.line(a)
    val uid = line.uid
    val days = line.days ?: 0L
    val title = line.label.ifBlank {
        when (line.what) {
            Widget.What.DATE -> stringResource(Res.string.kind_date)
            Widget.What.TASK -> stringResource(Res.string.kind_task)
            Widget.What.BIRTHDAY -> dateKindLabel("birthday")
            Widget.What.REMINDER, Widget.What.QUIET -> stringResource(Res.string.kind_reminder)
        }
    }
    val canDo = a is Feed.Attention.Task || (a is Feed.Attention.Reminder && a.item.kind == Kind.REMINDER)
    Row(Modifier.fillMaxWidth().clickable { open(uid) }.heightIn(min = 64.dp).padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
            if (canDo) Checkbox(checked = false, onCheckedChange = { onDone() })
            else Icon(AlloIcons.Cake, null, tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val name = nameOf(uid).orEmpty()
            if (name.isNotEmpty()) Text(name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            countdown(days).replaceFirstChar { it.uppercase() },
            style = MaterialTheme.typography.labelMedium,
            color = if (days < 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun QuietRow(a: Feed.Attention.Stale, phone: String?, dial: (String) -> Unit) {
    val name = a.person.name.ifBlank { stringResource(Res.string.home_this_person) }
    // A person whose cadence is set but who has nothing logged is not "0 days
    // ago": the app does not know when they were last spoken to, and saying a
    // number it made up is how a list like this stops being believed.
    val days = a.days
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        RhythmAvatar(a.person.name, a.person.uid, if (days == null) Rhythm.State.Unknown else Rhythm.State.Past(days))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(days?.let { pluralStringResource(Res.plurals.days_count, it.toInt(), it.toInt()) } ?: stringResource(Res.string.rhythm_nothing), cadenceLabel(a.person.cadence))
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = if (days == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.tertiary,
            )
        }
        phone?.let {
            FilledTonalIconButton(onClick = { dial(it) }, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(48.dp)) {
                Icon(AlloIcons.Phone, stringResource(Res.string.home_call_person, name), Modifier.size(20.dp))
            }
        }
    }
}

/** A number that is a door, as the last row of the card it belongs to. */
@Composable
private fun Kpi(label: String, value: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(start = 20.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$value", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.width(36.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Icon(AlloIcons.Chevron, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
    }
}
