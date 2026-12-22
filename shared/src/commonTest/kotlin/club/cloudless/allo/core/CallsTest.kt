package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The two ways this feature can go wrong are filing something under the wrong
 * person and filing something that never happened. Both are tested here; the
 * Android side is left with nothing to decide.
 */
class CallsTest {
    private val cards = listOf(
        Calls.Card("ana", listOf("+34 600 123 456")),
        Calls.Card("luis", listOf("600987654", "+34 91 123 45 67")),
    )

    private fun item(kind: Kind, vararg data: Pair<String, Any?>) =
        Item("i${data.hashCode()}", null, kind, "b", "ana", jsonObj(*data), 0)

    @Test
    fun `a number is matched however it was written`() {
        // The same phone number in four of the shapes an address book holds
        // them in. This is `Import.sameNumber`'s job; what is checked here is
        // that it is actually being asked.
        for (n in listOf("+34600123456", "600123456", "0034 600 12 34 56", "600 123 456")) {
            assertEquals("ana", Calls.match(n, cards), n)
        }
    }

    @Test
    fun `a stranger is nobody`() {
        assertNull(Calls.match("+34611000111", cards))
        assertNull(Calls.match("", cards))
    }

    /** A couple with one landline, written the two ways an address book does. */
    private val shared = listOf(
        Calls.Card("ana", listOf("911234567")),
        Calls.Card("luis", listOf("+34 911 23 45 67")),
    )

    @Test
    fun `a number two people share files nothing, rather than a guess`() {
        // Filing the call under whoever sorted first would be a quiet lie
        // about somebody's family.
        assertNull(Calls.match("911234567", shared))
    }

    @Test
    fun `a number two people share still says who might be ringing`() {
        // The rule above is about writing. Saying who is ringing writes
        // nothing, and a shared landline is the one case where the number on
        // its own answers nothing at all: measured on a device, two cards with
        // one landline rang with no notification, where one card got the full
        // briefing (#240).
        assertEquals(listOf("ana", "luis"), Calls.candidates("911234567", shared))
    }

    @Test
    fun `both answers come from the same question`() {
        // Stated as a test because they used to be two reads of the same
        // cards: one narrowed, one not, and a later change to either one is
        // free to fix the briefing and leave the filing guessing.
        for (n in listOf("911234567", "+34600123456", "600987654", "+34611000111", "")) {
            assertEquals(Calls.candidates(n, cards + shared).singleOrNull(), Calls.match(n, cards + shared), n)
        }
    }

    @Test
    fun `a stranger is nobody to the briefing too`() {
        assertEquals(emptyList(), Calls.candidates("+34611000111", cards))
        assertEquals(emptyList(), Calls.candidates("", cards))
    }

    @Test
    fun `one card is one name`() {
        assertEquals(listOf("ana"), Calls.candidates("600 123 456", cards))
    }

    @Test
    fun `a switchboard on every card names every card`() {
        // The company line written on six colleagues' cards. Nothing is capped
        // here: the notification is told how many there are, and cutting the
        // list short in this function would hide people from a count that is
        // meant to explain the names.
        val office = (1..6).map { Calls.Card("c$it", listOf("+34 900 11 22 33")) }
        assertEquals(6, Calls.candidates("900112233", office).size)
    }

    @Test
    fun `somebody with nothing written down yet is still worth naming`() {
        // Measured before this: a card with a number and no rows rang with no
        // notification at all, under a setting called "Tell me who is
        // ringing". The dialer had the number, because these people are only
        // in the phone's address book when the mirror has put them there, and
        // it is off until it is asked for (#242).
        val nothing = Calls.brief(emptyList(), null, CivilDate.ofEpochDay(20_000))
        assertTrue(nothing.empty)

        assertTrue(Calls.worthBriefing(nothing, dialerShowsName = false), "the name is the answer")
        assertFalse(
            Calls.worthBriefing(nothing, dialerShowsName = true),
            "and a second copy of a name already on the screen is noise",
        )
    }

    @Test
    fun `something to say is worth saying whatever the dialer shows`() {
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(
            listOf(item(Kind.ACTIVITY, "happened_at" to CivilDate.ofEpochDay(19_990).toEpochDay() * 86_400, "summary" to "Comida")),
            null,
            today,
        )

        assertTrue(Calls.worthBriefing(brief, dialerShowsName = true))
        assertTrue(Calls.worthBriefing(brief, dialerShowsName = false))
    }

    @Test
    fun `a call that happened is worth writing down`() {
        assertTrue(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.INCOMING, 95, 1_700_000_000)))
        assertTrue(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.OUTGOING, 4, 1_700_000_000)))
    }

    @Test
    fun `a call that did not happen is not`() {
        // Nothing was said, so there is nothing to record as having been said.
        assertFalse(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.MISSED, 0, 1)))
        assertFalse(Calls.worthRecording(Calls.Call("600123456", Calls.Direction.OUTGOING, 0, 1)))
        assertFalse(Calls.worthRecording(Calls.Call("", Calls.Direction.INCOMING, 60, 1)))
    }

    @Test
    fun `the record says when the call was, not when it was filed`() {
        // Tapping the notification the next morning must not move the call to
        // the next morning.
        val call = Calls.Call("600123456", Calls.Direction.INCOMING, 60, 1_700_000_000)
        val row = Calls.record(call, "Llamada de 1 min")
        assertEquals("call", row.string("kind"))
        assertEquals("Llamada de 1 min", row.string("summary"))
        assertEquals(1_700_000_000, row.long("happened_at"))
    }

    @Test
    fun `the briefing counts the days since the last time`() {
        val today = CivilDate.ofEpochDay(20_000)
        val tenDaysAgo = CivilDate.ofEpochDay(19_990).toEpochDay() * 86_400 + 3_600
        val brief = Calls.brief(
            listOf(item(Kind.ACTIVITY, "happened_at" to tenDaysAgo, "summary" to "Comida")),
            null,
            today,
        )
        assertEquals(10, brief.daysSinceLast)
        assertEquals("Comida", brief.lastSummary)
        assertFalse(brief.empty)
    }

    @Test
    fun `the briefing takes the most recent of several`() {
        val today = CivilDate.ofEpochDay(20_000)
        fun at(day: Long) = CivilDate.ofEpochDay(day).toEpochDay() * 86_400
        val brief = Calls.brief(
            listOf(
                item(Kind.ACTIVITY, "happened_at" to at(19_900), "summary" to "Vieja"),
                item(Kind.ACTIVITY, "happened_at" to at(19_998), "summary" to "Reciente"),
                item(Kind.NOTE, "title" to "una nota"),
            ),
            null,
            today,
        )
        assertEquals(2, brief.daysSinceLast)
        assertEquals("Reciente", brief.lastSummary)
    }

    @Test
    fun `the briefing counts what is due with the same rule as the notification`() {
        // Including a birthday: being told it is their birthday while the
        // phone is ringing is most of the value of this whole feature.
        val today = CivilDate.ofEpochDay(20_000)
        val rows = listOf(
            item(Kind.REMINDER, "label" to "Llamar", "next_at" to CivilDate.ofEpochDay(19_999).toEpochDay() * 86_400),
            item(Kind.TASK, "title" to "Devolver el libro", "due_at" to CivilDate.ofEpochDay(20_000).toEpochDay() * 86_400),
        )
        // Her birthday is on her card and in no row at all, which is where
        // every birthday that was imported or synced rather than typed here
        // lives. Counting only rows made this say two while the phone rang on
        // somebody's birthday.
        val ana = Feed.Person("ana", "Ana", null, Triple(1990, today.month, today.day))
        val brief = Calls.brief(rows, ana, today)
        assertEquals(3, brief.due)
        assertEquals(Notify.due(rows, listOf(ana), today).size, brief.due)
        // And without her card the rows are all it can count, which is what
        // the caller gets for not passing one.
        assertEquals(2, Calls.brief(rows, null, today).due)
    }

    @Test
    fun `the briefing says what was written down about them`() {
        // Measured on a device: a card with a note and an open task produced
        // no notification at all while the phone rang, because the briefing
        // looked at neither (#206).
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(
            listOf(
                item(Kind.NOTE, "title" to "Le presté el taladro", "created_at" to 100L),
                item(Kind.TASK, "title" to "Renovar el pasaporte", "due_at" to CivilDate.ofEpochDay(20_021).toEpochDay() * 86_400),
            ),
            null,
            today,
        )
        assertEquals("Le presté el taladro", brief.note)
        assertEquals(listOf("Renovar el pasaporte" to 21L), brief.coming.map { it.label to it.days })
        // Not late, so not counted as if it were.
        assertEquals(0, brief.due)
        assertFalse(brief.empty)
    }

    @Test
    fun `the newest note is the one worth saying`() {
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(
            listOf(
                item(Kind.NOTE, "title" to "Vieja", "created_at" to 100L),
                item(Kind.NOTE, "title" to "Reciente", "created_at" to 900L),
            ),
            null,
            today,
        )
        assertEquals("Reciente", brief.note)
    }

    @Test
    fun `a note written into the body still reads as one`() {
        // Somebody who typed what they meant into the box below the title.
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(listOf(item(Kind.NOTE, "title" to "", "body" to "\nSe muda a Teruel\nY algo más")), null, today)
        assertEquals("Se muda a Teruel", brief.note)
    }

    @Test
    fun `a long note is cut on a word`() {
        val today = CivilDate.ofEpochDay(20_000)
        val long = "Le presté el taladro y la escalera en junio y dijo que las devolvía en agosto"
        val brief = Calls.brief(listOf(item(Kind.NOTE, "title" to long)), null, today)
        val note = brief.note!!
        assertTrue(note.length <= Calls.NOTE_CHARS + 1, note)
        assertTrue(note.endsWith("…"), note)
        // On a space, not mid-word.
        assertTrue(long.startsWith(note.dropLast(1)), note)
        assertFalse(note.dropLast(1).endsWith(" "), note)
    }

    @Test
    fun `what is already late is not also named as coming`() {
        // It is counted above as something due; saying it twice, once as a
        // number and once by name, reads as two different things.
        val today = CivilDate.ofEpochDay(20_000)
        val rows = listOf(
            item(Kind.TASK, "title" to "Devolver el libro", "due_at" to CivilDate.ofEpochDay(19_998).toEpochDay() * 86_400),
            item(Kind.TASK, "title" to "Renovar el pasaporte", "due_at" to CivilDate.ofEpochDay(20_030).toEpochDay() * 86_400),
        )
        val brief = Calls.brief(rows, null, today)
        assertEquals(1, brief.due)
        assertEquals(listOf("Renovar el pasaporte"), brief.coming.map { it.label })
    }

    @Test
    fun `a done task is not coming and a bounded number of them is`() {
        val today = CivilDate.ofEpochDay(20_000)
        fun task(n: Int, day: Long) =
            item(Kind.TASK, "title" to "T$n", "due_at" to CivilDate.ofEpochDay(day).toEpochDay() * 86_400)
        val rows = listOf(
            item(Kind.TASK, "title" to "Hecha", "due_at" to CivilDate.ofEpochDay(20_005).toEpochDay() * 86_400, "completed_at" to 10L),
        ) + (1..5).map { task(it, 20_000L + it) }
        val brief = Calls.brief(rows, null, today)
        assertEquals(Calls.COMING, brief.coming.size)
        // Soonest first, and the finished one is nobody's business now.
        assertEquals(listOf("T1", "T2"), brief.coming.map { it.label })
    }

    @Test
    fun `an open task with no date is still something to mention`() {
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(listOf(item(Kind.TASK, "title" to "Preguntarle por la obra")), null, today)
        assertEquals(listOf("Preguntarle por la obra" to null), brief.coming.map { it.label to it.days })
        assertFalse(brief.empty)
    }

    @Test
    fun `an unsettled debt is said and a settled one is not`() {
        // The one fact here with money in it, and the one that must not be
        // said carelessly: a debt that was paid back and announced anyway is
        // the app saying something that stopped being true (#208).
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(
            listOf(
                item(Kind.DEBT, "reason" to "El taladro", "amount" to 2_000L, "currency" to "EUR", "direction" to "they_owe"),
                item(Kind.DEBT, "reason" to "Ya pagada", "amount" to 90_000L, "currency" to "EUR", "direction" to "they_owe", "status" to "settled"),
            ),
            null,
            today,
        )
        assertEquals(listOf(2_000L), brief.debts.map { it.minor })
        assertTrue(brief.debts.single().theyOwe)
        assertFalse(brief.empty)
    }

    @Test
    fun `both directions are said, because neither is true of the other`() {
        // Owed fifty and owing two hundred is not one number. Saying the
        // larger alone would answer the wrong question.
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(
            listOf(
                item(Kind.DEBT, "reason" to "La cena", "amount" to 5_000L, "direction" to "they_owe"),
                item(Kind.DEBT, "reason" to "El viaje", "amount" to 20_000L, "direction" to "i_owe"),
            ),
            null,
            today,
        )
        // Owed to you first.
        assertEquals(listOf(true, false), brief.debts.map { it.theyOwe })
        assertEquals(listOf(5_000L, 20_000L), brief.debts.map { it.minor })
    }

    @Test
    fun `the largest of several the same way stands for them`() {
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(
            (1..3).map { item(Kind.DEBT, "reason" to "D$it", "amount" to it * 1_000L, "direction" to "they_owe") },
            null,
            today,
        )
        assertEquals(listOf(3_000L), brief.debts.map { it.minor })
    }

    @Test
    fun `a debt with no amount is still a debt`() {
        // The form allows recording that something is owed without saying how
        // much, and that is still worth knowing before answering.
        val today = CivilDate.ofEpochDay(20_000)
        val brief = Calls.brief(listOf(item(Kind.DEBT, "reason" to "Le debo una", "direction" to "i_owe")), null, today)
        assertEquals(1, brief.debts.size)
        assertNull(brief.debts.single().minor)
        assertFalse(brief.debts.single().theyOwe)
        assertFalse(brief.empty)
    }

    @Test
    fun `the summary never arrives without its day`() {
        // Why `lastSummary` is allowed to stay out of `empty`: both are read
        // off the same recorded conversation, so a card cannot hold the words
        // of one without holding when it happened. The gate for #206 takes
        // that as given and this is what makes it true.
        val today = CivilDate.ofEpochDay(20_000)
        val briefs = listOf(
            Calls.brief(emptyList(), null, today),
            Calls.brief(listOf(item(Kind.ACTIVITY, "summary" to "Sin fecha")), null, today),
            Calls.brief(listOf(item(Kind.ACTIVITY, "happened_at" to 100L)), null, today),
            Calls.brief(listOf(item(Kind.ACTIVITY, "happened_at" to 100L, "summary" to "Comida")), null, today),
        )
        for (b in briefs) if (b.lastSummary != null) assertNotNull(b.daysSinceLast, b.toString())
    }

    @Test
    fun `somebody with nothing on their card gets no briefing`() {
        // Rather than a notification that says nothing, which is worse than no
        // notification at all.
        val brief = Calls.brief(emptyList(), null, CivilDate.ofEpochDay(20_000))
        assertTrue(brief.empty)
        assertNull(brief.daysSinceLast)
        assertEquals(0, brief.due)
    }
}
