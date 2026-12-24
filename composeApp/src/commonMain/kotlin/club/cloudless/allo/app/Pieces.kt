package club.cloudless.allo.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.CivilDate
import club.cloudless.allo.core.Rhythm
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** The heading of a screen that is a tab. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.headlineMedium, modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 4.dp))
}

private val ROUND = 22.dp

/** The corners of row [index] of [size]: a group is one card, drawn a row at
 *  a time so that a long one can still be a lazy list. */
fun groupShape(index: Int, size: Int): Shape {
    val top = if (index == 0) ROUND else 0.dp
    val bottom = if (index == size - 1) ROUND else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/**
 * One row of a card made of several.
 *
 * [modifier] goes on after the clip, which is where a `clickable` has to be
 * for its ripple to stop at the corners.
 */
@Composable
fun GroupRow(index: Int, size: Int, modifier: Modifier = Modifier, inset: Dp = 76.dp, content: @Composable () -> Unit) {
    Column(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .clip(groupShape(index, size)).background(Allo.card).then(modifier),
    ) {
        if (index > 0) HorizontalDivider(Modifier.padding(start = inset), color = MaterialTheme.colorScheme.surfaceVariant)
        content()
    }
}

/** A card of its own, for what is not a list. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(ROUND)).background(Allo.card).then(modifier),
        content = content,
    )
}

/** A `ListItem` that is inside a card already, and must not paint the page's
 *  colour over it. */
@Composable
fun onCard(): ListItemColors = ListItemDefaults.colors(containerColor = Color.Transparent)

/**
 * Somebody's circle, with their rhythm around it.
 *
 * The ring is what is left of the rhythm, so it empties as the days go by and
 * is whole again in another colour once it has run out. Nobody without a
 * rhythm has one: a ring on everybody would be a ring on the plumber.
 *
 * It carries no description of its own. Every place that draws it writes the
 * days beside it, and a ring announced as well would be the same thing twice.
 */
@Composable
fun RhythmAvatar(name: String, seed: String, state: Rhythm.State, size: Dp = 54.dp) {
    val spent = MaterialTheme.colorScheme.outlineVariant
    val left = MaterialTheme.colorScheme.primary
    val late = Allo.late
    val unknown = MaterialTheme.colorScheme.outline
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        if (state != Rhythm.State.None) {
            Canvas(Modifier.size(size)) {
                val w = 3.dp.toPx()
                val r = (this.size.minDimension - w) / 2
                when (state) {
                    Rhythm.State.None -> Unit
                    Rhythm.State.Unknown -> {
                        // Eighteen dashes whatever the size, so that the last
                        // one meets the first instead of being cut short.
                        val step = (2 * kotlin.math.PI * r / 18).toFloat()
                        drawCircle(unknown, r, style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(step * 0.5f, step * 0.5f))))
                    }
                    is Rhythm.State.Past -> drawCircle(late, r, style = Stroke(w))
                    is Rhythm.State.Within -> {
                        drawCircle(spent, r, style = Stroke(w))
                        if (state.left > 0f) {
                            drawArc(
                                left, startAngle = -90f, sweepAngle = 360f * state.left, useCenter = false,
                                topLeft = Offset(w / 2, w / 2), size = Size(r * 2, r * 2),
                                style = Stroke(w, cap = StrokeCap.Round),
                            )
                        }
                    }
                }
            }
        }
        Avatar(name, seed, size - 10.dp)
    }
}

/**
 * The last year with somebody, one mark for each day there was contact.
 *
 * [marks] are places along it, 0 to 1, from [Rhythm.marks]. What has gone by
 * since the last of them is drawn in the colour of how things stand, because
 * that stretch is the one the screen is about.
 */
@Composable
fun YearPulse(marks: List<Float>, late: Boolean, today: CivilDate, modifier: Modifier = Modifier) {
    val base = MaterialTheme.colorScheme.outlineVariant
    val mark = MaterialTheme.colorScheme.primary
    val now = if (late) Allo.late else mark
    val hole = Allo.card
    val said = pluralStringResource(Res.plurals.rhythm_marks, marks.size, marks.size)
    // The middle of each month that is inside the strip, by where it falls.
    val months = remember(today) {
        (0..12).map { back ->
            val m = today.year * 12 + today.month - 1 - back
            CivilDate(m.floorDiv(12), m.mod(12) + 1, 15)
        }.mapNotNull { d ->
            val x = 1f - (today.toEpochDay() - d.toEpochDay()).toFloat() / Rhythm.SPAN_DAYS
            if (x in 0.02f..0.98f) x to d.month else null
        }
    }
    Column(modifier.fillMaxWidth().semantics { contentDescription = said }) {
        Canvas(Modifier.fillMaxWidth().height(26.dp)) {
            val edge = 6.dp.toPx()
            val y = size.height / 2
            val line = 3.dp.toPx()
            val at = { f: Float -> edge + f * (size.width - 2 * edge) }
            drawLine(base, Offset(at(0f), y), Offset(at(1f), y), line, StrokeCap.Round)
            marks.lastOrNull()?.let { drawLine(now, Offset(at(it), y), Offset(at(1f), y), line, StrokeCap.Round) }
            val w = 5.dp.toPx()
            for (m in marks) drawRoundRect(mark, Offset(at(m) - w / 2, 0f), Size(w, size.height), CornerRadius(w / 2, w / 2))
            drawCircle(hole, 5.dp.toPx(), Offset(at(1f), y))
            drawCircle(if (marks.isEmpty()) base else now, 5.dp.toPx(), Offset(at(1f), y), style = Stroke(line))
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            for ((x, month) in months) {
                Text(
                    shortMonth(month).take(1).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(BiasAlignment(2 * x - 1, 0f)),
                )
            }
        }
    }
}

/** A day of the month over its month, for lists that are read by date. */
@Composable
fun DayMark(d: CivilDate, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${d.day}", style = MaterialTheme.typography.titleLarge, color = color)
        Text(shortMonth(d.month), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/**
 * The calendar, for a day somebody would rather point at than type.
 *
 * In and out as a [CivilDate]: the picker speaks in milliseconds at midnight
 * UTC, which is a civil day times a constant and never a moment.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickDay(initial: CivilDate, latest: CivilDate? = null, onDismiss: () -> Unit, onPick: (CivilDate) -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.toEpochDay() * DAY_MS,
        selectableDates = remember(latest) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                    latest == null || utcTimeMillis <= latest.toEpochDay() * DAY_MS
            }
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { state.selectedDateMillis?.let { onPick(CivilDate.ofEpochDay(it.floorDiv(DAY_MS))) } ?: onDismiss() }) {
                Text(stringResource(Res.string.action_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    ) { DatePicker(state = state) }
}

private const val DAY_MS = 86_400_000L
