package club.cloudless.allo.app

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import club.cloudless.allo.core.Share
import club.cloudless.allo.core.Palette
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.CodeAction
import club.cloudless.allo.core.ConnectionCode
import club.cloudless.allo.data.Ocrm
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The screens. Tabs sit at the root of the back stack; the rest stack on top. */
sealed interface Screen {
    data object Home : Screen
    data object People : Screen
    data object Upcoming : Screen
    data object More : Screen
    data class Contact(val href: String) : Screen
    data object Pets : Screen
    data object Tasks : Screen
    data object Journal : Screen
    data object Sync : Screen

    /** What the server refused, which is still here (#138). Reached from the
     *  sync screen, because that is where somebody is told it happened. */
    data object Refused : Screen

    /** The cards whose edit lost to the server, which are still here (#272).
     *  Reached from the sync screen for the reason [Refused] is: that is where
     *  somebody is told it happened, and before this there was nowhere to go
     *  from being told - a conflict in a book that was not the open one was in
     *  no list and carried no icon anywhere. */
    data object Conflicts : Screen

    /** Copying people out of the phone's own address book. */
    data object Import : Screen

    /** Two cards in the open book that may be one person, to merge on
     *  purpose (#338). Reached from More, next to the import that is the
     *  usual way two of them come to exist. */
    data object Duplicates : Screen

    /** Pairing an account from inside the app, once it is already in use.
     *  [code] is filled in when a link brought one, so the field is not empty
     *  in front of somebody who just tapped a link that had the code in it. */
    data class Connect(val code: String? = null) : Screen

    /** Filing text another app shared. The text travels in the screen rather
     *  than in a piece of state the app watches: the same text shared twice is
     *  the same value twice, and watching for a change loses the second one. */
    data class FileShared(val shared: Share.Text) : Screen
}

private data class Tab(val screen: Screen, val label: StringResource, val icon: ImageVector)

private val TABS = listOf(
    Tab(Screen.Home, Res.string.tab_home, AlloIcons.Today),
    Tab(Screen.People, Res.string.tab_contacts, AlloIcons.Person),
    Tab(Screen.Upcoming, Res.string.tab_upcoming, AlloIcons.Calendar),
    Tab(Screen.More, Res.string.tab_more, AlloIcons.More),
)

class Navigator {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()
    fun go(s: Screen) { stack.add(s) }
    fun tab(s: Screen) { stack.clear(); stack.add(s) }
    /**
     * What back should close before it leaves, when a screen is in a mode
     * rather than on a page.
     *
     * A selection is the first of these (#118): on Android back is how people
     * leave a mode, and a back that navigated away instead would throw away
     * both the selection and the place in the list. Set from the screen while
     * the mode is on and cleared when it ends, so an ordinary screen is
     * unaffected.
     */
    var closeFirst: (() -> Boolean)? = null

    /**
     * Somebody whose sheet should open with the form for a new entry on it.
     *
     * Taken once and not part of the screen: the back stack is redrawn when
     * somebody returns to it, and a sheet that remembered would open the form
     * again every time they came back.
     */
    private var logging: String? = null
    fun log(href: String) { logging = href; go(Screen.Contact(href)) }
    fun takeLog(href: String): Boolean = (logging == href).also { if (it) logging = null }

    /** False when there is nothing to go back to (the platform then closes). */
    fun back(): Boolean {
        if (closeFirst?.invoke() == true) return true
        return if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
    }

    /** Puts back a stack that outlived the object, from [ScreenState]. An
     *  empty one is ignored: there would be no `current` to draw. */
    fun restore(screens: List<Screen>) {
        if (screens.isEmpty()) return
        stack.clear()
        stack.addAll(screens)
    }
}

@Composable
fun App(ocrm: Ocrm, platform: PlatformActions, nav: Navigator = remember { Navigator() }, incomingCode: String? = null) {
    val accent = remember(platform) { AccentChoice(Palette.Accent.of(platform.accentName)) { platform.accentName = it.name } }
    // Every circle reads its photo from here rather than being handed one, so
    // the call sites that know only a UID - Today, the call log - get it too.
    CompositionLocalProvider(LocalOcrm provides ocrm) {
        OcrmTheme(accent.current) {
            val connection by ocrm.connection.collectAsState()
            val standalone by ocrm.standalone.collectAsState()
            // The pairing screen is the way in only until there is a way in: an
            // account, or the decision to use the app without one. After that this
            // is a notebook that happens to sync, and a notebook does not ask who
            // you are before opening.
            val action = ConnectionCode.action(incomingCode, connected = connection != null, standalone = standalone)
            if (connection == null && !standalone) {
                ConnectScreen(ocrm, platform, incomingCode, onSkip = ocrm::useWithoutAccount)
                return@OcrmTheme
            }
            // A link arriving while the app is in use without an account: the
            // pairing screen goes on top, with the code already in the field.
            // Keyed on the code so a second link opens it again, and going back
            // does not reopen the one just dismissed.
            LaunchedEffect(incomingCode) {
                if (action == CodeAction.PAIR_FROM_INSIDE) nav.go(Screen.Connect(incomingCode))
            }
            val snackbar = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()
            val notify: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }

            // Sync once when the app opens; the periodic worker does the rest.
            //
            // And if that one attempt found no network, the system is asked to
            // try again when there is one. This effect runs once per composition,
            // so without that the change waited for the hourly worker's turn -
            // measured, eleven minutes online and still unsent (#310).
            LaunchedEffect(Unit) {
                val r = ocrm.syncNow()
                if (askTheSystemForNetwork(r.offline, r.error)) platform.syncWhenOnline()
            }

            val screen = nav.current
            val rootTab = TABS.firstOrNull { it.screen == screen }
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    if (rootTab != null) {
                        NavigationBar {
                            for (t in TABS) {
                                NavigationBarItem(
                                    selected = t.screen == screen,
                                    onClick = { nav.tab(t.screen) },
                                    icon = { Icon(t.icon, contentDescription = null) },
                                    label = { Text(stringResource(t.label)) },
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                val m = Modifier.padding(padding)
                when (screen) {
                    Screen.Home -> HomeScreen(ocrm, nav, platform, notify, m)
                    Screen.People -> PeopleScreen(ocrm, nav, platform, notify, m)
                    Screen.Upcoming -> UpcomingScreen(ocrm, nav, notify, m)
                    Screen.More -> MoreScreen(ocrm, nav, platform, accent, notify, m)
                    is Screen.Contact -> ContactScreen(ocrm, nav, platform, screen.href, notify, m)
                    Screen.Pets -> PetsScreen(ocrm, nav, m)
                    Screen.Tasks -> TasksScreen(ocrm, nav, m)
                    Screen.Journal -> JournalScreen(ocrm, nav, notify, m)
                    Screen.Sync -> SyncScreen(ocrm, nav, platform, notify, m)
                    Screen.Refused -> RefusedScreen(ocrm, nav, notify, m)
                    Screen.Conflicts -> ConflictsScreen(ocrm, nav, m)
                    Screen.Import -> ImportScreen(ocrm, nav, platform, notify, m)
                    Screen.Duplicates -> DuplicatesScreen(ocrm, nav, notify, m)
                    // Connecting after the fact: the same screen, without the
                    // offer to carry on without an account, since the person is
                    // already doing exactly that.
                    is Screen.Connect -> ConnectScreen(ocrm, platform, incomingCode = screen.code, onBack = { nav.back() })
                    is Screen.FileShared -> ShareScreen(ocrm, nav, screen.shared, notify, m)
                }
            }
        }
    }
}
