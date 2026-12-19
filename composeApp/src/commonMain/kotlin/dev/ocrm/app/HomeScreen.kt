package dev.ocrm.app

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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ocrm.core.Feed
import dev.ocrm.core.Kind
import dev.ocrm.data.Ocrm

private const val STALE_DAYS = 60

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
)

/** "Inicio": a summary, as Monica's dashboard. Reminders have their own tab. */
@Composable
fun HomeScreen(ocrm: Ocrm, nav: Navigator, modifier: Modifier) {
    val sync by ocrm.sync.collectAsState()
    val book by ocrm.book.collectAsState()
    val data = load(ocrm, book, initial = null) {
        val contacts = ocrm.contactList()
        val items = ocrm.allItems()
        val people = contacts.map { Feed.Person(it.uid, it.name) }
        val today = ocrm.today()
        HomeData(
            people = contacts.size,
            reminders = items.count { it.kind == Kind.REMINDER && Feed.nextAt(it)?.let { d -> d.toEpochDay() - today.toEpochDay() <= 30 } == true },
            tasks = items.count { it.kind == Kind.TASK && it.data.long("completed_at") == null },
            attention = Feed.attention(items, people, today, ocrm.nowSeconds(), STALE_DAYS),
            timeline = Feed.timeline(items).map { (y, e) -> y to e.take(20) }.take(3),
            favorites = ocrm.favorites(),
            recents = ocrm.recents(),
            hrefByUid = contacts.associate { it.uid to it.href },
            names = contacts.associate { it.uid to it.name },
        )
    }
    if (data == null) return
    val now = ocrm.nowSeconds()

    LazyColumn(modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(20.dp, 24.dp, 20.dp, 8.dp)) {
                Text("Inicio", style = MaterialTheme.typography.headlineMedium)
                val status = when {
                    sync.running -> "Sincronizando…"
                    sync.offline -> "Sin conexión · ${plural(sync.pending.toInt(), "cambio pendiente", "cambios pendientes")}"
                    sync.pending > 0 -> plural(sync.pending.toInt(), "cambio pendiente", "cambios pendientes")
                    sync.lastSyncAt != null -> "Sincronizado ${ago(sync.lastSyncAt!!, now)}"
                    else -> ""
                }
                if (status.isNotEmpty()) {
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { nav.go(Screen.Sync) })
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Kpi("Personas", data.people) { nav.tab(Screen.People) }
                Kpi("Recordatorios · 30 días", data.reminders) { nav.tab(Screen.Reminders) }
                Kpi("Tareas abiertas", data.tasks) {}
            }
        }
        if (data.favorites.isNotEmpty() || data.recents.isNotEmpty()) {
            item { SectionTitle(if (data.favorites.isNotEmpty()) "Favoritos" else "Vistos recientemente") }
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
        if (sync.crmAvailable != false) {
            item { SectionTitle("Requiere atención") }
            if (data.attention.isEmpty()) {
                item { EmptyState("Todo al día", "No hay recordatorios ni tareas para esta semana.") }
            }
            items(data.attention) { a ->
                val (uid, title, sub) = when (a) {
                    is Feed.Attention.Reminder -> Triple(a.item.contact, a.item.data.string("label") ?: "Recordatorio", countdown(a.days))
                    is Feed.Attention.Task -> Triple(a.item.contact, a.item.data.string("title") ?: "Tarea", "Tarea · ${countdown(a.days)}")
                    is Feed.Attention.Stale -> Triple(a.person.uid, "Hace tiempo que no hablas con ${a.person.name.ifBlank { "esta persona" }}", "Último contacto hace ${a.days} días")
                }
                val name = data.names[uid].orEmpty()
                ListItem(
                    headlineContent = { Text(title) },
                    supportingContent = { Text(if (a is Feed.Attention.Stale || name.isEmpty()) sub else "$name · $sub") },
                    leadingContent = { Avatar(name.ifEmpty { "?" }, uid ?: "?") },
                    modifier = Modifier.clickable { data.hrefByUid[uid]?.let { nav.go(Screen.Contact(it)) } },
                )
            }
            item { SectionTitle("Tu cronología") }
            if (data.timeline.isEmpty()) {
                item { EmptyState("Aún no hay nada", "Lo que registres en una ficha (llamadas, notas, regalos…) aparecerá aquí.") }
            }
            for ((year, entries) in data.timeline) {
                item { Text("$year", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 8.dp)) }
                items(entries) { e ->
                    val name = data.names[e.item.contact].orEmpty()
                    ListItem(
                        headlineContent = { Text(itemTitle(e.item), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(listOf(name, kindLabel(e.item.kind), ago(e.at, now)).filter { it.isNotEmpty() }.joinToString(" · ")) },
                        leadingContent = { Avatar(name.ifEmpty { "?" }, e.item.contact ?: "?", 36.dp) },
                        modifier = Modifier.clickable { data.hrefByUid[e.item.contact]?.let { nav.go(Screen.Contact(it)) } },
                    )
                }
            }
        }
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
