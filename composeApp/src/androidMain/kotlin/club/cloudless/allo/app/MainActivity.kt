package club.cloudless.allo.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Share
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.core.Import
import club.cloudless.allo.core.Palette
import club.cloudless.allo.data.AndroidPlatform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

class MainActivity : FragmentActivity() {
    /** Key the saved back stack is written under. */
    private val STATE_STACK = "nav.stack"

    private val nav = Navigator()
    private var unlocked by mutableStateOf(false)

    /** Said once, after a lock this phone can no longer ask for was switched
     *  off on its owner's behalf (#284). */
    private var lockDropped by mutableStateOf(false)
    private var incomingCode by mutableStateOf<String?>(null)
    private var onScanned: ((String) -> Unit)? = null

    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringExtra(ScanActivity.EXTRA_CODE)?.let { code -> onScanned?.invoke(code) }
        onScanned = null
    }

    private val actions = object : PlatformActions {
        override val appVersion: String = BuildConfig.VERSION_NAME
        override val updater: Updater? by lazy { appUpdater(applicationContext) }
        override val canScan = true
        override fun scan(onCode: (String) -> Unit) {
            onScanned = onCode
            scanLauncher.launch(Intent(this@MainActivity, ScanActivity::class.java))
        }
        override fun dial(number: String) = open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
        override fun message(number: String) = open(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))))
        override fun email(address: String) = open(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(address))))
        override val canLock: Boolean
            get() = BiometricManager.from(this@MainActivity).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
        override var lockEnabled: Boolean
            get() = settings.lockEnabled
            set(v) {
                settings.lockEnabled = v
                // The widget shows nothing while the app is locked (#335), so
                // switching the lock on has to reach it, and so does a backup
                // restored with the lock in it - which comes through here too.
                TodayWidgets.changed(this@MainActivity)
            }

        override val canHideScreen = true
        override var hideScreen: Boolean
            get() = prefs().getBoolean("hide_screen", false)
            set(v) {
                prefs().edit().putBoolean("hide_screen", v).apply()
                // Now, not at the next launch: somebody who has just switched
                // it on is about to check the recents screen.
                applyHideScreen(v)
            }

        override var accentName: String
            get() = prefs().getString("accent", null) ?: Palette.Accent.DEFAULT.name
            set(v) { prefs().edit().putString("accent", v).apply() }

        override val canNotify = true
        override val notifyAllowed: Boolean
            get() = Notifications.allowed(this@MainActivity)
        override var notifyEnabled: Boolean
            get() = settings.notifyEnabled
            set(v) {
                settings.notifyEnabled = v
                // Switching it on has to take effect now, not at the next run
                // of a job that was cancelled when it was switched off.
                if (v) ReminderWorker.schedule(this@MainActivity) else ReminderWorker.cancel(this@MainActivity)
            }
        override var notifyHour: Int
            get() = settings.notifyHour
            set(v) {
                settings.notifyHour = v
                if (settings.notifyEnabled) ReminderWorker.schedule(this@MainActivity)
            }

        override var digestWeekday: Int
            get() = settings.digestWeekday
            set(v) { settings.digestWeekday = v }

        override fun askNotify() = requestNotifications()

        // A call is the one thing this app can know about without being
        // opened, so it is also the one thing it has to be told to watch.
        override val canWatchCalls = true
        override val permissionEpoch: Int
            get() = permissionsAnswered

        override val callsAllowed: Boolean
            get() = CallWatch.allowed(this@MainActivity)
        override var callsEnabled: Boolean
            get() = settings.callsEnabled
            set(v) {
                settings.callsEnabled = v
                // Switching it on must not offer to write down whatever call
                // happened before it was switched on.
                if (v) settings.lastCallAt = System.currentTimeMillis() / 1000
            }

        override fun askCalls() {
            callPermissions.launch(CallWatch.PERMISSIONS)
        }

        // The promise the sync screen makes while offline, handed to the one
        // thing that can keep it: the system (#310).
        override fun syncWhenOnline() = SyncWorker.whenOnline(this@MainActivity)

        override val canSaveFile = true

        override fun saveText(name: String, content: String, mime: String, onResult: (Boolean) -> Unit) {
            pendingSave = content to onResult
            // The system picker, so the file lands wherever this person keeps
            // their own backups - including a cloud folder or an SD card -
            // instead of somewhere inside this app that a reinstall deletes.
            //
            // Two launchers because the type is fixed in the contract's
            // constructor, not at launch: asked to write a .json as
            // text/markdown, the picker renames it.
            if (mime == "application/json") saveJson.launch(name) else saveFile.launch(name)
        }

        override val canReadFile = true

        override fun readTextFile(mime: String, onResult: (String?) -> Unit) {
            pendingRead = onResult
            // Read-only and one file: this asks for a backup to restore, not
            // for standing access to a folder.
            openFile.launch(arrayOf(mime, "text/plain", "*/*"))
        }

        override val canMirrorContacts = true

        /**
         * Both of them, and the reading one is not an oversight.
         *
         * Measured: granting only WRITE_CONTACTS leaves READ_CONTACTS denied,
         * and the first thing the mirror does is read back what it wrote last
         * time, so the sync failed with a SecurityException on its own rows.
         * Permissions in a group have not been granted together since
         * Android 6; the dialog mentioning "contacts" covers both and asks
         * once.
         *
         * That first measurement is about `pm grant` and nothing asking at
         * runtime. Measured again while writing #224: with WRITE_CONTACTS
         * granted, revoking only READ_CONTACTS and relaunching got it back as
         * `granted=true` with no dialog shown at all, because the system
         * grants a permission whose group already has one without asking. So
         * the two are not independent either, and asking for both at once is
         * the honest shape of a single dialog rather than a way of sneaking a
         * second permission into it.
         */
        override val mirrorAllowed: Boolean
            get() = MIRROR_PERMISSIONS.all {
                ContextCompat.checkSelfPermission(this@MainActivity, it) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            }

        /**
         * Switching the mirror on creates the account and asks for a first
         * sync; switching it off removes the account, which is what takes the
         * rows away - the system does that, not this app, so it happens even
         * if the app is uninstalled in between.
         *
         * The permission is asked for here rather than at the first sync: a
         * dialog that appears while somebody is somewhere else in the app,
         * about a thing they switched on minutes ago, is a dialog nobody
         * connects to anything.
         */
        override var mirrorContacts: Boolean
            get() = settings.mirrorEnabled
            set(v) {
                settings.mirrorEnabled = v
                if (v) {
                    if (!mirrorAllowed) {
                        mirrorPermission.launch(MIRROR_PERMISSIONS)
                    } else {
                        MirrorAccount.enable(this@MainActivity)
                        MirrorAccount.syncNow(this@MainActivity)
                    }
                } else {
                    MirrorAccount.disable(this@MainActivity)
                }
            }

        /**
         * Asked for again, from the notice that appears when the mirror is on
         * and the system is refusing it (#176). The same launcher as switching
         * it on uses, so a grant lands in the same place and creates the
         * account.
         */
        override fun askMirror() {
            if (!mirrorAllowed) mirrorPermission.launch(MIRROR_PERMISSIONS)
        }

        override val canImportContacts = true

        override fun readSystemContacts(onResult: (List<Import.Person>?) -> Unit) {
            if (ContextCompat.checkSelfPermission(this@MainActivity, android.Manifest.permission.READ_CONTACTS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                readContacts(onResult)
            } else {
                pendingContacts = onResult
                contactsPermission.launch(android.Manifest.permission.READ_CONTACTS)
            }
        }
    }

    /** Both at once: without the second the briefing would know a call is
     *  happening and not who from, which is worse than not asking. */
    private val callPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    private var pendingSave: Pair<String, (Boolean) -> Unit>? = null

    /**
     * `text/markdown` so a file manager offers to open it as text. The picker
     * returns null when somebody backs out, which is answered honestly rather
     * than reported as a success.
     */
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        writeSaved(uri)
    }

    private val saveJson = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        writeSaved(uri)
    }

    private fun writeSaved(uri: android.net.Uri?) {
        val (content, onResult) = pendingSave ?: return
        pendingSave = null
        if (uri == null) {
            onResult(false)
            return
        }
        onResult(
            runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(content.encodeToByteArray()) } ?: error("no stream")
            }.isSuccess
        )
    }

    private var pendingRead: ((String?) -> Unit)? = null

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val onResult = pendingRead ?: return@registerForActivityResult
        pendingRead = null
        // Null for both "nothing was chosen" and "it could not be read": the
        // screen says the same thing either way, and the difference is between
        // a cancelled picker and an unreadable file rather than between two
        // different things to do about it.
        onResult(
            uri?.let {
                runCatching { contentResolver.openInputStream(it)?.use { s -> s.readBytes().decodeToString() } }.getOrNull()
            }
        )
    }

    private var pendingContacts: ((List<Import.Person>?) -> Unit)? = null

    private val contactsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val waiting = pendingContacts
        pendingContacts = null
        if (granted) readContacts(waiting ?: return@registerForActivityResult) else waiting?.invoke(null)
    }

    /** Off the main thread: an address book of a few hundred people is a few
     *  thousand rows of a content provider. */
    private fun readContacts(onResult: (List<Import.Person>?) -> Unit) {
        lifecycleScope.launch {
            val people = withContext(Dispatchers.IO) {
                runCatching { SystemContacts.read(this@MainActivity) }.getOrNull()
            }
            onResult(people)
        }
    }

    private val settings by lazy { Settings(this) }

    /**
     * Counts the times the system may have changed its mind about a
     * permission, so that a screen saying "the system is refusing this" stops
     * saying it as soon as it is not true (#178).
     *
     * Bumped on resume rather than only in the launchers' answers, because the
     * other way somebody grants a permission is the system settings, and
     * coming back from there is not an answer to anything this app asked.
     */
    private var permissionsAnswered by mutableStateOf(0)

    /** Reading is how the mirror knows what it already wrote. */
    private val MIRROR_PERMISSIONS = arrayOf(
        android.Manifest.permission.READ_CONTACTS,
        android.Manifest.permission.WRITE_CONTACTS,
    )

    /**
     * Refused, and the setting goes back off by itself.
     *
     * A switch left on that cannot do anything is how somebody concludes the
     * app is broken, and it would also mean asking again every launch.
     */
    private val mirrorPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) {
            MirrorAccount.enable(this)
            MirrorAccount.syncNow(this)
        } else {
            settings.mirrorEnabled = false
        }
    }

    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Either answer is final enough: Android stops showing the dialog after
        // two refusals, and the settings screen says so when it is blocked.
        settings.notifyAsked = true
    }

    /** Android 13 and later need asking; before that the manifest is enough. */
    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        settings.notifyAsked = true
        notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun prefs() = getSharedPreferences("allo.settings", Context.MODE_PRIVATE)

    /**
     * Starts [i], and says whether anything was there to start (#196).
     *
     * Measured with the mail app disabled: `startActivity` throws
     * `ActivityNotFoundException`, the system logs `result code=-91`, and
     * before this the catch was the end of it - the button did nothing and
     * said nothing. The answer goes back to the screen, which is where
     * somebody can be told.
     */
    private fun open(i: Intent): Boolean = runCatching { startActivity(i) }.isSuccess

    /**
     * Leaving the app is when the address book is brought up to date.
     *
     * Here rather than after every edit because the app works with no server
     * at all: a card added offline would otherwise wait for a sync that never
     * comes. Cheap to ask for even when nothing changed - the adapter
     * compares fingerprints and writes nothing - and the system is what
     * decides whether to actually run it.
     */
    override fun onStop() {
        super.onStop()
        if (actions.mirrorContacts) MirrorAccount.syncNow(this)
    }

    /**
     * Asking the permissions again, because somebody may have been in the
     * system settings while this was in the background (#178).
     *
     * A count rather than reading the permissions here: what the screens want
     * is a reason to look again, and the looking is theirs - this activity
     * does not know which of them are on screen.
     */
    override fun onResume() {
        super.onResume()
        permissionsAnswered++
    }
    /**
     * Keeps the back stack across a configuration change.
     *
     * [Navigator] is a property of this activity, and Android throws the
     * activity away and builds a new one whenever the configuration changes:
     * rotating the phone, light to dark, a font size changed in the system
     * settings. Rebuilt, the stack starts at `Home`, so whatever was open was
     * lost without a word, together with anything half typed on it. Measured
     * before fixing: a contact's card open, phone turned, home screen.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_STACK, ScreenState.write(nav.stack))
    }

    /**
     * FLAG_SECURE on the window (#340): screenshots and screen recordings are
     * refused or come out black, and the recents screen shows no picture of
     * the app. Compose dialogs inherit it from this window, so a sheet open
     * on top is covered too.
     */
    private fun applyHideScreen(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Before anything is drawn, so the first frame is not the one the
        // recents screen keeps.
        applyHideScreen(actions.hideScreen)
        val ocrm = AndroidPlatform.ocrm(this, BuildConfig.ALLOW_HTTP)
        SyncWorker.schedule(this)
        TodayWidgets.watch(this, ocrm)
        if (settings.notifyEnabled) ReminderWorker.schedule(this)
        // Asked on the first run rather than buried in settings, because a
        // reminder app that never asked is a reminder app that never reminds.
        // Once only: after that it is the switch in settings that asks.
        if (settings.notifyEnabled && !settings.notifyAsked && !Notifications.allowed(this)) requestNotifications()
        // Either this activity is being rebuilt, and the stack it had goes
        // back exactly as it was, or it is being started, and the intent that
        // started it is read. Never both: the intent that opened a screen
        // belongs to the activity that already acted on it, and reading it
        // again on a rotation pushes that screen a second time. Measured: a
        // pairing link, phone turned, and the pairing screen was on the stack
        // twice - two presses of back to leave what was opened once.
        val saved = savedInstanceState?.getString(STATE_STACK)
        if (saved != null) {
            nav.restore(ScreenState.read(saved))
        } else {
            incomingCode = codeFrom(intent)
            openScreen(intent)
        }
        unlocked = !actions.lockEnabled

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!nav.back()) finish()
            }
        })

        setContent {
            if (unlocked) {
                App(ocrm, actions, nav, incomingCode)
                // Said over whatever opened, because the only other place to
                // say it is the switch, and the switch is not on the screen
                // when `canLock` is false - which is the state being reported.
                if (lockDropped) {
                    OcrmTheme(Palette.Accent.of(actions.accentName)) {
                        AlertDialog(
                            onDismissRequest = { lockDropped = false },
                            title = { Text(stringResource(Res.string.lock_dropped_title)) },
                            text = { Text(stringResource(Res.string.lock_dropped)) },
                            confirmButton = {
                                TextButton(onClick = { lockDropped = false }) {
                                    Text(stringResource(Res.string.action_ok))
                                }
                            },
                        )
                    }
                }
            } else {
                // Before anything is unlocked there is nothing to read a
                // choice from but the preferences, so this reads them: the
                // one screen that would otherwise flash the wrong colour.
                OcrmTheme(Palette.Accent.of(actions.accentName)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Button(onClick = ::unlock) { Text(stringResource(Res.string.action_unlock)) }
                    }
                }
            }
        }
        if (!unlocked) unlock()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        codeFrom(intent)?.let { incomingCode = it }
        openScreen(intent)
    }

    /** A notification was tapped, or text was shared: show the screen it is
     *  for. Pushed onto the stack from here rather than watched for from
     *  inside the app, because the same text shared twice is the same value
     *  twice, and a screen that only opens when the value *changes* loses the
     *  second one in silence. Measured: sharing one link, filing it, and
     *  sharing it again opened the app on the home screen with nothing said.
     *
     *  Before the lock rather than after it on purpose: nothing is drawn until
     *  the lock opens, so this only decides what is waiting underneath. */
    private fun openScreen(i: Intent?) {
        val screen = i?.getStringExtra(Notifications.EXTRA_SCREEN)
        val reminders = screen == Notifications.SCREEN_REMINDERS
        val shared = sharedFrom(i)
        if (reminders) nav.go(Screen.Upcoming)
        // The digest is about the home screen's own list, so it goes to the
        // tab rather than stacking a screen on top of whatever was open.
        if (screen == Notifications.SCREEN_HOME) nav.tab(Screen.Home)
        shared?.let { nav.go(Screen.FileShared(it)) }
        // Read once, then forgotten. The activity is recreated on rotation
        // with the intent it was started with, and an intent that is still a
        // share is a share offered for filing a second time - measured, by
        // rotating the phone after filing one, which brought the form back
        // with the same text still in it.
        if (screen != null || shared != null) setIntent(Intent(Intent.ACTION_MAIN))
    }

    /** An `ocrm1:` code opened from a link. What happens to it is decided in
     *  one place, `ConnectionCode.action`, which knows whether the app is
     *  connected already - a link must not be able to swap the account of a
     *  configured app, and that rule is easier to trust when it is written
     *  once and tested, rather than half here and half in the screen. */
    private fun codeFrom(i: Intent?): String? =
        i?.data?.toString()?.takeIf { it.startsWith(ConnectionCode.PREFIX) }

    /**
     * Text another app handed over. Read through `getCharSequenceExtra`
     * rather than `getStringExtra`, because an app that shares styled text
     * puts a `Spanned` in there and `getStringExtra` answers null to that -
     * silently, which would look like an empty share.
     */
    private fun sharedFrom(i: Intent?): Share.Text? {
        if (i?.action != Intent.ACTION_SEND) return null
        return Share.read(
            i.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString(),
            i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
        )
    }

    private fun unlock() {
        // Asked before asking: a phone with nothing to ask for answers the
        // prompt with an error, and the error used to go nowhere, leaving a
        // button that could not succeed in front of everything somebody had
        // written (#284). Checked here as well as in the callback because this
        // is the deterministic half - the callback covers a credential removed
        // while the prompt is up.
        if (!actions.canLock) return openWithoutTheLock()
        lifecycleScope.launch {
            val title = getString(Res.string.unlock_title)
            val prompt = BiometricPrompt(this@MainActivity, ContextCompat.getMainExecutor(this@MainActivity), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    unlocked = true
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // Only the failures that mean the phone cannot ask at all.
                    // A dismissed prompt or a sensor lockout leaves the button
                    // where it is, which is what the button is for.
                    if (Lock.phoneCannotAsk(errorCode)) openWithoutTheLock()
                }
            })
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
                    .build(),
            )
        }
    }

    /**
     * Opens, and stops asking (#284).
     *
     * The preference is turned off as well as honoured once: leaving it `true`
     * would shut the app again on the next launch, and the switch to turn it
     * off is behind `canLock`, which is false in exactly this state. Somebody
     * who puts a PIN back can switch it on again, on a screen that will have
     * the row.
     */
    private fun openWithoutTheLock() {
        actions.lockEnabled = false
        lockDropped = true
        unlocked = true
    }
}
