package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Names
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.stringResource

/** What the floating button is painted in: ink by day, the accent at night,
 *  and never the colour of something on the page that is not a button. */
@Composable
fun floating(): Color = if (Allo.dark) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

@Composable
fun onFloating(): Color = if (Allo.dark) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.surface

/** Writing something down, which is the one thing this app asks of anybody. */
@Composable
fun LogButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        icon = { Icon(Icons.Filled.Add, null) },
        text = { Text(stringResource(Res.string.contact_log)) },
        containerColor = floating(),
        contentColor = onFloating(),
        modifier = modifier.padding(16.dp),
    )
}

/**
 * A sheet that comes up whole, scrolls, and stays clear of the keyboard.
 *
 * The forms were dialogs, which on a phone is a box in the middle of the
 * screen that the keyboard then covers half of.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
    }
}

/**
 * Who the new entry is about, for a screen that is not about anybody.
 *
 * Every book, and whoever was open last first, for the reasons the screen for
 * shared text gives: it is the same question.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhoSheet(ocrm: Ocrm, onDismiss: () -> Unit, onPick: (Ocrm.ContactRow) -> Unit) {
    var query by remember { mutableStateOf("") }
    val people = load(ocrm, initial = emptyList<Ocrm.ContactRow>()) { ocrm.contactListEverywhere() }
    val recents = load(ocrm, initial = emptyList<Ocrm.ContactRow>()) { ocrm.recentsEverywhere() }
    val shown = remember(query, people, recents) {
        if (query.isNotBlank()) Names.search(query, people) { it.name } else (recents + people).distinctBy { it.href }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(stringResource(Res.string.log_who), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
        OutlinedTextField(
            query, { query = it },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            placeholder = { Text(stringResource(Res.string.share_search)) },
            singleLine = true, shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        )
        if (shown.isEmpty()) {
            if (query.isBlank()) EmptyState(stringResource(Res.string.people_empty), stringResource(Res.string.people_empty_hint_no_account))
            else EmptyState(stringResource(Res.string.people_no_match, query), stringResource(Res.string.people_no_match_hint))
        }
        LazyColumn(Modifier.imePadding()) {
            items(shown, key = { it.href }) { c ->
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(c) }.padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Avatar(c.name, c.uid, 44.dp)
                    Text(c.name.ifBlank { stringResource(Res.string.contact_no_name) }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item { Box(Modifier.padding(16.dp)) }
        }
    }
}

/** The four that are written down over and over. The rest are one tap further,
 *  because ten names in a column is a list to read rather than a choice. */
private val OFTEN = listOf(Kind.ACTIVITY, Kind.NOTE, Kind.TASK, Kind.REMINDER)
private val RARELY = listOf(
    Kind.DATE to Res.string.contact_sheet_date,
    Kind.RELATIONSHIP to Res.string.contact_sheet_relationship,
    Kind.LIFE_EVENT to Res.string.contact_sheet_life_event,
    Kind.PET to Res.string.kind_pet,
    Kind.GIFT to Res.string.kind_gift,
    Kind.DEBT to Res.string.kind_debt,
)

/**
 * Writing something down about somebody: what kind of thing along the top, and
 * its form underneath, in one place.
 *
 * It was a list of ten kinds that closed to open a dialog. Moving between
 * kinds now keeps what has been typed - somebody who starts a note and sees it
 * was an interaction has not written it twice.
 *
 * [onOther] is for the kinds whose forms are their own.
 */
@Composable
fun LogSheet(who: Ocrm.ContactRow, book: List<Feed.Person>, today: CivilDate, now: Long, onDismiss: () -> Unit, onOther: (Kind) -> Unit, onSave: (Kind, JsonValue.Obj) -> Unit) {
    // Null is the page of the ones written down rarely.
    var kind by remember { mutableStateOf<Kind?>(Kind.ACTIVITY) }
    var typed by remember { mutableStateOf("" to "") }
    FormSheet(onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(who.name, who.uid, 40.dp)
            Text(
                who.name.ifBlank { stringResource(Res.string.contact_no_name) },
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, stringResource(Res.string.action_close)) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            for (k in OFTEN + null) {
                val on = k == kind
                Text(
                    if (k == null) stringResource(Res.string.log_more) else kindLabel(k),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                        .selectable(selected = on, role = Role.Tab) { kind = k }
                        .padding(horizontal = 12.dp, vertical = 13.dp),
                )
            }
        }
        val k = kind
        if (k == null) {
            Column {
                for ((other, label) in RARELY) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onOther(other) }.heightIn(min = 56.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(kindIcon(other), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        } else {
            // Keyed, because each kind starts its own form: without it a
            // reminder would open with the date typed for a task and the
            // choice made for a call.
            key(k) {
                ItemFields(
                    kind = k, existing = null, today = today, now = now, book = book, owner = who.uid,
                    typed = typed, onTyped = { typed = it }, onSave = { onSave(k, it) },
                )
            }
        }
    }
}
