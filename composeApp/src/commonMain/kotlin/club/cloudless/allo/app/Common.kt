package club.cloudless.allo.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import club.cloudless.allo.core.Import
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.LocalBook
import club.cloudless.allo.core.Names
import club.cloudless.allo.core.Palette
import club.cloudless.allo.data.Ocrm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The palette, as Material sees it. The numbers are in `core/Palette.kt`,
 * where they can be held to a contrast ratio by a test; this only shapes them
 * into the two schemes.
 *
 * `background` is set from `surface` rather than left alone, which it was
 * until now. Material's own default is #FEF7FF, a pink-tinted white nobody
 * here chose, and it is what a Scaffold paints the page with - so the app
 * opened on the window colour from `colors.xml` and then repainted
 * itself a slightly different white a frame later.
 */
private fun Palette.Scheme.light(): ColorScheme = lightColorScheme(
    primary = Color(primary),
    onPrimary = Color(onPrimary),
    primaryContainer = Color(primaryContainer),
    onPrimaryContainer = Color(onPrimaryContainer),
    secondaryContainer = Color(secondaryContainer),
    onSecondaryContainer = Color(onSecondaryContainer),
    tertiary = Color(tertiary),
    surface = Color(surface),
    onSurface = Color(onSurface),
    surfaceVariant = Color(surfaceVariant),
    onSurfaceVariant = Color(onSurfaceVariant),
    // Everything Material raises off the page - sheets, dialogs, menus, the
    // navigation bar - is the same card the lists are made of. Left alone
    // these are Material's own tints, which match nothing here.
    surfaceContainerLowest = Color(card),
    surfaceContainerLow = Color(card),
    surfaceContainer = Color(card),
    surfaceContainerHigh = Color(card),
    surfaceContainerHighest = Color(surfaceVariant),
    outline = Color(outline),
    outlineVariant = Color(outlineVariant),
    background = Color(surface),
    onBackground = Color(onSurface),
)

private fun Palette.Scheme.dark(): ColorScheme = darkColorScheme(
    primary = Color(primary),
    onPrimary = Color(onPrimary),
    primaryContainer = Color(primaryContainer),
    onPrimaryContainer = Color(onPrimaryContainer),
    secondaryContainer = Color(secondaryContainer),
    onSecondaryContainer = Color(onSecondaryContainer),
    tertiary = Color(tertiary),
    surface = Color(surface),
    onSurface = Color(onSurface),
    surfaceVariant = Color(surfaceVariant),
    onSurfaceVariant = Color(onSurfaceVariant),
    // Everything Material raises off the page - sheets, dialogs, menus, the
    // navigation bar - is the same card the lists are made of. Left alone
    // these are Material's own tints, which match nothing here.
    surfaceContainerLowest = Color(card),
    surfaceContainerLow = Color(card),
    surfaceContainer = Color(card),
    surfaceContainerHigh = Color(card),
    surfaceContainerHighest = Color(surfaceVariant),
    outline = Color(outline),
    outlineVariant = Color(outlineVariant),
    background = Color(surface),
    onBackground = Color(onSurface),
)

val OcrmColors: ColorScheme = Palette.light.light()
val OcrmColorsDark: ColorScheme = Palette.dark.dark()

/**
 * Which accent is in use, and how to change it. Compose state rather than a
 * value read once, because the whole app has to repaint when it moves; the
 * platform is handed the new one to keep, and is free to ignore it.
 */
@Stable
class AccentChoice(initial: Palette.Accent, private val keep: (Palette.Accent) -> Unit) {
    var current by mutableStateOf(initial)
        private set

    fun choose(accent: Palette.Accent) {
        current = accent
        keep(accent)
    }
}

/**
 * Follows the system, which is the only setting nobody has to be told about.
 * A phone left on dark stays dark here too: this is an app people open at
 * night to check a birthday, and it used to answer with a white screen.
 */
@Composable
fun OcrmTheme(
    accent: Palette.Accent = Palette.Accent.DEFAULT,
    dark: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val scheme = remember(accent, dark) { if (dark) Palette.dark(accent) else Palette.light(accent) }
    CompositionLocalProvider(LocalScheme provides scheme) {
        MaterialTheme(
            colorScheme = remember(scheme) { if (dark) scheme.dark() else scheme.light() },
            typography = alloTypography(),
            content = content,
        )
    }
}

private val LocalScheme = staticCompositionLocalOf { Palette.light }

/** The colours Material has no slot for. */
object Allo {
    val card: Color @Composable get() = Color(LocalScheme.current.card)
    val late: Color @Composable get() = Color(LocalScheme.current.late)

    /** Read off the scheme in force and not off the system, so that it is
     *  right about a theme that was asked for by hand. */
    val dark: Boolean @Composable get() = LocalScheme.current.surface == Palette.dark.surface
}

/**
 * Onest, in the sizes this app uses.
 *
 * One family for everything, chosen because the screens are mostly names and
 * it draws Latin, extended Latin and Cyrillic alike: a face that falls back to
 * another one halfway down an address book is worse than no face at all.
 */
@Composable
private fun alloTypography(): Typography {
    val onest = FontFamily(
        Font(Res.font.onest_regular, FontWeight.Normal),
        Font(Res.font.onest_medium, FontWeight.Medium),
        Font(Res.font.onest_semibold, FontWeight.SemiBold),
        Font(Res.font.onest_bold, FontWeight.Bold),
    )
    return remember(onest) {
        val m = Typography()
        Typography(
            displayLarge = m.displayLarge.copy(fontFamily = onest),
            displayMedium = m.displayMedium.copy(fontFamily = onest),
            displaySmall = m.displaySmall.copy(fontFamily = onest),
            headlineLarge = m.headlineLarge.copy(fontFamily = onest),
            headlineMedium = m.headlineMedium.copy(fontFamily = onest, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp, letterSpacing = (-0.6).sp),
            headlineSmall = m.headlineSmall.copy(fontFamily = onest, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp),
            titleLarge = m.titleLarge.copy(fontFamily = onest, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp),
            titleMedium = m.titleMedium.copy(fontFamily = onest, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            titleSmall = m.titleSmall.copy(fontFamily = onest, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            bodyLarge = m.bodyLarge.copy(fontFamily = onest, letterSpacing = 0.sp),
            bodyMedium = m.bodyMedium.copy(fontFamily = onest, fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
            bodySmall = m.bodySmall.copy(fontFamily = onest, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
            labelLarge = m.labelLarge.copy(fontFamily = onest, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            labelMedium = m.labelMedium.copy(fontFamily = onest, letterSpacing = 0.sp),
            labelSmall = m.labelSmall.copy(fontFamily = onest, letterSpacing = 0.sp),
        )
    }
}

/**
 * Whether a finished sync should leave something asking for the network
 * (#310).
 *
 * Only when the attempt ended offline. That is the case the screen makes a
 * promise about, and it is the one where a network constraint is the whole of
 * the waiting: the system holds the request for free and runs it when there
 * is a network again.
 *
 * **Not** for a server error, deliberately. "Server error. It will retry" is
 * the hourly worker's promise, and a one-time request constrained on a
 * network that is already there would run at once, fail again, and come back
 * every thirty seconds against a server that is having a bad day. Nor for
 * `unauthorized`, which needs a person and not a network - the same reason
 * `SyncWorker` answers `failure` to it rather than `retry`.
 */
fun askTheSystemForNetwork(offline: Boolean, error: String?): Boolean =
    offline && error != "unauthorized"

/**
 * Whether the people found in the *other* address books were found by their
 * name, which is the only case where saying so is true (#314).
 *
 * The search field asks for "people, phones, emails", and the query reaches
 * `searchContacts` as four things at once: the name, the folded name, the
 * card's searchable text - phones, emails, organisation, address, note - and
 * the digits of a phone typed loosely. So an answer from another book can be
 * somebody whose name has nothing to do with what was typed. Measured on a
 * device with two books: typing `611222333`, `lucia@panaderia.example`,
 * `Panaderia` and `Calle Mayor` all got told that somebody *by that name* was
 * in another address book.
 *
 * Not solved by making the sentence vague for everybody. When it *was* the
 * name, saying so is the useful half: the spelling was fine and the book was
 * wrong. So the screen asks which of the two it is, here, where it can be
 * tested - the alternative is a condition inside a composable that no test can
 * reach.
 *
 * [Names.matches] rather than a `contains` of its own, so this reads the query
 * exactly as the search did: case and accents folded the one way the sort keys
 * have always been written.
 */
fun foundByName(query: String, names: List<String>): Boolean =
    query.isNotBlank() && names.any { Names.matches(query, it) }

/** Where phones and emails can be added to a card from, said by its empty Details tab. */
enum class DetailsWay {
    /** An account's card: the web app edits it, and the next sync brings it here. */
    WEB,

    /** A card kept on this phone, and a phone address book to copy from. */
    IMPORT,

    /** A card kept on this device, and nothing here that can add to it. */
    NOWHERE,
}

/**
 * Which way out the empty Details tab names (#316).
 *
 * The card editor only renames, so phones and emails reach a card from
 * somewhere else, and where depends on the card. It said "edit the contact on
 * the web" about every card, including the ones in *This phone*, whose own
 * header says nothing in it is sent anywhere. Measured on a device: Marta Gil,
 * local, no phone, no email, told to go to the web with no account connected
 * and again with one connected - neither has a web copy of her.
 *
 * Import is the way that exists for those: it completes a card that is already
 * there (#288) and matches across every book (#125), so it reaches her
 * whichever book is open. Where the platform has no address book to import
 * from, saying so beats naming a way that is not there.
 */
fun detailsWay(book: String, canImport: Boolean): DetailsWay = when {
    !LocalBook.isLocal(book) -> DetailsWay.WEB
    canImport -> DetailsWay.IMPORT
    else -> DetailsWay.NOWHERE
}

/** What is left to say about a sync once nothing is wrong with it. */
enum class SyncRest {
    /** Something written here has not reached the server, after one that did. */
    PENDING,

    /** Something waiting and no sync has ever finished: there is no "last" to date it by. */
    PENDING_UNSYNCED,

    /** Everything written here is on the server. */
    UP_TO_DATE,

    /** Nothing waiting and never synced either. */
    NEVER,
}

/**
 * Which of those it is (#312).
 *
 * Shared by the two screens that say how the sync is doing, because they said
 * different things about the same moment. Measured with a network, an account
 * that works and one card just made: Home read `1 change pending` and the sync
 * screen read `Up to date · last sync today` directly above its own line
 * saying `1 change pending to send`. Nothing syncs when a card is saved, by
 * design, so that is the ordinary state between two syncs and not an edge.
 *
 * The ladder existed twice and one copy was missing this rung - which is #181
 * pointed the other way, where the home screen claimed a sync that was being
 * refused. Each screen still picks its own words; what they no longer each
 * decide for themselves is whether there is anything waiting.
 */
fun syncRest(pending: Long, lastSyncAt: Long?): SyncRest = when {
    // Waiting and never synced is its own answer, not a kind of waiting: with
    // no last sync there is no time to put in the sentence, and dating it from
    // zero reads as "last sync 55 years ago".
    pending > 0 && lastSyncAt == null -> SyncRest.PENDING_UNSYNCED
    pending > 0 -> SyncRest.PENDING
    lastSyncAt != null -> SyncRest.UP_TO_DATE
    else -> SyncRest.NEVER
}

/** Things only the platform can do. Desktop leaves most of them out. */
interface PlatformActions {
    /**
     * The version of the build that is running, as the platform names it: on
     * Android the `versionName`, which a debug build ends with the commit it
     * was made from (#332). Null where the build has no version of its own.
     */
    val appVersion: String? get() = null

    /** What brings a newer version in, where there is one to bring (#333). */
    val updater: Updater? get() = null
    val canScan: Boolean get() = false
    fun scan(onCode: (String) -> Unit) {}
    /**
     * Hands [number] to whatever makes calls here, and says whether anything
     * took it (#196).
     *
     * False is an ordinary answer, not an error: a tablet has no dialer, a
     * phone from F-Droid often has no mail client, and desktop has none of
     * the three - which is why the defaults below return it. The screen that
     * offered the button is the one that has to say so, because a button that
     * does nothing when pressed teaches people the app is broken, and what
     * they stop trusting next is the parts that work.
     */
    fun dial(number: String): Boolean = false
    fun email(address: String): Boolean = false
    fun message(number: String): Boolean = false
    val canLock: Boolean get() = false
    var lockEnabled: Boolean

    /**
     * Whether this platform can keep the app out of screenshots and the
     * recents preview (#340). Separate from [canLock]: the lock covers the
     * app being opened, not the picture of it the system keeps once it has
     * been, and a phone with no screen lock can still want this.
     */
    val canHideScreen: Boolean get() = false
    var hideScreen: Boolean
        get() = false
        set(_) {}

    /**
     * The accent, by name, kept wherever this platform keeps things. It is a
     * preference about this phone rather than data about anybody, so it never
     * goes near the server.
     */
    var accentName: String
        get() = Palette.Accent.DEFAULT.name
        set(_) {}

    /** Whether this platform can put a reminder on the device at all. */
    val canNotify: Boolean get() = false

    /** Whether the system is currently letting it, which is a separate thing:
     *  the app can be set to remind and still be silenced from outside. */
    val notifyAllowed: Boolean get() = false
    var notifyEnabled: Boolean
        get() = false
        set(_) {}

    /** Hour of the day, 0-23, for the daily reminder. */
    var notifyHour: Int
        get() = 9
        set(_) {}

    /** Day of the week for the weekly digest, 1 Monday to 7 Sunday. */
    var digestWeekday: Int
        get() = 7
        set(_) {}

    /** Ask the system for permission, if it has not answered already. */
    fun askNotify() {}

    /**
     * Changes whenever the system's answer about a permission may have
     * changed: a permission dialog closed, or the app came back from the
     * system settings (#178).
     *
     * A screen that tells somebody the system is refusing has to stop saying
     * it the moment the system stops. Nothing about a permission result
     * touches state a screen reads - the permission is asked of the system,
     * not held here - so this is what a screen reads instead.
     */
    val permissionEpoch: Int get() = 0

    /**
     * Asks the system to sync again as soon as there is a network (#310).
     *
     * The screen promises exactly this - "Changes are saved here and sent
     * once you're back online" - and measured on a device it was not
     * happening: a contact made in airplane mode was still unsent eleven
     * minutes after the network came back, with the app in the background,
     * and bringing it to the front did not send it either. The only thing
     * that did was killing the app and opening it again, because the sync on
     * open is a `LaunchedEffect(Unit)`. The hourly worker's job was sitting
     * with `CONNECTIVITY` satisfied and `TIMING_DELAY` not: what the change
     * was waiting for was the clock, not the network.
     *
     * Asked of the system rather than watched for here, for the same reason
     * the mirror is: a one-time request with a network constraint is free
     * until the network is there, and the system is better than this app at
     * deciding the moment. No-op where there is nothing to ask.
     */
    fun syncWhenOnline() {}

    /**
     * Whether this platform can tell who is ringing. A desktop cannot, which
     * is the whole point of the feature being here.
     */
    val canWatchCalls: Boolean get() = false

    /** Whether the system is currently letting it, which is separate again. */
    val callsAllowed: Boolean get() = false
    var callsEnabled: Boolean
        get() = false
        set(_) {}

    /** Ask for the call permissions, which are only ever asked for here. */
    fun askCalls() {}

    /**
     * Whether this platform has an address book of its own to mirror into.
     * A desktop does not, which is why this is a platform question and not a
     * setting everybody sees.
     */
    val canMirrorContacts: Boolean get() = false

    /**
     * Whether the app's people are written into the phone's address book, so
     * they appear in the dialer. One way: nothing typed in the Contacts app
     * comes back here.
     */
    var mirrorContacts: Boolean
        get() = false
        set(_) {}

    /** Whether the system is letting it, which is a separate thing again. */
    val mirrorAllowed: Boolean get() = false

    /**
     * Ask for the address-book permission again.
     *
     * Separate from switching the mirror on, which is what asks the first
     * time: by the time this is called the mirror is already on and it is the
     * system that is refusing, so there is nothing to switch (#176).
     */
    fun askMirror() {}

    /**
     * Whether this platform can hand a file to somebody, which is the only
     * part of exporting that is not already written.
     */
    val canSaveFile: Boolean get() = false

    /**
     * Offers [content] to be saved wherever this person keeps their own files,
     * suggesting [name]. Answers whether it was written, so the screen can say
     * so rather than guess: somebody who cancels the picker must not be told
     * their data was exported.
     */
    fun saveText(name: String, content: String, mime: String, onResult: (Boolean) -> Unit) = onResult(false)

    /**
     * Whether this platform can be handed a file, which is the only part of
     * restoring that is not already written.
     */
    val canReadFile: Boolean get() = false

    /**
     * Asks for a file and reads it as text.
     *
     * Answers `null` when nothing was chosen or it could not be read, which is
     * told apart from an empty file on screen: one says nothing happened, the
     * other says the file is not a backup.
     */
    fun readTextFile(mime: String, onResult: (String?) -> Unit) { onResult(null) }

    /** Whether this platform has an address book of its own to copy from. */
    val canImportContacts: Boolean get() = false

    /**
     * Asks for permission if needed and reads the phone's address book.
     *
     * Answers `null` when permission was refused, which is a different thing
     * from an empty address book and has to be told apart on screen: one says
     * "let me look", the other says "there is nobody there".
     */
    fun readSystemContacts(onResult: (List<Import.Person>?) -> Unit) { onResult(null) }
}

/**
 * Reads from the database off the main thread, again whenever the data
 * changes (`Ocrm.version`) or one of [keys] does.
 */
@Composable
fun <T> load(ocrm: Ocrm, vararg keys: Any?, initial: T, read: () -> T): T {
    val version by ocrm.version.collectAsState()
    return produceState(initial, version, *keys) {
        value = withContext(Dispatchers.Default) { read() }
    }.value
}

// --- Avatars ----------------------------------------------------------------
//
// The same idea as the web app's `src/utils/avatar.ts` - a colour derived from
// the contact every time, with nothing stored, so somebody keeps their circle
// across sessions and devices - but NOT the same colours, and this used to
// claim otherwise. Two things differ, and both on purpose:
//
//  - The seed. Here it is the vCard UID (`Avatar(c.name, c.uid)`); there it is
//    the display name. A UID does not change when somebody is renamed, so
//    correcting a typo in a name does not change that person's colour.
//  - The palette. Eight here against ten there, and different values.
//
// So the two cannot agree, by construction rather than by accident. Making
// them agree would mean deciding the seed across both clients, which is a
// question for the server's clients as a group and not something to settle by
// quietly changing a list of colours here.

internal val AVATAR_COLORS = Palette.avatars.map { Color(it.pale) }

/** Masked as it goes, which is what keeps it from going negative. */
internal fun seedHash(seed: String): Int {
    var h = 0
    for (c in seed) h = (h * 31 + c.code) and 0x7fffffff
    return h
}

/**
 * Total on purpose: a negative hash would be a crash on a screen somebody
 * opened, so the index refuses to be negative even if the hash above changes.
 */
internal fun avatarIndex(hash: Int): Int =
    ((hash.toLong() and 0x7fffffffL) % AVATAR_COLORS.size).toInt()

/** An empty seed is hashed as "?", which is what the screens pass when they
 *  remember to; the circle must not depend on which of them remembered. */
fun avatarColor(seed: String): Color = AVATAR_COLORS[avatarIndex(seedHash(seed.ifEmpty { "?" }))]

/**
 * Up to two letters for the circle.
 *
 * The first word and the LAST one, which is where the family name is in the
 * order these cards are written, rather than the first two characters of the
 * string - that reads `Ada Lovelace` as `AD`.
 */
fun initials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val letters = when {
        parts.isEmpty() -> return "?"
        parts.size == 1 -> parts[0].firstLetters(2)
        else -> parts.first().firstLetters(1) + parts.last().firstLetters(1)
    }
    // Uppercasing can make a letter wider than itself - ß becomes SS - so the
    // cap goes after it, or a name starting with one overflows the circle.
    return letters.uppercase().firstLetters(2)
}

/**
 * The first [n] characters as a reader counts them, rather than as UTF-16
 * counts them: taking one unit off an emoji takes half a surrogate pair and
 * draws a tofu box, which looks like a broken app rather than an odd name.
 *
 * "As a reader counts them" is doing the work. Three things that are more than
 * one unit each are one character to the person reading the circle, and all
 * three cut wrong when counted by units:
 *
 * - A **letter with its accent written separately**: `e` followed by U+0301 is
 *   é, and several address books export names that way. Cut after the `e` and
 *   the accent is left behind, which is ordinary Spanish and French names
 *   silently losing it - quieter than a tofu box and harder to explain, since
 *   É and E look like the same letter to anybody who does not use them (#97).
 * - A **flag**: two regional indicators, which draw as one flag together and
 *   as two bare letters apart.
 * - An **emoji built with a joiner or a variation selector**, which falls into
 *   its pieces at the join.
 *
 * Done by hand rather than with `BreakIterator`, which is not in common code,
 * or `\X`, which is not on every platform this runs on. The point is the cap
 * on the circle, not full text segmentation.
 */
internal fun String.firstLetters(n: Int): String {
    var end = 0
    var taken = 0
    while (end < length && taken < n) {
        end += stepAt(end)
        taken++
    }
    return substring(0, end)
}

/** How many UTF-16 units the character starting at [i] takes up. */
private fun String.stepAt(i: Int): Int {
    var end = i + unitsAt(i)
    // A flag is exactly two regional indicators. Exactly: three in a row are a
    // flag and a stray letter, not a flag and a half.
    if (isRegionalIndicator(i) && end < length && isRegionalIndicator(end)) end += unitsAt(end)
    // Everything that hangs off the character before it: accents and other
    // combining marks, and whatever a joiner joins on. Variation selectors
    // need no case of their own - measured, they are nonspacing marks - and a
    // branch no test can break is a branch that is not there.
    while (end < length) {
        val c = this[end]
        end += when {
            c.category in HANGS_ON -> 1
            c == '\u200D' && end + 1 < length -> 1 + unitsAt(end + 1)
            else -> break
        }
    }
    return end - i
}

private fun String.unitsAt(i: Int): Int =
    if (this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) 2 else 1

private fun String.isRegionalIndicator(i: Int): Boolean =
    unitsAt(i) == 2 && surrogateCodePoint(this[i], this[i + 1]) in 0x1F1E6..0x1F1FF

/** Its own function because common code has no `codePointAt`. */
private fun surrogateCodePoint(high: Char, low: Char): Int =
    0x10000 + ((high.code - 0xD800) shl 10) + (low.code - 0xDC00)

/** Categories that are written onto the character before them rather than
 *  beside it: accents, Indic vowel signs, enclosing circles. */
private val HANGS_ON = setOf(
    CharCategory.NON_SPACING_MARK,
    CharCategory.COMBINING_SPACING_MARK,
    CharCategory.ENCLOSING_MARK,
)

/**
 * Somebody's circle: the photo their card carries when it has one (#336), the
 * initials on their colour otherwise and while the photo is being read.
 *
 * [photo] is false where [seed] is not a card's UID - a pet, a person still
 * being imported - so those do not ask the database for a card that is not
 * there. It carries no description: every place that draws it writes the name
 * beside it.
 */
@Composable
fun Avatar(name: String, seed: String = name, size: Dp = 40.dp, photo: Boolean = true) {
    val tone = Palette.avatars[avatarIndex(seedHash(seed.ifEmpty { "?" }))]
    val dark = Allo.dark
    val picture = if (photo && seed.isNotEmpty()) cardPhoto(seed, size) else null
    Box(
        Modifier.size(size).clip(CircleShape).background(Color(if (dark) tone.deep else tone.pale)),
        contentAlignment = Alignment.Center,
    ) {
        if (picture != null) {
            Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(initials(name), color = Color(if (dark) tone.pale else tone.deep), fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.38f).sp)
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 10.dp),
    )
}

@Composable
fun EmptyState(title: String, hint: String) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Pill(text: String, container: Color = MaterialTheme.colorScheme.surfaceVariant, content: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(Modifier.clip(CircleShape).background(container).padding(horizontal = 10.dp, vertical = 3.dp)) {
        Text(text, color = content, style = MaterialTheme.typography.labelMedium)
    }
}

// --- Dates ---------------------------------------------------------------

private val MONTHS = listOf(
    Res.string.month_short_jan, Res.string.month_short_feb, Res.string.month_short_mar, Res.string.month_short_apr,
    Res.string.month_short_may, Res.string.month_short_jun, Res.string.month_short_jul, Res.string.month_short_aug,
    Res.string.month_short_sep, Res.string.month_short_oct, Res.string.month_short_nov, Res.string.month_short_dec,
)
private val MONTHS_LONG = listOf(
    Res.string.month_long_january, Res.string.month_long_february, Res.string.month_long_march, Res.string.month_long_april,
    Res.string.month_long_may, Res.string.month_long_june, Res.string.month_long_july, Res.string.month_long_august,
    Res.string.month_long_september, Res.string.month_long_october, Res.string.month_long_november, Res.string.month_long_december,
)

@Composable
fun shortDate(d: CivilDate, today: CivilDate): String {
    val m = stringResource(MONTHS[d.month - 1])
    return if (d.year == today.year) "${d.day} $m" else "${d.day} $m ${d.year}"
}

@Composable
fun shortMonth(month: Int): String = stringResource(MONTHS[month - 1])

@Composable
fun longMonth(month: Int): String = stringResource(MONTHS_LONG[month - 1])

@Composable
fun countdown(days: Long): String = when {
    days < -1 -> pluralStringResource(Res.plurals.date_days_ago, (-days).toInt(), (-days).toInt())
    days == -1L -> stringResource(Res.string.date_yesterday)
    days == 0L -> stringResource(Res.string.date_today)
    days == 1L -> stringResource(Res.string.date_tomorrow)
    else -> pluralStringResource(Res.plurals.date_in_days, days.toInt(), days.toInt())
}

@Composable
fun ago(seconds: Long, now: Long): String {
    val d = (now - seconds) / 86_400
    return when {
        d <= 0 -> stringResource(Res.string.date_today)
        d == 1L -> stringResource(Res.string.date_yesterday)
        d < 30 -> pluralStringResource(Res.plurals.date_days_ago, d.toInt(), d.toInt())
        d < 365 -> pluralStringResource(Res.plurals.date_months_ago, (d / 30).toInt(), (d / 30).toInt())
        else -> pluralStringResource(Res.plurals.date_years_ago, (d / 365).toInt(), (d / 365).toInt())
    }
}

/**
 * A book as somebody would say it. The phone's own has a name; an account's is
 * a collection path, which is genuinely the only name it has - inventing a
 * prettier one would hide which of several books a contact is actually in.
 */
@Composable
fun bookName(book: String): String =
    if (LocalBook.isLocal(book)) stringResource(Res.string.book_local_name) else book

/**
 * What a deletion is about to do, for the book the people are in (#300).
 *
 * One function because there are two screens: a person's own sheet deletes one,
 * and the list deletes however many are picked, and they used to answer this
 * differently. The list asked which book and named it; the sheet had a sentence
 * of its own that said *"Both are deleted from the server on the next sync"* on
 * every phone, so deleting one person who was only ever on this phone, with no
 * account connected, promised a server that did not exist - while deleting two
 * of the same people, from the list, correctly said nothing leaves the phone.
 *
 * The number is a quantity rather than two keys for the same reason: English
 * says *them* either way and Spanish does not, and a second key is a second
 * place for the server sentence to come back.
 */
@Composable
fun deleteHint(book: String, n: Int): String =
    if (LocalBook.isLocal(book)) pluralStringResource(Res.plurals.people_delete_hint_local, n)
    else pluralStringResource(Res.plurals.people_delete_hint_account, n, bookName(book))

/**
 * The top of a list that is in selection mode: how many are picked, the way
 * out, select-all, and whatever applies to them (#118).
 *
 * Written as a selection rather than as a delete bar on purpose: adding
 * several people to a group, or exporting a subset, is the same mode with a
 * different button, and the mode should not have to be rewritten to get one.
 *
 * It replaces the search field rather than sitting above it, so the count is
 * where the title was and the screen does not grow a second header.
 */
@Composable
fun SelectionBar(count: Int, onClear: () -> Unit, onAll: () -> Unit, actions: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClear) {
            Icon(Icons.Filled.Close, stringResource(Res.string.action_cancel))
        }
        Text(
            pluralStringResource(Res.plurals.people_selected, count, count),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAll) { Text(stringResource(Res.string.people_select_all)) }
        actions()
    }
}
/**
 * Which book is being read, when there is more than one to read.
 *
 * Shown only when the choice exists, because a picker with one option is a
 * control that teaches nothing and still has to be ignored.
 */
@Composable
fun BookPicker(books: List<String>, current: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(start = 8.dp, top = 4.dp)) {
        TextButton(onClick = { open = true }) {
            Text(bookName(current))
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (b in books) {
                DropdownMenuItem(
                    text = { Text(bookName(b)) },
                    onClick = { open = false; onPick(b) },
                )
            }
        }
    }
    // Said where the rows are, not in a settings screen somebody has to go
    // looking for: a contact typed into this book exists on one device, and the
    // moment to know that is while looking at it.
    if (LocalBook.isLocal(current)) {
        Text(
            stringResource(Res.string.book_local_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}

/**
 * The line under a form saying where this row stands with the server.
 *
 * Three states, and it used to show two of them wrongly. `existing?.remoteId ==
 * null` said "not sent yet" about a row in the phone's own book, which is never
 * going anywhere by design - the rule #112 drew, and `waitingToSend` is where
 * it is drawn. And it said the same about a row the server had already refused,
 * which reads as "give it a minute" when the row needs changing (#138).
 *
 * In one place because four forms had the same line.
 */
@Composable
fun SendStateNote(existing: Item?) {
    // `refusalReason`, not the stored body: a server behind a proxy answers a
    // refusal with an HTML error page, and this line sat under the fields
    // somebody was being asked to change (#236).
    val why = existing?.refusalReason
    when {
        existing == null -> Unit
        existing.rejected -> Text(
            if (why == null) stringResource(Res.string.refused_why_plain, existing.rejectedStatus ?: 0)
            else stringResource(Res.string.refused_why, existing.rejectedStatus ?: 0, why),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        existing.waitingToSend -> Text(
            stringResource(Res.string.form_not_sent),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
