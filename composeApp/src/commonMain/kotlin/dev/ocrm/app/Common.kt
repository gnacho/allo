package dev.ocrm.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ocrm.core.CivilDate
import dev.ocrm.data.Ocrm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The mockup's palette (Material 3, blue accent). */
val OcrmColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF0B57D0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E3FF),
    onPrimaryContainer = Color(0xFF0B4A8F),
    secondaryContainer = Color(0xFFC4EED0),
    onSecondaryContainer = Color(0xFF0F5223),
    tertiary = Color(0xFF8C5000),
    surface = Color(0xFFFAFBFF),
    surfaceVariant = Color(0xFFECEEF3),
    onSurfaceVariant = Color(0xFF44474E),
    outline = Color(0xFFC4C6D0),
    outlineVariant = Color(0xFFE1E3EA),
)

@Composable
fun OcrmTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = OcrmColors, content = content)

/** Things only the platform can do. Desktop leaves most of them out. */
interface PlatformActions {
    val canScan: Boolean get() = false
    fun scan(onCode: (String) -> Unit) {}
    fun dial(number: String) {}
    fun email(address: String) {}
    fun message(number: String) {}
    val canLock: Boolean get() = false
    var lockEnabled: Boolean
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

// --- Avatars, as in the web app (src/utils/avatar.ts) -----------------------

private val AVATAR_COLORS = listOf(
    0xFF5B6CFF, 0xFF0E9F6E, 0xFFD97706, 0xFFDB2777, 0xFF7C3AED, 0xFF0891B2, 0xFFDC2626, 0xFF65A30D,
).map { Color(it) }

fun avatarColor(seed: String): Color {
    var h = 0
    for (c in seed) h = (h * 31 + c.code) and 0x7fffffff
    return AVATAR_COLORS[h % AVATAR_COLORS.size]
}

fun initials(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> (parts.first().take(1) + parts.last().take(1)).uppercase()
    }
}

@Composable
fun Avatar(name: String, seed: String = name, size: Dp = 40.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(avatarColor(seed)),
        contentAlignment = Alignment.Center,
    ) {
        Text(initials(name), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.38f).sp)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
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

// --- Dates in Spanish --------------------------------------------------------

private val MONTHS = listOf("ene", "feb", "mar", "abr", "may", "jun", "jul", "ago", "sep", "oct", "nov", "dic")
private val MONTHS_LONG = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")

fun shortDate(d: CivilDate, today: CivilDate): String =
    if (d.year == today.year) "${d.day} ${MONTHS[d.month - 1]}" else "${d.day} ${MONTHS[d.month - 1]} ${d.year}"

fun longMonth(month: Int) = MONTHS_LONG[month - 1]

fun countdown(days: Long): String = when {
    days < -1 -> "hace ${-days} días"
    days == -1L -> "ayer"
    days == 0L -> "hoy"
    days == 1L -> "mañana"
    else -> "en $days días"
}

fun ago(seconds: Long, now: Long): String {
    val d = (now - seconds) / 86_400
    return when {
        d <= 0 -> "hoy"
        d == 1L -> "ayer"
        d < 30 -> "hace $d días"
        d < 365 -> "hace ${d / 30} meses"
        else -> "hace ${d / 365} años"
    }
}

fun plural(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"
