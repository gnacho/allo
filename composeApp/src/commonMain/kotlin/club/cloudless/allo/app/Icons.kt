package club.cloudless.allo.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import club.cloudless.allo.core.Kind

/**
 * The app's own icons: one weight of line, round ends, on a 24 grid.
 *
 * Drawn here because `material-icons-core` stops at about fifty glyphs and
 * none of them is a cup, a gift or a paw - which is why the message button was
 * a letter of text and a history was a column of rows with nothing at their
 * left edge. The extended set has them and weighs several megabytes.
 */
object AlloIcons {
    private fun line(name: String, d: String, width: Float = 1.8f): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            pathData = addPathNodes(d),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()

    val Today = line("Today", "M12 7.4a4.6 4.6 0 1 0 0 9.2a4.6 4.6 0 1 0 0 -9.2ZM12 2.5v1.6M12 19.9v1.6M2.5 12h1.6M19.9 12h1.6M5.3 5.3l1.1 1.1M17.6 17.6l1.1 1.1M5.3 18.7l1.1 -1.1M17.6 6.4l1.1 -1.1")
    val Person = line("Person", "M12 4.2a3.8 3.8 0 1 0 0 7.6a3.8 3.8 0 1 0 0 -7.6ZM4.5 20c0.6 -4 3.6 -6 7.5 -6s6.9 2 7.5 6")
    val Calendar = line("Calendar", "M7.5 5.5h9a3.5 3.5 0 0 1 3.5 3.5v8a3.5 3.5 0 0 1 -3.5 3.5h-9a3.5 3.5 0 0 1 -3.5 -3.5v-8a3.5 3.5 0 0 1 3.5 -3.5ZM4 10.5h16M8.5 3v4M15.5 3v4")
    val More = line("More", "M5 7.5h14M5 12h14M5 16.5h14")
    val Phone = line("Phone", "M5 4h3.6l1.7 4.4l-2.2 1.7a12 12 0 0 0 5.8 5.8l1.7 -2.2l4.4 1.7v3.6a1.6 1.6 0 0 1 -1.7 1.6a15.4 15.4 0 0 1 -14.9 -14.9a1.6 1.6 0 0 1 1.6 -1.7Z")
    val Message = line("Message", "M6.5 4h11a2.5 2.5 0 0 1 2.5 2.5v7a2.5 2.5 0 0 1 -2.5 2.5h-6.5l-4.5 4v-4a2.5 2.5 0 0 1 -2.5 -2.5v-7a2.5 2.5 0 0 1 2.5 -2.5Z")
    val Mail = line("Mail", "M6.5 5h11a3 3 0 0 1 3 3v8a3 3 0 0 1 -3 3h-11a3 3 0 0 1 -3 -3v-8a3 3 0 0 1 3 -3ZM4.5 7.5l7.5 5.5l7.5 -5.5")
    val Cup = line("Cup", "M5 8h11v6a5 5 0 0 1 -5 5h-1a5 5 0 0 1 -5 -5ZM16 9.5h1.5a2.5 2.5 0 0 1 0 5h-1.5M8.5 2.5v2.5M12.5 2.5v2.5")
    val Note = line("Note", "M7.5 4h9a2.5 2.5 0 0 1 2.5 2.5v11a2.5 2.5 0 0 1 -2.5 2.5h-9a2.5 2.5 0 0 1 -2.5 -2.5v-11a2.5 2.5 0 0 1 2.5 -2.5ZM8.5 9h7M8.5 13h4.5")
    val Task = line("Task", "M9 4h6a5 5 0 0 1 5 5v6a5 5 0 0 1 -5 5h-6a5 5 0 0 1 -5 -5v-6a5 5 0 0 1 5 -5Z")
    val Bell = line("Bell", "M6 16.5v-5.5a6 6 0 0 1 12 0v5.5l1.5 1.5h-15ZM10 20.8h4")
    val Cake = line("Cake", "M4.5 20v-6.5a2.5 2.5 0 0 1 2.5 -2.5h10a2.5 2.5 0 0 1 2.5 2.5v6.5ZM3 20h18M4.5 15.5c2.5 2 5 2 7.5 0c2.5 2 5 2 7.5 0M12 11v-3.5M12 4v0.5")
    val Paw = line("Paw", "M8 16.5c0 -2.5 2 -4.5 4 -4.5s4 2 4 4.5c0 1.8 -1.3 2.8 -2.5 2.5c-1 -0.3 -2 -0.3 -3 0c-1.2 0.3 -2.5 -0.7 -2.5 -2.5ZM5.5 10.8v0.8M9 6.3v0.8M15 6.3v0.8M18.5 10.8v0.8", 2.2f)
    val People = line("People", "M9 5.2a3.3 3.3 0 1 0 0 6.6a3.3 3.3 0 1 0 0 -6.6ZM3 19c0.5 -3.5 2.8 -5 6 -5s5.5 1.5 6 5M15.5 5.5a3.3 3.3 0 0 1 0 6M17.5 14.3c2 0.6 3.2 2.2 3.5 4.7")
    val Gift = line("Gift", "M4 9h16v3.5h-16ZM5.5 12.5v7.5h13v-7.5M12 9v11M12 9c-3 0 -5 -1.2 -4.5 -3.2c0.7 -2.3 4 -1.3 4.5 3.2c0.5 -4.5 3.8 -5.5 4.5 -3.2c0.5 2 -1.5 3.2 -4.5 3.2Z")
    val Coin = line("Coin", "M12 3.8a8.2 8.2 0 1 0 0 16.4a8.2 8.2 0 1 0 0 -16.4ZM9 9.5h6M9 12.5h6M9 15.5h3.5")
    val Pin = line("Pin", "M12 21c4.5 -4.5 6.5 -7.8 6.5 -10.7a6.5 6.5 0 0 0 -13 0c0 2.9 2 6.2 6.5 10.7ZM12 7.9a2.3 2.3 0 1 0 0 4.6a2.3 2.3 0 1 0 0 -4.6Z")
    val Link = line("Link", "M10 14a4 4 0 0 0 5.7 0l3 -3a4 4 0 0 0 -5.7 -5.7l-1 1M14 10a4 4 0 0 0 -5.7 0l-3 3a4 4 0 0 0 5.7 5.7l1 -1")
    val Flag = line("Flag", "M6 21v-17M6 4.5c4 -2 7 2 12 0v8.5c-5 2 -8 -2 -12 0")
    val Book = line("Book", "M6.5 3.5h12.5v17h-12.5a1.5 1.5 0 0 1 -1.5 -1.5v-14a1.5 1.5 0 0 1 1.5 -1.5ZM8.5 3.5v17M12 8.5h4")
    val Cloud = line("Cloud", "M7 18.5a4.5 4.5 0 0 1 -0.6 -8.96a6 6 0 0 1 11.5 1.2a3.9 3.9 0 0 1 -0.4 7.76Z")
    val Download = line("Download", "M12 4v11M7.5 10.5l4.5 4.5l4.5 -4.5M5 20h14")
    val Upload = line("Upload", "M12 15v-11M7.5 8.5l4.5 -4.5l4.5 4.5M5 20h14")
    val Chevron = line("Chevron", "M9.5 5.5l6.5 6.5l-6.5 6.5")
}

/** What a row of each kind wears at its left edge. */
fun kindIcon(k: Kind): ImageVector = when (k) {
    Kind.ACTIVITY -> AlloIcons.Cup
    Kind.NOTE -> AlloIcons.Note
    Kind.TASK -> AlloIcons.Task
    Kind.REMINDER -> AlloIcons.Bell
    Kind.DATE -> AlloIcons.Cake
    Kind.RELATIONSHIP -> AlloIcons.People
    Kind.PET -> AlloIcons.Paw
    Kind.GIFT -> AlloIcons.Gift
    Kind.DEBT -> AlloIcons.Coin
    Kind.LIFE_EVENT -> AlloIcons.Flag
    Kind.JOURNAL_ENTRY -> AlloIcons.Book
}

/** An interaction by how it happened, which is worth telling apart at a
 *  glance: a call and a lunch are not the same month. */
fun activityIcon(slug: String?): ImageVector = when (slug) {
    "call" -> AlloIcons.Phone
    "message" -> AlloIcons.Message
    "email" -> AlloIcons.Mail
    "letter" -> AlloIcons.Note
    else -> AlloIcons.Cup
}
