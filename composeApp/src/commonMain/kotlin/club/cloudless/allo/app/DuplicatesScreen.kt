package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Duplicates
import club.cloudless.allo.data.Ocrm
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

/**
 * Two cards that may be one person, offered and never merged unasked (#338).
 *
 * The open book only, which is what the list says and what [Ocrm.duplicates]
 * reads: merging two cards in two books is a move as well, and that is left
 * out rather than done halfway. Tapping a pair asks which card stays and says
 * what will happen before anything does, because a merge cannot be undone and
 * two people sharing a family landline look exactly like one person twice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicatesScreen(ocrm: Ocrm, nav: Navigator, notify: (String) -> Unit, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    val pairs = load(ocrm, book, initial = null) { ocrm.duplicates() } ?: return
    var picked by remember { mutableStateOf<Duplicates.Pair?>(null) }

    Column(modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(Res.string.duplicates_title)) },
            navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.action_back)) } },
        )
        if (pairs.isEmpty()) {
            EmptyState(stringResource(Res.string.duplicates_empty), stringResource(Res.string.duplicates_empty_hint))
            return@Column
        }
        LazyColumn {
            item {
                Text(
                    stringResource(Res.string.duplicates_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp, 8.dp, 20.dp, 12.dp),
                )
            }
            items(pairs, key = { it.a.href + "|" + it.b.href }) { p ->
                ListItem(
                    headlineContent = { Text(nameOr(p.a.name) + "  ·  " + nameOr(p.b.name)) },
                    supportingContent = { Text(stringResource(Res.string.duplicates_shared, p.shared.joinToString(", ") { it.value })) },
                    leadingContent = { Avatar(p.a.name, p.a.uid) },
                    modifier = Modifier.clickable { picked = p },
                )
            }
        }
    }

    picked?.let { p -> MergeDialog(ocrm, p, notify) { picked = null } }
}

@Composable
private fun nameOr(name: String) = name.ifBlank { stringResource(Res.string.contact_no_name) }

/**
 * Which card stays, and what that means, before the button.
 *
 * The first card of the pair is offered as the one that stays only because
 * something has to be selected; the preview is read again whenever the choice
 * changes, so the counts and the refusal are always about the choice on
 * screen. A refusal is shown here and the button is disabled, rather than the
 * merge being tried and failing: [Ocrm.mergeDuplicates] checks again anyway,
 * because a sync can run between the two.
 */
@Composable
private fun MergeDialog(ocrm: Ocrm, pair: Duplicates.Pair, notify: (String) -> Unit, close: () -> Unit) {
    var keepA by remember(pair) { mutableStateOf(true) }
    val keep = if (keepA) pair.a else pair.b
    val lose = if (keepA) pair.b else pair.a
    val preview = load(ocrm, keep.href, lose.href, initial = null) { ocrm.mergePreview(keep.href, lose.href) }
    val scope = rememberCoroutineScope()
    val keepName = nameOr(keep.name)
    val loseName = nameOr(lose.name)

    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(Res.string.merge_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(Res.string.merge_keep_which), style = MaterialTheme.typography.titleSmall)
                for ((c, isA) in listOf(pair.a to true, pair.b to false)) {
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = keepA == isA, role = Role.RadioButton) { keepA = isA }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = keepA == isA, onClick = null)
                        Text(nameOr(c.name), Modifier.padding(start = 8.dp))
                    }
                }
                if (preview == null) return@Column
                val gained = preview.added
                Text(
                    if (gained.isEmpty()) stringResource(Res.string.merge_gains_nothing, keepName)
                    else stringResource(Res.string.merge_gains, keepName, gained.joinToString(", ")),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 12.dp),
                )
                if (preview.moving > 0) {
                    Text(pluralStringResource(Res.plurals.merge_moving, preview.moving, preview.moving, loseName), Modifier.padding(top = 8.dp))
                }
                if (preview.dropped > 0) {
                    Text(pluralStringResource(Res.plurals.merge_dropped, preview.dropped, preview.dropped), Modifier.padding(top = 8.dp))
                }
                Text(stringResource(Res.string.merge_lose_deleted, loseName), Modifier.padding(top = 8.dp))
                preview.refusal?.let {
                    Text(
                        stringResource(refusalText(it)),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = preview != null && preview.refusal == null,
                onClick = {
                    val r = ocrm.mergeDuplicates(keep.href, lose.href)
                    close()
                    scope.launch {
                        notify(
                            when (r) {
                                is Duplicates.Result.Merged -> getString(Res.string.merge_done, keepName)
                                is Duplicates.Result.Refused -> getString(refusalText(r.reason))
                            },
                        )
                    }
                },
            ) { Text(stringResource(Res.string.merge_action)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

private fun refusalText(r: Duplicates.Refusal) = when (r) {
    Duplicates.Refusal.GONE -> Res.string.merge_refused_gone
    Duplicates.Refusal.OTHER_BOOK -> Res.string.merge_refused_other_book
    Duplicates.Refusal.CONFLICT -> Res.string.merge_refused_conflict
    Duplicates.Refusal.PENDING -> Res.string.merge_refused_pending
}
