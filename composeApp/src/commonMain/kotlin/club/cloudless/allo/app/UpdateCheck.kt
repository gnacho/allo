package club.cloudless.allo.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Updates
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * What a platform does to bring a newer version of the app in (#333).
 *
 * Only Android has one: the desktop target is for working on the screens and
 * is built from source, so there is nothing for it to download.
 */
interface Updater {
    /**
     * Whether a release can replace this build. A debug build is signed with
     * the debug key and Android refuses a release over it, so it is pointed
     * at the release page instead of being offered a download that fails.
     */
    val installsInPlace: Boolean get() = true

    /** Asks GitHub whether a release newer than this build is out. */
    suspend fun check(): Updates.Check

    /** Whether the system lets this app hand an APK to the installer yet. */
    fun allowedToInstall(): Boolean

    /** Opens the system setting where installing from this app is allowed. */
    fun openInstallSettings()

    /**
     * Downloads [release]'s APK and keeps it only if it matches the digest
     * the release published. [progress] is told the bytes so far and the
     * total, 0 when unknown.
     */
    suspend fun download(release: Updates.Release, progress: (Long, Long) -> Unit): Downloaded

    /** Hands the APK [download] kept for [release] to the system installer. */
    fun install(release: Updates.Release): Boolean

    /** Opens [url] in the browser, for a release that cannot be installed from here. */
    fun open(url: String): Boolean
}

/** How a download ended. Each is said differently, because each asks something else of the person. */
enum class Downloaded { DONE, OFFLINE, REFUSED, MISMATCH, FAILED }

private sealed interface Step {
    data object Idle : Step
    data object Checking : Step
    data class Said(val check: Updates.Check) : Step
}

/**
 * "Check for updates", with what the last check said underneath it. Only
 * ever asked for: the app never goes to GitHub on its own.
 */
@Composable
fun UpdateRow(updater: Updater) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step>(Step.Idle) }
    var offered by remember { mutableStateOf<Updates.Release?>(null) }
    val said = when (val s = step) {
        Step.Idle -> null
        Step.Checking -> stringResource(Res.string.update_checking)
        is Step.Said -> when (val c = s.check) {
            is Updates.Check.Newer -> stringResource(Res.string.update_available, c.release.version)
            is Updates.Check.UpToDate -> stringResource(Res.string.update_latest)
            Updates.Check.NoReleases -> stringResource(Res.string.update_no_releases)
            Updates.Check.Offline -> stringResource(Res.string.update_offline)
            Updates.Check.RateLimited -> stringResource(Res.string.update_rate_limited)
            is Updates.Check.Failed -> stringResource(Res.string.update_failed, c.status.toString())
        }
    }
    ListItem(
        headlineContent = { Text(stringResource(Res.string.update_check)) },
        supportingContent = said?.let { { Text(it) } },
        colors = onCard(),
        modifier = Modifier.clickable(enabled = step != Step.Checking) {
            val newer = (step as? Step.Said)?.check as? Updates.Check.Newer
            if (newer != null) {
                offered = newer.release
                return@clickable
            }
            step = Step.Checking
            scope.launch {
                val check = updater.check()
                step = Step.Said(check)
                if (check is Updates.Check.Newer) offered = check.release
            }
        },
    )
    offered?.let { UpdateDialog(updater, it, onClose = { offered = null }) }
}

@Composable
private fun UpdateDialog(updater: Updater, release: Updates.Release, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var fraction by remember { mutableStateOf<Float?>(null) }
    var outcome by remember { mutableStateOf<Downloaded?>(null) }
    var askPermission by remember { mutableStateOf(false) }
    val downloading = job != null
    val installable = updater.installsInPlace && Updates.installable(release.apk)

    fun start() {
        if (!updater.allowedToInstall()) {
            askPermission = true
            return
        }
        outcome = null
        fraction = 0f
        job = scope.launch {
            val result = try {
                updater.download(release) { done, total ->
                    fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
                }
            } finally {
                job = null
            }
            outcome = result
            if (result == Downloaded.DONE) {
                if (updater.install(release)) onClose() else outcome = Downloaded.FAILED
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!downloading) onClose() },
        title = { Text(stringResource(Res.string.update_title, release.version)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // The notes as written, which may be long: they scroll inside
                // the dialog so the buttons stay on screen.
                Text(
                    release.notes.trim().ifEmpty { stringResource(Res.string.update_no_notes) },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                )
                if (!installable) {
                    Text(
                        stringResource(if (updater.installsInPlace) Res.string.update_page_only else Res.string.update_debug_build),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                if (downloading) {
                    Text(stringResource(Res.string.update_downloading), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 16.dp))
                    val f = fraction
                    if (f != null) {
                        LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                }
                outcome?.takeIf { it != Downloaded.DONE }?.let {
                    Text(
                        stringResource(
                            when (it) {
                                Downloaded.OFFLINE -> Res.string.update_download_offline
                                Downloaded.REFUSED -> Res.string.update_download_refused
                                Downloaded.MISMATCH -> Res.string.update_download_mismatch
                                else -> Res.string.update_download_failed
                            },
                        ),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            when {
                downloading -> TextButton(onClick = { job?.cancel() }) { Text(stringResource(Res.string.action_cancel)) }
                installable -> TextButton(onClick = ::start) { Text(stringResource(Res.string.update_install)) }
                else -> TextButton(onClick = { if (updater.open(release.url.ifBlank { Updates.RELEASES_PAGE })) onClose() }) {
                    Text(stringResource(Res.string.update_open_page))
                }
            }
        },
        dismissButton = {
            if (!downloading) TextButton(onClick = onClose) { Text(stringResource(Res.string.update_later)) }
        },
    )

    if (askPermission) {
        AlertDialog(
            onDismissRequest = { askPermission = false },
            title = { Text(stringResource(Res.string.update_permission_title)) },
            text = { Text(stringResource(Res.string.update_permission_body)) },
            confirmButton = {
                TextButton(onClick = { askPermission = false; updater.openInstallSettings() }) {
                    Text(stringResource(Res.string.update_permission_open))
                }
            },
            dismissButton = { TextButton(onClick = { askPermission = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }
}
