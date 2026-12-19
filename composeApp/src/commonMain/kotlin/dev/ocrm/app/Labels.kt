package dev.ocrm.app

import dev.ocrm.core.Item
import dev.ocrm.core.JsonValue
import dev.ocrm.core.Kind

/** Spanish wording for the server's slugs. The web app's catalogue
 *  (`relationship-types`, `pet-species`) has more; these cover the lists. */

fun kindLabel(k: Kind): String = when (k) {
    Kind.NOTE -> "Nota"
    Kind.DATE -> "Fecha"
    Kind.REMINDER -> "Recordatorio"
    Kind.ACTIVITY -> "Actividad"
    Kind.TASK -> "Tarea"
    Kind.RELATIONSHIP -> "Relación"
    Kind.GIFT -> "Regalo"
    Kind.DEBT -> "Deuda"
    Kind.PET -> "Mascota"
    Kind.LIFE_EVENT -> "Acontecimiento"
    Kind.JOURNAL_ENTRY -> "Diario"
}

val ACTIVITY_KINDS = listOf("call" to "Llamada", "meeting" to "En persona", "message" to "Mensaje", "email" to "Correo", "letter" to "Carta", "other" to "Otro")
fun activityLabel(slug: String?) = ACTIVITY_KINDS.firstOrNull { it.first == slug }?.second ?: "Actividad"

val SPECIES = listOf(
    "dog" to "Perro", "cat" to "Gato", "bird" to "Pájaro", "fish" to "Pez", "reptile" to "Reptil",
    "rabbit" to "Conejo", "rodent" to "Roedor", "horse" to "Caballo", "other" to "Otra",
)
fun speciesLabel(slug: String?) = SPECIES.firstOrNull { it.first == slug }?.second ?: "Mascota"

val FREQUENCIES = listOf("once" to "Una vez", "weekly" to "Cada semana", "monthly" to "Cada mes", "yearly" to "Cada año")
fun frequencyLabel(slug: String?, every: Long?): String {
    val n = (every ?: 1).toInt()
    return when (slug) {
        "daily" -> if (n == 1) "Cada día" else "Cada $n días"
        "weekly" -> if (n == 1) "Cada semana" else "Cada $n semanas"
        "monthly" -> if (n == 1) "Cada mes" else "Cada $n meses"
        "yearly" -> if (n == 1) "Cada año" else "Cada $n años"
        else -> "Una vez"
    }
}

/** Amounts are integer minor units with an ISO code, as on the server and
 *  in the web app (`src/utils/money.ts`); never a float. */
fun minorDigits(currency: String): Int = when (currency.uppercase()) {
    "JPY", "KRW", "CLP", "ISK", "VND", "XAF", "XOF", "PYG", "UGX" -> 0
    "BHD", "KWD", "TND", "JOD", "OMR", "IQD", "LYD" -> 3
    else -> 2
}

fun money(amount: Long?, currency: String?): String {
    if (amount == null) return ""
    val code = currency?.ifBlank { null } ?: "EUR"
    val digits = minorDigits(code)
    val neg = amount < 0
    val abs = if (neg) -amount else amount
    var div = 1L
    repeat(digits) { div *= 10 }
    val whole = (abs / div).toString()
    val frac = if (digits == 0) "" else "," + (abs % div).toString().padStart(digits, '0')
    return (if (neg) "-" else "") + whole + frac + " " + code
}

/** "12,50" or "12.5" in the currency's minor units; null when not a number. */
fun parseMoney(text: String, currency: String): Long? {
    val t = text.trim().replace(" ", "").replace(',', '.')
    val m = Regex("^(\\d+)(?:\\.(\\d+))?$").find(t) ?: return null
    val digits = minorDigits(currency)
    val frac = m.groupValues[2]
    if (frac.length > digits) return null
    var div = 1L
    repeat(digits) { div *= 10 }
    return m.groupValues[1].toLong() * div + (frac.padEnd(digits, '0').ifEmpty { "0" }).toLong()
}

/** A one-line title for any row. */
fun itemTitle(i: Item): String {
    val d = i.data
    return when (i.kind) {
        Kind.NOTE -> d.string("title")?.ifBlank { null } ?: d.string("body").orEmpty().lineSequence().firstOrNull().orEmpty()
        Kind.ACTIVITY -> d.string("summary")?.ifBlank { null } ?: activityLabel(d.string("kind"))
        Kind.TASK -> d.string("title").orEmpty()
        Kind.DATE, Kind.REMINDER -> d.string("label").orEmpty()
        Kind.GIFT -> d.string("name").orEmpty()
        Kind.DEBT -> listOf(money(d.long("amount"), d.string("currency")), d.string("reason").orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")
        Kind.PET -> d.string("name").orEmpty()
        Kind.RELATIONSHIP -> d.string("other_name") ?: d.string("type").orEmpty()
        Kind.LIFE_EVENT, Kind.JOURNAL_ENTRY -> d.string("title").orEmpty()
    }.ifBlank { kindLabel(i.kind) }
}

/** `{year, month, day}` objects the server uses for pets' and events' dates. */
fun civilObj(year: Int?, month: Int, day: Int): JsonValue.Obj =
    dev.ocrm.core.jsonObj("year" to year, "month" to month, "day" to day)

/**
 * A date typed the Spanish way: `17/5/1980`, `17/05` (no year) or ISO
 * `1980-05-17`. Returns year (or null), month, day; null if it is not a real
 * day. Never goes through a time zone.
 */
fun parseDayInput(text: String): Triple<Int?, Int, Int>? {
    val t = text.trim()
    Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(t)?.let { m ->
        val (y, mo, d) = m.destructured
        return valid(y.toInt(), mo.toInt(), d.toInt())
    }
    val m = Regex("^(\\d{1,2})[/.-](\\d{1,2})(?:[/.-](\\d{4}))?$").find(t) ?: return null
    val (d, mo, y) = m.destructured
    return valid(y.toIntOrNull(), mo.toInt(), d.toInt())
}

private fun valid(y: Int?, m: Int, d: Int): Triple<Int?, Int, Int>? =
    if (m in 1..12 && d in 1..dev.ocrm.core.CivilDate.daysInMonth(y ?: 2000, m)) Triple(y, m, d) else null

fun formatDayInput(y: Int?, m: Int, d: Int) = if (y != null) "$d/$m/$y" else "$d/$m"
