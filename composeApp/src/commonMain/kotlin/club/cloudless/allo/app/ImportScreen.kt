package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.Res
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Import
import club.cloudless.allo.data.Ocrm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * What a screen asking for the address book owes somebody beyond "importing
 * reads it".
 *
 * The refusal screen used to say, always, that this app never writes anything
 * back and that the permission is used nowhere else. Measured with the mirror
 * on and the permission then revoked: eight rows written by this app were
 * sitting in the phone's address book while that sentence was on screen
 * (#224). It is a reassurance offered at the moment somebody is deciding
 * whether to grant a permission, so it has to be true on the phone it is being
 * read on.
 *
 * The sentence that replaced it then said those rows could not be taken back
 * until the permission was granted again, which went in untested and was
 * false: switching the mirror off removes the account, and the rows go with
 * it. Measured on a device with the permission still revoked - account gone,
 * and the address book at 0 rows (#280). An argument for granting a permission
 * is the worst thing to get wrong on this screen, so what it says now is the
 * way out that needs no permission at all.
 */
enum class AddressBookUse {
    /** Importing is the only thing here that touches it: true on a fresh
     *  install, where the mirror is off, and anywhere there is no mirror. */
    ONLY_READ,

    /** The mirror is on, so this app writes people into the address book, and
     *  reads it back to know what it wrote last time. */
    ALSO_WRITING,
}

/** [AddressBookUse] for a phone that can mirror or cannot, and has it on or
 *  off. Pure, because the sentence it chooses is the whole point of #224 and a
 *  screen cannot be asked in a test. */
fun addressBookUse(canMirror: Boolean, mirrorOn: Boolean): AddressBookUse =
    if (canMirror && mirrorOn) AddressBookUse.ALSO_WRITING else AddressBookUse.ONLY_READ

/**
 * What the line under the title can truthfully say about what Import does.
 *
 * Driven by what is in the list, because that is what decides it. It used to
 * be driven by how many address books there are, and with one book the screen
 * said "They will be copied to This phone" two lines above "Tick one and it is
 * completed instead of copied again", about the same person (#306). A card
 * already here is completed where it lives whatever the book count is, which
 * is #288's and #294's point; the word that was wrong is "copied", and the
 * number of books has nothing to do with it.
 */
enum class ImportLine {
    /** Somebody new, and nobody to complete: a copy and nothing else. */
    COPYING,

    /** Both, which is the sentence #294 wrote. */
    COPYING_AND_COMPLETING,

    /** Nobody new. Nothing is copied anywhere, so no destination is named. */
    COMPLETING_ONLY,

    /** Everybody here already, with everything the phone knows. */
    NOTHING,
}

/** [ImportLine] for a list with or without somebody new and somebody to
 *  complete. Pure, like [addressBookUse] and for the same reason: #294's gap
 *  survived because this was a condition inside a `LazyColumn` item, where no
 *  test could reach it. */
fun importLine(anyNew: Boolean, anyCompleting: Boolean): ImportLine = when {
    anyNew && anyCompleting -> ImportLine.COPYING_AND_COMPLETING
    anyNew -> ImportLine.COPYING
    anyCompleting -> ImportLine.COMPLETING_ONLY
    else -> ImportLine.NOTHING
}

/**
 * Copying people out of the phone's own address book.
 *
 * The screen exists because the alternative is typing, and the thing it has to
 * get right is not the copying but the telling: who is new, who is already here
 * and what would be added to them, and who is here already with nothing to
 * gain. All three are listed, nobody is merged by name, and nothing already in
 * this app is overwritten.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, notify: (String) -> Unit, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    val version by ocrm.version.collectAsState()
    val books = remember(version, book) { ocrm.visibleBooks() }
    // null while the address book is being read or the permission asked for;
    // the two are one wait from where somebody is standing.
    var plans by remember { mutableStateOf<List<Import.Plan>?>(null) }
    var refused by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var importing by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(attempt, book) {
        plans = null
        refused = false
        platform.readSystemContacts { people ->
            if (people == null) {
                refused = true
                plans = emptyList()
            } else {
                scope.launch {
                    // Parsing a book of cards against a book of people is work,
                    // and it is not the main thread's.
                    val known = withContext(Dispatchers.Default) { ocrm.knownForImport() }
                    val made = withContext(Dispatchers.Default) { Import.plans(people, known) }
                    plans = made
                    // Everything worth doing is on by default: a new person, or
                    // a field this app is missing. The person importing can
                    // take any of them off, and nothing is hidden to make the
                    // default look tidy. The guesses are the exception - a
                    // match made from a name alone is proposed, not assumed, so
                    // it starts unticked.
                    picked = made.filter { it.offeredByDefault }.map { it.person.id }.toSet()
                }
            }
        }
    }

    val all = plans
    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(Res.string.import_title)) },
            navigationIcon = {
                IconButton(onClick = { nav.back() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back))
                }
            },
            actions = {
                // What "all" means is `Plan.offeredByDefault`, the same
                // answer the list opens with, so the button cannot be a
                // shortcut past a decision the screen asked somebody to make
                // (#290).
                // And it is only a button when it has something to offer: a
                // list of nothing but guesses is a list ticked one at a time,
                // and a button that would empty it is not "all".
                val offered = all?.filter { it.offeredByDefault }.orEmpty()
                if (offered.isNotEmpty()) {
                    val allOn = picked.containsAll(offered.map { it.person.id })
                    TextButton(onClick = {
                        picked = if (allOn) emptySet() else offered.map { it.person.id }.toSet()
                    }) {
                        Text(stringResource(if (allOn) Res.string.import_none else Res.string.import_all))
                    }
                }
            },
        )
        if (all == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        if (refused) {
            EmptyState(stringResource(Res.string.import_refused), stringResource(Res.string.import_refused_hint))
            // And whether anything else here is touching the address book,
            // which on this phone, right now, it may well be (#224).
            Text(
                stringResource(
                    when (addressBookUse(platform.canMirrorContacts, platform.mirrorContacts)) {
                        AddressBookUse.ONLY_READ -> Res.string.import_refused_only_read
                        AddressBookUse.ALSO_WRITING -> Res.string.import_refused_also_writing
                    }
                ),
                Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                Button(onClick = { attempt++ }) { Text(stringResource(Res.string.import_ask_again)) }
            }
            return@Column
        }
        if (all.isEmpty()) {
            EmptyState(stringResource(Res.string.import_nobody), stringResource(Res.string.import_nobody_hint))
            return@Column
        }

        val fresh = all.filter { it.isNew }
        val complete = all.filter { !it.isNew && !it.isNoop && !it.uncertain }
        val maybe = all.filter { it.uncertain && !it.isNoop }
        val done = all.filter { it.isNoop }

        LazyColumn(Modifier.weight(1f)) {
            item {
                // What is in the list, not how many books there are (#306).
                // A card already here is completed where it lives, across
                // every book and with only one of them (#288, #294), and a
                // list with nobody new in it copies nothing anywhere.
                val line = importLine(
                    anyNew = all.any { it.isNew },
                    anyCompleting = all.any { !it.isNew && !it.isNoop },
                )
                Text(
                    // Named apart, because only the two that copy have a
                    // destination to put in them: handing a book name to a
                    // sentence with no place for it is how a format call
                    // throws.
                    when (line) {
                        ImportLine.COPYING -> stringResource(Res.string.import_into, bookName(book))
                        ImportLine.COPYING_AND_COMPLETING ->
                            stringResource(Res.string.import_into_and_stay, bookName(book))
                        ImportLine.COMPLETING_ONLY -> stringResource(Res.string.import_only_completing)
                        ImportLine.NOTHING -> stringResource(Res.string.import_nothing_coming)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp, 12.dp, 20.dp, 4.dp),
                )
            }
            if (fresh.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.import_section_new)) }
                items(fresh, key = { it.person.id }) { p ->
                    PersonRow(p, picked.contains(p.person.id)) { picked = picked.toggle(p.person.id) }
                }
            }
            if (complete.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.import_section_complete)) }
                items(complete, key = { it.person.id }) { p ->
                    PersonRow(p, picked.contains(p.person.id)) { picked = picked.toggle(p.person.id) }
                }
            }
            if (maybe.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.import_section_maybe)) }
                item {
                    Text(
                        stringResource(Res.string.import_section_maybe_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp),
                    )
                }
                items(maybe, key = { it.person.id }) { p ->
                    PersonRow(p, picked.contains(p.person.id)) { picked = picked.toggle(p.person.id) }
                }
            }
            if (done.isNotEmpty()) {
                item { SectionTitle(stringResource(Res.string.import_section_done)) }
                items(done, key = { it.person.id }) { p -> PersonRow(p, null, {}) }
            }
        }
        val n = picked.size
        Box(Modifier.fillMaxWidth().padding(20.dp, 12.dp), contentAlignment = Alignment.Center) {
            Button(
                enabled = n > 0 && !importing,
                onClick = {
                    importing = true
                    scope.launch {
                        val chosen = all.filter { picked.contains(it.person.id) }
                        val written = withContext(Dispatchers.Default) { ocrm.importPeople(chosen) }
                        importing = false
                        notify(importedText(written))
                        nav.back()
                    }
                },
            ) {
                Text(
                    if (n == 0) stringResource(Res.string.import_action)
                    else pluralStringResource(Res.plurals.import_action_n, n, n),
                )
            }
        }
    }
}

/**
 * What was done, said as the two things it is.
 *
 * Only the half that happened, when only one did: "1 contact copied" for
 * somebody who was only completed is false to the one person it is said to
 * (#288), and "0 cards completed" alongside it is noise. The sentence with
 * both in it is composed from two pluralised pieces, never built with the
 * numbers in it, which is the rule #244 left behind.
 */
private suspend fun importedText(w: Import.Written): String {
    val copied = getPluralString(Res.plurals.import_done, w.created, w.created)
    val completed = getPluralString(Res.plurals.import_done_completed, w.completed, w.completed)
    return when {
        w.created > 0 && w.completed > 0 -> getString(Res.string.import_done_both, copied, completed)
        w.completed > 0 -> completed
        else -> copied
    }
}

/**
 * One person as the phone has them, with what importing would do to them.
 *
 * [chosen] is null for somebody who is here already with nothing to add: no
 * checkbox, because there is no choice to make, and still on the list, because
 * a name missing from a list reads as a name that was skipped.
 */
@Composable
private fun PersonRow(plan: Import.Plan, chosen: Boolean?, onToggle: () -> Unit) {
    val p = plan.person
    val subtitle = when {
        plan.isNew -> (p.phones.map { it.value } + p.emails.map { it.value }).joinToString(" · ").ifBlank { "" }
        plan.isNoop -> stringResource(Res.string.import_nothing_to_add)
        else -> stringResource(Res.string.import_adds, additionsText(plan))
    }
    ListItem(
        headlineContent = { Text(p.name.ifBlank { p.phones.firstOrNull()?.value.orEmpty() }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (subtitle.isBlank()) null else {
            { Text(subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        },
        leadingContent = { Avatar(p.name.ifBlank { "?" }, "import" + p.id, 40.dp, photo = false) },
        trailingContent = chosen?.let { on -> { Checkbox(checked = on, onCheckedChange = { onToggle() }) } },
        colors = if (chosen == null) {
            ListItemDefaults.colors(headlineColor = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            ListItemDefaults.colors()
        },
        modifier = if (chosen == null) Modifier else Modifier.clickable { onToggle() },
    )
}

/** What would be added, said as the things themselves rather than as a count:
 *  "adds 911223344, birthday" tells somebody whether they want it. */
@Composable
private fun additionsText(plan: Import.Plan): String = buildList {
    addAll(plan.phones.map { it.value })
    addAll(plan.emails.map { it.value })
    if (plan.birthday != null) add(stringResource(Res.string.import_field_birthday))
    // A date that is not a birthday, said as what it is: the phone has no name
    // for an anniversary, so its kind is the only name it has, and a date
    // somebody labelled themselves reads better as that label (#304).
    // Lowercased, because every other word in this list is: `date_kind_*` is
    // written for the form, where it is an option somebody picks, and here it
    // is a word inside a sentence. Only the kind - a label somebody typed is
    // theirs, capitals and all.
    addAll(plan.occasions.map { o -> o.label.ifBlank { dateKindLabel(o.kind).lowercase() } })
    if (plan.organization != null) add(stringResource(Res.string.import_field_org))
    if (plan.note != null) add(stringResource(Res.string.import_field_note))
    // Named as themselves where they fit on a line - an address is worth
    // reading before agreeing to it - and as the field otherwise (#202).
    addAll(plan.addresses.map { it.readable })
    addAll(plan.websites.map { it.value })
    if (plan.nickname != null) add(stringResource(Res.string.import_field_nickname))
    // As the field rather than as itself: the row is already headed with the
    // name the phone has, and "adds Olga Tardia" under "Olga Tardia" reads as
    // a second person (#292).
    if (plan.name != null) add(stringResource(Res.string.import_field_name))
}.joinToString(" · ")

private fun Set<String>.toggle(id: String): Set<String> =
    if (contains(id)) this - id else this + id
