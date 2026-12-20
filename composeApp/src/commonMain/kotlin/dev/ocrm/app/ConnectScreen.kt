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
import dev.ocrm.app.resources.*
import dev.ocrm.core.CodeResult
import dev.ocrm.data.Ocrm
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * First run: the person pastes or scans the code from the web app
 * (Ajustes → Conectar la app móvil). Nothing is stored until the server has
 * accepted the token.
 */
@Composable
fun ConnectScreen(ocrm: Ocrm, platform: PlatformActions, incomingCode: String?) {
    var code by remember { mutableStateOf(incomingCode.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<StringResource?>(null) }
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
                    CodeResult.Reason.NOT_A_CODE, CodeResult.Reason.UNREADABLE -> Res.string.connect_error_not_a_code
                    CodeResult.Reason.UNSUPPORTED_VERSION -> Res.string.connect_error_newer
                    CodeResult.Reason.INCOMPLETE -> Res.string.connect_error_incomplete
                    CodeResult.Reason.INSECURE_SERVER -> Res.string.connect_error_insecure
                }
                Ocrm.ConnectResult.Unauthorized -> Res.string.connect_error_unauthorized
                Ocrm.ConnectResult.Unreachable -> Res.string.connect_error_unreachable
                Ocrm.ConnectResult.NoBooks -> Res.string.connect_error_no_books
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
            Text(stringResource(Res.string.connect_title), style = MaterialTheme.typography.headlineMedium)
            Text(
                stringResource(Res.string.connect_intro),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (platform.canScan) {
                Button(onClick = { platform.scan { code = it; submit() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.connect_scan_qr))
                }
            }
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.trim() },
                label = { Text(stringResource(Res.string.connect_code_label)) },
                placeholder = { Text("ocrm1:…") },
                singleLine = true,
                // It carries a credential: never shown in full on screen.
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = ::submit, enabled = !busy && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(Res.string.connect_action))
            }
            error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            Text(
                stringResource(Res.string.connect_token_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
