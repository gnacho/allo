package dev.ocrm.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ocrm.data.Ocrm
import dev.ocrm.data.SqlStore

@Composable
fun PeopleScreen(ocrm: Ocrm, nav: Navigator, notify: (String) -> Unit, modifier: Modifier) {
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    val rows = load(ocrm, query, initial = emptyList<Ocrm.ContactRow>()) { ocrm.contactList(query) }

    Box(modifier.fillMaxSize()) {
        Column {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                placeholder = { Text("Buscar personas, teléfonos, correos…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
            if (rows.isEmpty()) {
                EmptyState(
                    if (query.isBlank()) "Aún no hay contactos" else "Nadie coincide con «$query»",
                    if (query.isBlank()) "Añade uno con el botón + o espera a la primera sincronización." else "Prueba con otra parte del nombre, un teléfono o un correo.",
                )
            }
            LazyColumn {
                var lastLetter = ""
                for (c in rows) {
                    // Grouped by the same accent-folded key the list is sorted by, so "Álvaro"
                    // sits under A and no header repeats.
                    val letter = SqlStore.sortKey(c.name).take(1).uppercase()
                    if (query.isBlank() && letter != lastLetter) {
                        lastLetter = letter
                        item(key = "h$letter") {
                            Text(letter, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 20.dp, top = 12.dp))
                        }
                    }
                    item(key = c.href) {
                        ListItem(
                            headlineContent = { Text(c.name.ifBlank { "Sin nombre" }) },
                            supportingContent = {
                                val sub = listOfNotNull(c.card.organization, c.card.phones.firstOrNull() ?: c.card.emails.firstOrNull()).joinToString(" · ")
                                if (sub.isNotEmpty()) Text(sub)
                            },
                            leadingContent = { Avatar(c.name, c.uid) },
                            trailingContent = {
                                when {
                                    c.conflict -> Icon(Icons.Filled.Warning, "Conflicto", tint = MaterialTheme.colorScheme.tertiary)
                                    c.favorite -> Icon(Icons.Filled.Star, "Favorito", tint = MaterialTheme.colorScheme.primary)
                                }
                            },
                            modifier = Modifier.clickable { nav.go(Screen.Contact(c.href)) },
                        )
                    }
                }
            }
        }
        FloatingActionButton(onClick = { adding = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            Icon(Icons.Filled.Add, "Nuevo contacto")
        }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Nuevo contacto") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre y apellidos") }, singleLine = true)
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val c = ocrm.newContact(name.trim())
                    adding = false
                    notify("Contacto creado")
                    nav.go(Screen.Contact(c.href))
                }) { Text("Crear") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancelar") } },
        )
    }
}
