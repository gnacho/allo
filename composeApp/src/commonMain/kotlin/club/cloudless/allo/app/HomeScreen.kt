package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.Kind
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource


private data class HomeData(
    val people: Int,
    val reminders: Int,
    val tasks: Int,
    val attention: List<Feed.Attention>,
    val timeline: List<Pair<Int, List<Feed.TimelineEntry>>>,
    val favorites: List<Ocrm.ContactRow>,
    val recents: List<Ocrm.ContactRow>,
    val hrefByUid: Map<String, String>,
    val names: Map<String, String>,
    /** Rows whose person this phone no longer has. Never mixed into the lists
     *  above: a row that belongs to nobody is not somebody's. */
    val orphans: List<Item>,
)

/** "Inicio": a summary, as Monica's dashboard. Reminders have their own tab. */
@Composable
fun HomeScreen(ocrm: Ocrm, nav: Navigator, modifier: Modifier) {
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
        val today = ocrm.today()
        HomeData(
            // The one count that stays one book's, because it is a door into
            // that book: tapping it opens the contacts tab, which is one
            // address book with a picker on it.
            people = ocrm.contactList().size,
            // Birthdays off cards as well as rows: a header reading "nothing
            // in thirty days" above a list showing a birthday in three is
            // worse than either of them being wrong on its own.
            reminders = items.count { Feed.upcomingAt(it, today)?.let { d -> d.toEpochDay() - today.toEpochDay() <= 30 } == true } +
                Feed.birthdays(items, people, today).count { it.days <= 30 },
            // The same function the list behind this number uses, so the two
            // cannot disagree about what "open" means (#186).
            tasks = Feed.openTasks(items).size,
            attention = Feed.attention(items, people, today, ocrm.nowSeconds()),
            timeline = Feed.timeline(items).map { (y, e) -> y to e.take(20) }.take(3),
            favorites = ocrm.favoritesEverywhere(),
            recents = ocrm.recentsEverywhere(),
            hrefByUid = contacts.associate { it.uid to it.href },
            names = contacts.associate { it.uid to it.name },
            orphans = ocrm.orphansEverywhere(),
        )
    }
    if (data == null) return
    val now = ocrm.nowSeconds()
    val thisPerson = stringResource(Res.string.home_this_person)
    var reviewOrphans by remember { mutableStateOf(false) }

    LazyColumn(modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(20.dp, 24.dp, 20.dp, 8.dp)) {
                Text(stringResource(Res.string.home_title), style = MaterialTheme.typography.headlineMedium)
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
                if (status.isNotEmpty()) {
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { nav.go(Screen.Sync) })
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Kpi(stringResource(Res.string.home_people), data.people) { nav.tab(Screen.People) }
                Kpi(stringResource(Res.string.home_upcoming_30d), data.reminders) { nav.tab(Screen.Upcoming) }
                Kpi(stringResource(Res.string.home_open_tasks), data.tasks) { nav.go(Screen.Tasks) }
            }
        }
        // Only here when there is something to say. These rows are kept out of
        // the counts and lists above, so without this line they would be
        // invisible, and a row somebody typed should not disappear silently.
        if (data.orphans.isNotEmpty()) {
            item {
                ListItem(
                    headlineContent = {
                        Text(pluralStringResource(Res.plurals.orphans_found, data.orphans.size, data.orphans.size))
                    },
                    supportingContent = { Text(stringResource(Res.string.orphans_hint)) },
                    leadingContent = { Avatar("?", "?") },
                    modifier = Modifier.clickable { reviewOrphans = true },
                )
            }
        }
        if (data.favorites.isNotEmpty() || data.recents.isNotEmpty()) {
            item { SectionTitle(if (data.favorites.isNotEmpty()) stringResource(Res.string.home_favorites) else stringResource(Res.string.home_recent)) }
            item {
                val list = (data.favorites + data.recents).distinctBy { it.href }.take(10)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (c in list) {
                        Column(Modifier.width(64.dp).clickable { nav.go(Screen.Contact(c.href)) }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Avatar(c.name, c.uid, 52.dp)
                            Text(c.name.substringBefore(' '), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
        item { SectionTitle(stringResource(Res.string.home_attention)) }
        if (data.attention.isEmpty()) {
            item { EmptyState(stringResource(Res.string.home_all_clear), stringResource(Res.string.home_all_clear_hint)) }
        }
        items(data.attention) { a ->
            val (uid, title, sub) = when (a) {
                is Feed.Attention.Reminder -> Triple(
                    a.item.contact,
                    a.item.data.string("label")
                        ?: stringResource(if (a.item.kind == Kind.DATE) Res.string.kind_date else Res.string.kind_reminder),
                    countdown(a.days),
                )
                is Feed.Attention.Task -> Triple(a.item.contact, a.item.data.string("title") ?: stringResource(Res.string.kind_task), stringResource(Res.string.home_task_due, countdown(a.days)))
                // A birthday written on somebody's card and in no row. Said
                // the way a date row with no label of its own is said, because
                // that is what it is: the name goes in the line below, from
                // the uid, like every other row here.
                is Feed.Attention.Birthday -> Triple(a.person.uid, dateKindLabel("birthday"), countdown(a.days))
                // A person whose cadence is set but who has nothing
                // logged is not "0 days ago": the app does not know when
                // they were last spoken to, and saying a number it made up
                // is how a list like this stops being believed.
                is Feed.Attention.Stale -> Triple(
                    a.person.uid,
                    stringResource(Res.string.home_stale_title, a.person.name.ifBlank { thisPerson }),
                    a.days?.let { stringResource(Res.string.home_last_contact, it) } ?: stringResource(Res.string.home_never_contacted),
                )
            }
            val name = data.names[uid].orEmpty()
            ListItem(
                headlineContent = { Text(title) },
                supportingContent = { Text(if (a is Feed.Attention.Stale || name.isEmpty()) sub else "$name · $sub") },
                leadingContent = { Avatar(name.ifEmpty { "?" }, uid ?: "?") },
                modifier = Modifier.clickable { data.hrefByUid[uid]?.let { nav.go(Screen.Contact(it)) } },
            )
        }
        item { SectionTitle(stringResource(Res.string.home_timeline)) }
        if (data.timeline.isEmpty()) {
            item { EmptyState(stringResource(Res.string.home_empty_title), stringResource(Res.string.home_empty_hint)) }
        }
        for ((year, entries) in data.timeline) {
            item { Text("$year", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 8.dp)) }
            items(entries) { e ->
                // Who the row is about: its sheet, or the people named
                // inside a life event or a journal entry, which belong to
                // the book and have no sheet of their own.
                val about = Feed.peopleIn(e.item)
                val name = about.mapNotNull { data.names[it] }.joinToString(", ")
                val first = about.firstOrNull()
                ListItem(
                    // The timeline carries relationships too, and the other
                    // end of one is a UID until somebody resolves it.
                    headlineContent = { Text(itemTitle(e.item) { data.names[it] }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(listOf(name, kindLabel(e.item.kind), ago(e.at, now)).filter { it.isNotEmpty() }.joinToString(" · ")) },
                    leadingContent = { Avatar(data.names[first].orEmpty().ifEmpty { "?" }, first ?: "?", 36.dp) },
                    modifier = Modifier.clickable { data.hrefByUid[first]?.let { nav.go(Screen.Contact(it)) } },
                )
            }
        }
    }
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

@Composable
private fun Kpi(label: String, value: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp).width(110.dp)) {
            Text("$value", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}
