package dev.ocrm.app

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ocrm.core.Feed
import dev.ocrm.core.Item
import dev.ocrm.core.Kind
import dev.ocrm.core.Reminders
import dev.ocrm.data.Ocrm
import kotlinx.coroutines.launch

private fun bucketLabel(b: Reminders.Bucket) = when (b) {
    Reminders.Bucket.OVERDUE -> "Atrasados"
    Reminders.Bucket.THIS_WEEK -> "Esta semana"
    Reminders.Bucket.THIS_MONTH -> "Este mes"
    Reminders.Bucket.LATER -> "Más adelante"
    Reminders.Bucket.DONE -> "Terminados"
}

/** Every reminder of the book, by when it is due. Marking one done works
 *  offline: it moves to its next date at once. */
@Composable
fun RemindersScreen(ocrm: Ocrm, nav: Navigator, notify: (String) -> Unit, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    val data = load(ocrm, book, initial = null) {
        val contacts = ocrm.contactList()
        Triple(Feed.reminders(ocrm.itemsOfKind(Kind.REMINDER), ocrm.today()), contacts.associate { it.uid to it.name }, contacts.associate { it.uid to it.href })
    } ?: return
    val (groups, names, hrefs) = data
    val today = ocrm.today()
    LazyColumn(modifier.fillMaxSize()) {
        item { Text("Recordatorios", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(20.dp, 24.dp, 20.dp, 0.dp)) }
        if (groups.isEmpty()) item { EmptyState("No hay recordatorios", "Créalos desde la ficha de una persona: cumpleaños, llamar cada mes…") }
        for ((bucket, list) in groups) {
            item { SectionTitle(bucketLabel(bucket)) }
            items(list, key = { it.item.localId }) { r ->
                val name = names[r.item.contact].orEmpty()
                ListItem(
                    headlineContent = { Text(r.item.data.string("label").orEmpty()) },
                    supportingContent = { Text(listOf(name, "${shortDate(r.date, today)} · ${countdown(r.days)}", frequencyLabel(r.item.data.string("frequency"), r.item.data.long("recur_every"))).filter { it.isNotEmpty() }.joinToString(" · ")) },
                    leadingContent = { Avatar(name.ifEmpty { "?" }, r.item.contact ?: "?") },
                    trailingContent = { TextButton(onClick = { ocrm.dismiss(r.item.localId); notify("Hecho") }) { Text("Hecho") } },
                    modifier = Modifier.clickable { hrefs[r.item.contact]?.let { nav.go(Screen.Contact(it)) } },
                )
            }
        }
    }
}

@Composable
fun MoreScreen(ocrm: Ocrm, nav: Navigator, modifier: Modifier) {
    val sync by ocrm.sync.collectAsState()
    val connection by ocrm.connection.collectAsState()
    val book by ocrm.book.collectAsState()
    LazyColumn(modifier.fillMaxSize()) {
        item { Text("Más", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(20.dp, 24.dp, 20.dp, 8.dp)) }
        val books = connection?.books.orEmpty()
        if (books.size > 1) {
            item { SectionTitle("Libreta") }
            items(books) { b ->
                ListItem(
                    headlineContent = { Text(b.trimEnd('/').substringAfterLast('/')) },
                    trailingContent = { if (b == book) Text("✓", color = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable { ocrm.selectBook(b) },
                )
            }
        }
        item { SectionTitle("Cosas") }
        if (sync.crmAvailable != false) {
            item { ListItem(headlineContent = { Text("Mascotas") }, modifier = Modifier.clickable { nav.go(Screen.Pets) }) }
        }
        item { SectionTitle("Ajustes") }
        item {
            ListItem(
                headlineContent = { Text("Sincronización y cuenta") },
                supportingContent = { Text(connection?.let { "${it.user} · ${it.server.removePrefix("https://")}" }.orEmpty()) },
                modifier = Modifier.clickable { nav.go(Screen.Sync) },
            )
        }
        if (sync.crmAvailable == false) {
            item {
                Text(
                    "El servidor no tiene activado el CRM (o es una versión sin registro de cambios), así que la app muestra solo los contactos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
    }
}

/** All the pets of the book, with their people (Monica keeps pets too). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetsScreen(ocrm: Ocrm, nav: Navigator, modifier: Modifier) {
    val book by ocrm.book.collectAsState()
    val data = load(ocrm, book, initial = null) {
        val contacts = ocrm.contactList()
        ocrm.itemsOfKind(Kind.PET).sortedBy { it.data.string("name")?.lowercase() } to contacts.associateBy { it.uid }
    } ?: return
    val (pets, people) = data
    var editing by remember { mutableStateOf<Item?>(null) }
    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Mascotas") }, navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } })
        if (pets.isEmpty()) EmptyState("Sin mascotas", "Añádelas desde la ficha de su persona con «Registrar».")
        LazyColumn {
            items(pets, key = { it.localId }) { p ->
                val owner = people[p.contact]
                val died = p.data.obj("died") != null
                ListItem(
                    headlineContent = { Text(p.data.string("name").orEmpty() + if (died) " †" else "") },
                    supportingContent = { Text(listOfNotNull(speciesLabel(p.data.string("species")), p.data.string("breed")?.ifBlank { null }, owner?.name).joinToString(" · ")) },
                    leadingContent = { Avatar(p.data.string("name").orEmpty(), "pet" + p.localId, 40.dp) },
                    modifier = Modifier.clickable { editing = p },
                )
            }
        }
    }
    editing?.let { p ->
        ItemForm(Kind.PET, p, onDismiss = { editing = null }, onDelete = { ocrm.remove(p.localId); editing = null }) {
            ocrm.edit(p.localId, it); editing = null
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
    var lock by remember { mutableStateOf(platform.lockEnabled) }
    val now = ocrm.nowSeconds()

    Column(modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Sincronización") }, navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") } })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val state = when {
                sync.running -> "Sincronizando…"
                sync.error == "unauthorized" -> "El servidor ya no acepta el token (¿lo revocaste?). Desconecta y vuelve a conectar con un código nuevo."
                sync.error != null -> "Error del servidor (${sync.error}). Se reintentará."
                sync.offline -> "Sin conexión. Los cambios se guardan aquí y se envían al volver la red."
                sync.lastSyncAt != null -> "Al día · última sincronización ${ago(sync.lastSyncAt!!, now)}"
                else -> "Aún no se ha sincronizado."
            }
            Text(state, style = MaterialTheme.typography.bodyLarge)
            Text(plural(sync.pending.toInt(), "cambio pendiente de enviar", "cambios pendientes de enviar"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (sync.conflicts > 0) Text(plural(sync.conflicts, "contacto con conflicto: ábrelo para elegir versión", "contactos con conflicto: ábrelos para elegir versión"), color = MaterialTheme.colorScheme.tertiary)
            if (sync.rejected > 0) Text(plural(sync.rejected, "cambio rechazado por el servidor", "cambios rechazados por el servidor"), color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !sync.running, onClick = {
                    scope.launch {
                        val r = ocrm.syncNow()
                        notify(if (r.offline) "Sin conexión" else if (r.error != null) "No se pudo sincronizar" else "Sincronizado")
                    }
                }) {
                    if (sync.running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Sincronizar ahora")
                }
            }
            HorizontalDivider()
            connection?.let { c ->
                ListItem(overlineContent = { Text("Servidor") }, headlineContent = { Text(c.server) })
                ListItem(overlineContent = { Text("Usuario") }, headlineContent = { Text(c.user) })
                c.expires?.let { ListItem(overlineContent = { Text("El token caduca") }, headlineContent = { Text(it.substringBefore('T')) }) }
            }
            if (platform.canLock) {
                ListItem(
                    headlineContent = { Text("Bloquear con huella o PIN") },
                    supportingContent = { Text("Pide desbloquear al abrir la app.") },
                    trailingContent = { Switch(checked = lock, onCheckedChange = { lock = it; platform.lockEnabled = it }) },
                )
            }
            HorizontalDivider()
            OutlinedButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Desconectar y borrar los datos de este teléfono", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("¿Desconectar?") },
            text = {
                Text(
                    "Se borrará la copia local y el token de este teléfono." +
                        (if (sync.pending > 0) " Hay ${plural(sync.pending.toInt(), "cambio", "cambios")} sin enviar que se perderán." else "") +
                        " Para invalidar el token también en el servidor, revócalo en la web (Ajustes → Conectar la app móvil).",
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; ocrm.disconnect() }) { Text("Desconectar", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } },
        )
    }
}
