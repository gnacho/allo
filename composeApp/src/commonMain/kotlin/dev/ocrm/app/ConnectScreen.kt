package dev.ocrm.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.ocrm.core.CodeResult
import dev.ocrm.data.Ocrm
import kotlinx.coroutines.launch

/**
 * First run: the person pastes or scans the code from the web app
 * (Ajustes → Conectar la app móvil). Nothing is stored until the server has
 * accepted the token.
 */
@Composable
fun ConnectScreen(ocrm: Ocrm, platform: PlatformActions, incomingCode: String?) {
    var code by remember { mutableStateOf(incomingCode.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun submit() {
        busy = true
        error = null
        scope.launch {
            val r = ocrm.connect(code)
            busy = false
            error = when (r) {
                Ocrm.ConnectResult.Ok -> null
                is Ocrm.ConnectResult.BadCode -> when (r.reason) {
                    CodeResult.Reason.NOT_A_CODE, CodeResult.Reason.UNREADABLE -> "Eso no es un código de conexión. Cópialo entero desde Ajustes en la web."
                    CodeResult.Reason.UNSUPPORTED_VERSION -> "El código es de una versión más nueva. Actualiza la app."
                    CodeResult.Reason.INCOMPLETE -> "Al código le falta información. Genera uno nuevo."
                    CodeResult.Reason.INSECURE_SERVER -> "El servidor no usa https, así que la app no enviará el token."
                }
                Ocrm.ConnectResult.Unauthorized -> "El servidor no acepta este token. Puede que esté revocado o caducado: genera uno nuevo."
                Ocrm.ConnectResult.Unreachable -> "No se pudo contactar con el servidor. Revisa la conexión e inténtalo de nuevo."
                Ocrm.ConnectResult.NoBooks -> "El código no incluye ninguna libreta de direcciones."
            }
        }
    }

    // A code that arrived by link connects straight away.
    LaunchedEffect(incomingCode) { if (!incomingCode.isNullOrBlank()) submit() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(48.dp))
            Text("Conecta con tu OpenCloud", style = MaterialTheme.typography.headlineMedium)
            Text(
                "La app funciona sin conexión y se sincroniza con tus contactos de OpenCloud cuando hay red. " +
                    "En la web, abre Contactos → Ajustes → Conectar la app móvil y escanea el código QR o pega el código.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (platform.canScan) {
                Button(onClick = { platform.scan { code = it; submit() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Escanear código QR")
                }
            }
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.trim() },
                label = { Text("Código de conexión") },
                placeholder = { Text("ocrm1:…") },
                singleLine = true,
                // It carries a credential: never shown in full on screen.
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = ::submit, enabled = !busy && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Conectar")
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text(
                "El token solo da acceso a tus contactos y al CRM. Puedes revocarlo cuando quieras desde la web.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
