package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A birthday written on a vCard and in no row anywhere (#98).
 *
 * That is where most birthdays are: imported from the phone's address book,
 * synced down from the server, written by any other CardDAV client. The app
 * read them onto the Details tab and nowhere else, so the one screen whose job
 * is to say what is coming said "nothing coming up" about somebody whose card
 * gave their birthday as next week.
 *
 * Everything here asks the same question of all three consumers - the home
 * screen, the upcoming list and the daily notification - because the reason
 * [Feed.upcomingAt] exists at all is that they once disagreed (#43).
 */
class CardBirthdayTest {
    private val today = CivilDate(2026, 12, 19)
    private val now = today.toEpochDay() * 86_400 + 3600
    private var n = 0
    private fun item(kind: Kind, contact: String?, vararg f: Pair<String, Any?>) =
        Item("L${++n}", "$n", kind, "/b/", contact, jsonObj(*f), 0)

    private fun person(uid: String, name: String, month: Int, day: Int, year: Int? = 1990) =
        Feed.Person(uid, name, null, Triple(year, month, day))

    @Test
    fun `a birthday on a card and in no row is something coming up`() {
        // The report: contacts imported, birthdays "did not come". They did -
        // onto the card, which nothing but the Details tab ever read.
        val ada = person("ada", "Ada", 12, 22)

        assertEquals(CivilDate(2026, 12, 22), Feed.birthdayAt(ada, today))

        val home = Feed.attention(emptyList(), listOf(ada), today, now)
        assertEquals(listOf(3L), home.map { (it as Feed.Attention.Birthday).days })

        val upcoming = Feed.reminders(emptyList(), listOf(ada), today)
        assertEquals(listOf(Reminders.Bucket.THIS_WEEK), upcoming.map { it.first })
        assertEquals("Ada", (upcoming[0].second[0] as Feed.Attention.Birthday).person.name)
    }

    @Test
    fun `the notification says it on the day and not after`() {
        val ada = listOf(person("ada", "Ada", 12, 22))
        // Three days off is something a screen can say and a notification
        // cannot: it is announced on the day only, like every other date.
        assertTrue(Notify.due(emptyList(), ada, today).isEmpty())

        val onTheDay = Notify.due(emptyList(), ada, CivilDate(2026, 12, 22))
        assertEquals(1, onTheDay.size)
        assertEquals(Kind.DATE, onTheDay[0].kind)
        assertEquals("birthday", onTheDay[0].dateKind)
        assertEquals("ada", onTheDay[0].contact)
        // No label: the notification falls back to the person's name, which is
        // the whole of what a card has to say about it.
        assertEquals("", onTheDay[0].label)
        // And it cannot be mistaken for a row: nothing is ever looked up by
        // this, but the worker remembers it to avoid announcing twice.
        assertEquals("bday:ada", onTheDay[0].localId)

        // Yesterday's birthday is not news, and announcing it would mean
        // announcing every birthday of the year to a phone left switched off.
        assertTrue(Notify.due(emptyList(), ada, CivilDate(2026, 12, 23)).isEmpty())
    }

    @Test
    fun `a birthday already written as a row is not shown twice`() {
        // Both copies exist for anybody who typed the birthday into the web
        // app and whose card also carries BDAY. Two rows for one person on the
        // upcoming list reads as a bug whichever copy is right.
        val ada = person("ada", "Ada", 12, 22)
        val row = item(Kind.DATE, "ada", "label" to "Cumple Ada", "kind" to "birthday", "month" to 12, "day" to 22)

        assertTrue(Feed.birthdays(listOf(row), listOf(ada), today).isEmpty())

        // The row wins, because it is the copy that can be opened, edited and
        // deleted, and it may carry a label the card has no room for.
        val home = Feed.attention(listOf(row), listOf(ada), today, now)
        assertEquals(1, home.size)
        assertEquals("Cumple Ada", (home[0] as Feed.Attention.Reminder).item.data.string("label"))

        assertEquals(1, Notify.due(listOf(row), listOf(ada), CivilDate(2026, 12, 22)).size)
    }

    @Test
    fun `a row on another day is a disagreement rather than a duplicate`() {
        // Not hidden: one of the two is wrong, and the only way anybody finds
        // out is by being shown both.
        val ada = person("ada", "Ada", 12, 22)
        val row = item(Kind.DATE, "ada", "kind" to "birthday", "month" to 12, "day" to 24)

        assertEquals(listOf(3L), Feed.birthdays(listOf(row), listOf(ada), today).map { it.days })
        assertEquals(listOf(3L, 5L), Feed.attention(listOf(row), listOf(ada), today, now).map { it.sort })

        // Nor is somebody else's row a duplicate of Ada's card.
        val byron = item(Kind.DATE, "byron", "kind" to "birthday", "month" to 12, "day" to 22)
        assertEquals(listOf("ada"), Feed.birthdays(listOf(byron), listOf(ada), today).map { it.person.uid })

        // Nor is a row of another kind on the same day: an anniversary and a
        // birthday are two different things about the same person.
        val wedding = item(Kind.DATE, "ada", "kind" to "anniversary", "month" to 12, "day" to 22)
        assertEquals(listOf("ada"), Feed.birthdays(listOf(wedding), listOf(ada), today).map { it.person.uid })
    }

    @Test
    fun `a card with no birthday is not a birthday today`() {
        val nobody = Feed.Person("x", "Nadie")
        assertNull(Feed.birthdayAt(nobody, today))
        assertTrue(Feed.birthdays(emptyList(), listOf(nobody), today).isEmpty())
        assertTrue(Feed.attention(emptyList(), listOf(nobody), today, now).isEmpty())
        assertTrue(Notify.due(emptyList(), listOf(nobody), today).isEmpty())
    }

    @Test
    fun `a card birthday falls on the same day a row would`() {
        // Through Reminders.nextOccurrence, the same function a date row goes
        // through, so the card and the row cannot land on different days.
        // 29 February reads as the 28th in a common year rather than skipping
        // three years out of four.
        val leapling = person("leap", "Leapling", 2, 29)
        assertEquals(CivilDate(2027, 2, 28), Feed.birthdayAt(leapling, today))
        assertEquals(CivilDate(2028, 2, 29), Feed.birthdayAt(leapling, CivilDate(2028, 1, 1)))
        assertEquals(
            Feed.upcomingAt(item(Kind.DATE, "leap", "month" to 2, "day" to 29), today),
            Feed.birthdayAt(leapling, today),
        )

        // Today counts as today rather than rolling to next year.
        assertEquals(today, Feed.birthdayAt(person("t", "Hoy", today.month, today.day), today))
    }

    @Test
    fun `a birthday with no year on the card still counts`() {
        // `BDAY:--1222` is a card that gives the day and not the age, which is
        // most of the cards a phone's address book writes.
        val ada = person("ada", "Ada", 12, 22, year = null)
        assertEquals(CivilDate(2026, 12, 22), Feed.birthdayAt(ada, today))
        assertEquals(1, Feed.attention(emptyList(), listOf(ada), today, now).size)
    }

    @Test
    fun `a birthday further off than a week is on the list but not on the home screen`() {
        // Home leads with the week; the upcoming list is the whole year, which
        // is the split every other kind of row already gets.
        val ada = listOf(person("ada", "Ada", 3, 1))
        assertTrue(Feed.attention(emptyList(), ada, today, now).isEmpty())
        assertEquals(listOf(Reminders.Bucket.LATER), Feed.reminders(emptyList(), ada, today).map { it.first })
    }

    @Test
    fun `rows and card birthdays are ordered together`() {
        // One list, by how far off each thing is, rather than rows first and
        // birthdays appended - which would put next March above tomorrow.
        val people = listOf(person("ada", "Ada", 12, 20), person("byron", "Byron", 12, 24))
        val reminder = item(Kind.REMINDER, "ada", "label" to "Llamar", "next_at" to CivilDate(2026, 12, 22).toEpochDay() * 86_400)
        val coming = Feed.reminders(listOf(reminder), people, today).flatMap { it.second }
        assertEquals(listOf(1L, 3L, 5L), coming.map { it.days })
        assertEquals(
            listOf("bday:ada", reminder.localId, "bday:byron"),
            coming.map { Feed.key(it) },
        )
    }
}
