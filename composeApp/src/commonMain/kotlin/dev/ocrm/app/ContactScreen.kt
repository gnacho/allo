package dev.ocrm.app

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocrm.core.Feed
import dev.ocrm.core.Item
import dev.ocrm.core.Kind
import dev.ocrm.core.jsonObj
import dev.ocrm.data.Ocrm

/** The tabs of a contact, the same split as the web app's PRM panel. */
private enum class ContactTab(val label: String, val kinds: Set<Kind>) {
    DETAILS("Datos", emptySet()),
    ACTIVITY("Actividad", setOf(Kind.ACTIVITY, Kind.NOTE, Kind.TASK)),
    DATES("Fechas", setOf(Kind.DATE, Kind.REMINDER)),
    PEOPLE("Relaciones", setOf(Kind.RELATIONSHIP)),
    PETS("Mascotas", setOf(Kind.PET)),
    THINGS("Regalos y deudas", setOf(Kind.GIFT, Kind.DEBT)),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactScreen(ocrm: Ocrm, nav: Navigator, platform: PlatformActions, href: String, notify: (String) -> Unit, modifier: Modifier) {
    val sync by ocrm.sync.collectAsState()
    val contact = load(ocrm, href, initial = null) { ocrm.contact(href) }
    val items = load(ocrm, href, contact?.uid, initial = emptyList<Item>()) { contact?.uid?.let(ocrm::itemsOf).orEmpty() }
    var tab by remember { mutableStateOf(ContactTab.ACTIVITY) }
    var sheet by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf<Kind?>(null) }
    var editing by remember { mutableStateOf<Item?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }

    LaunchedEffect(href) { ocrm.viewed(href) }
    val c = contact ?: return
    val crmOn = sync.crmAvailable != false
    val tabs = if (crmOn) ContactTab.entries else listOf(ContactTab.DETAILS)
    val shownTab = if (tab in tabs) tab else ContactTab.DETAILS
    val now = ocrm.nowSeconds()
    val today = ocrm.today()

    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                TopAppBar(
                    title = {},
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } },
                    actions = {
                        IconButton(onClick = { ocrm.setFavorite(href, !c.favorite) }) {
                            Icon(Icons.Filled.Star, if (c.favorite) "Quitar de favoritos" else "Marcar como favorito",
                                tint = if (c.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
                        }
                        IconButton(onClick = { renaming = true }) { Icon(Icons.Filled.Edit, "Editar") }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Eliminar") }
                    },
                )
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Avatar(c.name, c.uid, 88.dp)
                    Text(c.name.ifBlank { "Sin nombre" }, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 12.dp))
                    c.card.organization?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        c.card.phones.firstOrNull()?.let { phone ->
                            QuickAction("Llamar") { FilledTonalIconButton(onClick = { platform.dial(phone) }) { Icon(Icons.Filled.Call, null) } }
                            QuickAction("Mensaje") { FilledTonalIconButton(onClick = { platform.message(phone) }) { Text("✉︎") } }
                        }
                        c.card.emails.firstOrNull()?.let { mail ->
                            QuickAction("Correo") { FilledTonalIconButton(onClick = { platform.email(mail) }) { Icon(Icons.Filled.Email, null) } }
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
                            Text("Este contacto cambió en el servidor mientras lo editabas aquí.", style = MaterialTheme.typography.bodyMedium)
                            Text("Ves la versión del servidor. Tu edición del teléfono está guardada.", style = MaterialTheme.typography.bodySmall)
                            Row {
                                TextButton(onClick = { ocrm.keepMine(href); notify("Se enviará tu versión") }) { Text("Usar la mía") }
                                TextButton(onClick = { ocrm.keepServer(href) }) { Text("Quedarme con la del servidor") }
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
                            Tab(selected = t == shownTab, onClick = { tab = t }, text = { Text(if (n > 0) "${t.label} · $n" else t.label) })
                        }
                    }
                }
            }
            when (shownTab) {
                ContactTab.DETAILS -> {
                    val rows = buildList {
                        c.card.phones.forEach { add("Teléfono" to it) }
                        c.card.emails.forEach { add("Correo" to it) }
                        c.card.birthday?.let { (y, m, d) -> add("Cumpleaños" to (if (y != null) "$d de ${longMonth(m)} de $y" else "$d de ${longMonth(m)}")) }
                        c.card.note?.takeIf { it.isNotBlank() }?.let { add("Nota" to it) }
                    }
                    if (rows.isEmpty()) item { EmptyState("Sin datos", "Edita el contacto en la web para añadir teléfonos o correos.") }
                    items(rows) { (label, value) -> ListItem(overlineContent = { Text(label) }, headlineContent = { Text(value) }) }
                }
                else -> {
                    val shown = items.filter { it.kind in shownTab.kinds }.sortedWith(
                        compareBy<Item> { if (it.kind == Kind.REMINDER) Feed.nextAt(it)?.toEpochDay() ?: Long.MAX_VALUE else 0 }
                            .thenByDescending { it.data.long("happened_at") ?: it.data.long("created_at") ?: it.updatedAt },
                    )
                    if (shown.isEmpty()) item { EmptyState("Nada todavía", "Pulsa «Registrar» para añadir la primera.") }
                    items(shown, key = { it.localId }) { i ->
                        ItemRow(i, now, today, onClick = { editing = i }, onToggle = if (i.kind == Kind.TASK) {
                            { done -> ocrm.edit(i.localId, jsonObj("completed" to done)) }
                        } else null, onDismiss = if (i.kind == Kind.REMINDER && Feed.nextAt(i) != null) {
                            { ocrm.dismiss(i.localId); notify("Hecho") }
                        } else null)
                    }
                }
            }
            item { Box(Modifier.padding(48.dp)) }
        }
        if (crmOn) {
            ExtendedFloatingActionButton(
                onClick = { sheet = true },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("Registrar") },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }

    if (sheet) {
        ModalBottomSheet(onDismissRequest = { sheet = false }) {
            Text("Registrar · ${c.name.substringBefore(' ')}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, bottom = 8.dp))
            for ((k, label) in listOf(
                Kind.ACTIVITY to "Actividad (llamada, encuentro…)",
                Kind.NOTE to "Nota",
                Kind.TASK to "Tarea",
                Kind.REMINDER to "Recordatorio",
                Kind.DATE to "Fecha importante",
                Kind.PET to "Mascota",
                Kind.GIFT to "Regalo",
                Kind.DEBT to "Deuda",
            )) {
                ListItem(headlineContent = { Text(label) }, modifier = Modifier.clickable { sheet = false; form = k })
            }
            Box(Modifier.padding(16.dp))
        }
    }

    form?.let { k ->
        ItemForm(kind = k, existing = null, onDismiss = { form = null }) { input ->
            ocrm.add(k, c.uid, input)
            form = null
            notify("Guardado")
            tab = ContactTab.entries.first { k in it.kinds }
        }
    }
    editing?.let { i ->
        ItemForm(kind = i.kind, existing = i, onDismiss = { editing = null }, onDelete = {
            ocrm.remove(i.localId); editing = null; notify("Eliminado")
        }) { input ->
            ocrm.edit(i.localId, input)
            editing = null
        }
    }
    if (renaming) {
        var name by remember { mutableStateOf(c.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Nombre") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    ocrm.editContact(href) { it.set("FN", name.trim()) }
                    renaming = false
                }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancelar") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("¿Eliminar a ${c.name}?") },
            text = { Text("Se borrará también del servidor en la próxima sincronización.") },
            confirmButton = {
                TextButton(onClick = { ocrm.deleteContact(href); confirmDelete = false; nav.back(); notify("Contacto eliminado") }) { Text("Eliminar") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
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
fun ItemRow(i: Item, now: Long, today: dev.ocrm.core.CivilDate, onClick: () -> Unit, onToggle: ((Boolean) -> Unit)? = null, onDismiss: (() -> Unit)? = null) {
    val d = i.data
    val sub = when (i.kind) {
        Kind.ACTIVITY -> listOf(activityLabel(d.string("kind")), d.long("happened_at")?.let { ago(it, now) }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        Kind.NOTE -> d.string("body").orEmpty().takeIf { d.string("title")?.isNotBlank() == true }.orEmpty()
        Kind.TASK -> d.long("due_at")?.let { "Vence ${shortDate(dev.ocrm.core.CivilDate.ofEpochSecond(it), today)}" }.orEmpty()
        Kind.REMINDER -> listOf(frequencyLabel(d.string("frequency"), d.long("recur_every")),
            Feed.nextAt(i)?.let { "${shortDate(it, today)} (${countdown(it.toEpochDay() - today.toEpochDay())})" } ?: "Terminado").joinToString(" · ")
        Kind.DATE -> d.long("month")?.let { m -> "${d.long("day")} de ${longMonth(m.toInt())}" + (d.long("year")?.let { " de $it" } ?: "") }.orEmpty()
        Kind.PET -> listOf(speciesLabel(d.string("species")), d.string("breed").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        Kind.GIFT -> listOf(when (d.string("status")) { "given" -> "Regalado"; "received" -> "Recibido"; else -> "Idea" }, money(d.long("amount"), d.string("currency"))).filter { it.isNotEmpty() }.joinToString(" · ")
        Kind.DEBT -> (if (d.string("direction") == "i_owe") "Le debo" else "Me debe") + if (d.string("status") == "settled") " · saldada" else ""
        else -> ""
    }
    ListItem(
        headlineContent = { Text(itemTitle(i), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (sub.isNotEmpty()) { { Text(sub, maxLines = 3, overflow = TextOverflow.Ellipsis) } } else null,
        overlineContent = { Text(kindLabel(i.kind) + if (i.serverId == null) " · sin sincronizar" else "") },
        leadingContent = if (onToggle != null) {
            { Checkbox(checked = d.long("completed_at") != null, onCheckedChange = onToggle) }
        } else null,
        trailingContent = if (onDismiss != null) {
            { TextButton(onClick = onDismiss) { Text("Hecho") } }
        } else null,
        modifier = Modifier.clickable(onClick = onClick),
    )
}
