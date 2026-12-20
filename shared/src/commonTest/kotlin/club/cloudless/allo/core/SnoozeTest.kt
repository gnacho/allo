package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Putting something off has one way of being wrong that nobody would notice
 * until it mattered: the thing never comes back. So what is tested here is
 * that it does come back, exactly once, on the day it was promised for.
 */
class SnoozeTest {
    private val today = 20_000L

    @Test
    fun `nothing is hidden until it is put off`() {
        assertFalse(Snooze.State().hidden("r1", today))
    }

    @Test
    fun `put off today, silent today, back tomorrow`() {
        // The whole promise in three lines: not now, and not a day longer.
        val s = Snooze.State().putOff("r1", today)
        assertTrue(s.hidden("r1", today), "it was just put off")
        assertFalse(s.hidden("r1", today + 1), "tomorrow is when it was promised for")
        assertFalse(s.hidden("r1", today + 7), "and it stays back, rather than hiding again")
    }

    @Test
    fun `putting one off says nothing about the others`() {
        val s = Snooze.State().putOff("r1", today)
        assertFalse(s.hidden("r2", today))
    }

    @Test
    fun `the offer runs out, the reminder does not`() {
        // After the limit the action stops being shown, which is the app
        // declining to help somebody avoid something forever. The last day it
        // was put off to is still honoured - it is an answer already given.
        var s = Snooze.State()
        repeat(Snooze.LIMIT) { round ->
            assertTrue(s.canPutOff("r1"), "round $round should still be offered")
            s = s.putOff("r1", today + round)
        }
        assertFalse(s.canPutOff("r1"), "the ${Snooze.LIMIT + 1}th time is not offered")
        assertEquals(Snooze.LIMIT, s.times("r1"))
        assertFalse(s.hidden("r1", today + Snooze.LIMIT), "it comes back the morning after the last one")
    }

    @Test
    fun `finishing something forgets that it was ever put off`() {
        // Otherwise a repeating reminder put off three times in March would
        // arrive in April with no way to put it off at all.
        val s = Snooze.State().putOff("r1", today).forget("r1")
        assertFalse(s.hidden("r1", today))
        assertTrue(s.canPutOff("r1"))
        assertEquals(0, s.times("r1"))
    }

    @Test
    fun `an expired note is kept, because it holds the count`() {
        // The one that would turn the limit into a decoration: if yesterday's
        // note were dropped for being spent, every morning would be round one.
        val s = Snooze.State().putOff("r1", today)
        val later = s.pruned(today + 1, due = setOf("r1"))
        assertEquals(1, later.times("r1"))
    }

    @Test
    fun `a note about something long gone is dropped`() {
        val s = Snooze.State(mapOf("old" to Snooze.Entry(today - 400, 2), "live" to Snooze.Entry(today - 1, 1)))
        val pruned = s.pruned(today, due = setOf("live"))
        assertEquals(setOf("live"), pruned.entries.keys)
    }

    @Test
    fun `something due today survives the prune however old its note is`() {
        // Due and ancient at once: a yearly reminder put off last December.
        val s = Snooze.State(mapOf("r1" to Snooze.Entry(today - 364, 1)))
        assertEquals(1, s.pruned(today, due = setOf("r1")).times("r1"))
    }

    @Test
    fun `what is stored comes back as what was stored`() {
        val s = Snooze.State(mapOf("r1" to Snooze.Entry(20_001, 1), "r2" to Snooze.Entry(20_050, 3)))
        assertEquals(s, Snooze.decode(Snooze.encode(s)))
    }

    @Test
    fun `an id with a separator in it survives the trip`() {
        // Ids are the rows' own, not this file's invention, so one of them
        // having a pipe in it is a thing that can happen rather than a thing
        // to assume away.
        val s = Snooze.State(mapOf("weird|id|here" to Snooze.Entry(20_001, 2)))
        assertEquals(s, Snooze.decode(Snooze.encode(s)))
    }

    @Test
    fun `rubbish in the stored set is ignored rather than fatal`() {
        // What a hand-edited preferences file, or an older format, looks like.
        val state = Snooze.decode(setOf("", "|", "nonsense", "x|1|r1", "20001|y|r2", "20001|1|", "20002|1|r3"))
        assertEquals(setOf("r3"), state.entries.keys)
    }
}
