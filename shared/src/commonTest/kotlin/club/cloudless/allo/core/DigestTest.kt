package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When the weekly digest goes out, and who is in it.
 *
 * The rules are here rather than in the worker because "did it buzz twice"
 * and "did it skip a week" are questions that cannot be answered by waiting a
 * fortnight with a phone in hand.
 */
class DigestTest {
    // 2026-12-20 was a Sunday. Everything below counts from there.
    private val sunday = CivilDate(2026, 12, 20)
    private val monday = CivilDate(2026, 12, 21)
    private val SUN = 7
    private val MON = 1

    @Test
    fun `the weekday is worked out, not taken from the phone`() {
        // 1970-01-01 was a Thursday, which is the part that goes wrong.
        assertEquals(4, Notify.weekdayOf(CivilDate(1970, 1, 1)))
        assertEquals(7, Notify.weekdayOf(sunday))
        assertEquals(1, Notify.weekdayOf(monday))
        assertEquals(6, Notify.weekdayOf(CivilDate(2026, 12, 19)))
        // A leap day, because the arithmetic runs through it. Thursday,
        // checked against the system's own calendar rather than counted by
        // hand: the first version of this line said Friday.
        assertEquals(4, Notify.weekdayOf(CivilDate(2024, 2, 29)))
    }

    @Test
    fun `it goes out on the chosen day and not on the others`() {
        assertTrue(Notify.digestDue(sunday, SUN, lastSentDay = null))
        assertFalse(Notify.digestDue(monday, SUN, lastSentDay = null))
    }

    @Test
    fun `it does not go out twice on the same day`() {
        // The worker runs daily, so without this the digest would be sent on
        // every run of the chosen day.
        val sent = sunday.toEpochDay()
        assertFalse(Notify.digestDue(sunday, SUN, lastSentDay = sent))
        assertTrue(Notify.digestDue(sunday.plusDays(7), SUN, lastSentDay = sent))
    }

    @Test
    fun `a week that was missed is caught up, not skipped`() {
        // The phone was off on Sunday. Waiting another week would mean a
        // weekly digest that silently skips weeks.
        val sentLastSunday = sunday.toEpochDay()
        assertFalse(Notify.digestDue(sunday.plusDays(3), SUN, lastSentDay = sentLastSunday))
        assertTrue(Notify.digestDue(sunday.plusDays(8), SUN, lastSentDay = sentLastSunday))
    }

    @Test
    fun `switching it on does not fire one that afternoon`() {
        // Nothing has ever been sent, and today is not the chosen day: the
        // first chosen day is waited for. A notification nobody expected is
        // one nobody asked for.
        assertFalse(Notify.digestDue(monday, SUN, lastSentDay = null))
        assertFalse(Notify.digestDue(monday.plusDays(1), SUN, lastSentDay = null))
        assertTrue(Notify.digestDue(monday.plusDays(6), SUN, lastSentDay = null))
    }

    @Test
    fun `changing the chosen day does not fire a second digest the same week`() {
        // Sent on Sunday, then the day is changed to Monday: Monday is the
        // chosen day and is the day after, so it would fire again were it not
        // for the "already sent" rule.
        val sent = sunday.toEpochDay()
        assertFalse(Notify.digestDue(monday, MON, lastSentDay = sent))
        // And the week after, it settles on the new day.
        assertTrue(Notify.digestDue(monday.plusDays(7), MON, lastSentDay = sent))
    }

    @Test
    fun `a nonsense weekday is clamped rather than silencing the digest`() {
        // It comes out of stored settings, and a digest that never fires
        // because a number was out of range is a feature that looks broken.
        assertTrue(Notify.digestDue(monday, 0, lastSentDay = null))
        assertTrue(Notify.digestDue(sunday, 99, lastSentDay = null))
    }

    // --- Who is in it --------------------------------------------------------

    private fun person(uid: String, cadence: Cadence?) = Feed.Person(uid, uid, cadence)

    private fun activity(uid: String, at: Long) =
        Item("L-$uid", null, Kind.ACTIVITY, "b", uid, jsonObj("summary" to "x", "happened_at" to at), at)

    private val now = 1_800_000_000L
    private fun daysAgo(n: Long) = now - n * 86_400L

    @Test
    fun `the digest counts everybody past their rhythm, not the five the screen shows`() {
        // The home screen takes five, because it is a list somebody reads. A
        // digest that said "5 people" when there were nine would be a lie
        // told by a limit meant for layout.
        val people = (1..9).map { person("p$it", Cadence.WEEKLY) }
        val items = (1..9).map { activity("p$it", daysAgo(30)) }
        assertEquals(9, Feed.overdue(items, people, now).size)
        assertEquals(5, Feed.attention(items, people, CivilDate(2026, 12, 20), now).count { it is Feed.Attention.Stale })
    }

    @Test
    fun `it is the same rule the home screen uses`() {
        // Written twice, the two would disagree the first time one changed,
        // and the digest would chase somebody the app says is fine.
        val people = listOf(person("ana", Cadence.MONTHLY), person("luis", Cadence.YEARLY), person("eva", null))
        val items = listOf(activity("ana", daysAgo(100)), activity("luis", daysAgo(100)), activity("eva", daysAgo(100)))
        val today = CivilDate(2026, 12, 20)
        assertEquals(
            Feed.attention(items, people, today, now).filterIsInstance<Feed.Attention.Stale>().map { it.person.uid },
            Feed.overdue(items, people, now).map { it.person.uid },
        )
    }

    @Test
    fun `somebody with nothing logged is in it, longest silence first`() {
        val people = listOf(person("nada", Cadence.MONTHLY), person("vieja", Cadence.MONTHLY), person("reciente", Cadence.WEEKLY))
        val items = listOf(activity("vieja", daysAgo(200)), activity("reciente", daysAgo(8)))
        assertEquals(listOf("nada", "vieja", "reciente"), Feed.overdue(items, people, now).map { it.person.uid })
    }

    @Test
    fun `nobody without a rhythm is ever in it`() {
        val people = listOf(person("fontanero", null))
        assertTrue(Feed.overdue(listOf(activity("fontanero", daysAgo(3000))), people, now).isEmpty())
        // And nobody inside their rhythm either, which is what makes it
        // possible for the digest to be absent some weeks.
        assertTrue(Feed.overdue(listOf(activity("ana", daysAgo(3))), listOf(person("ana", Cadence.WEEKLY)), now).isEmpty())
    }
}
