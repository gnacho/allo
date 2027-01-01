package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** A moment is read on the day it was where the phone is, near midnight too. */
class LocalDayTest {
    private val madrid = Zone { 3_600 }
    private val lima = Zone { -5 * 3_600 }

    private fun at(year: Int, month: Int, day: Int, hour: Int) = CivilDate(year, month, day).toEpochDay() * 86_400 + hour * 3_600L

    private fun call(moment: Long) =
        Item("a", null, Kind.ACTIVITY, "local:default/", "ana", jsonObj("summary" to "Call", "happened_at" to moment), 0)

    @Test
    fun `a call just now was today in the briefing`() {
        // Half past midnight in Madrid is still yesterday in UTC, and ten at
        // night in Lima is already tomorrow.
        assertEquals(0, Calls.brief(listOf(call(at(2026, 3, 9, 23))), null, CivilDate(2026, 3, 10), madrid).daysSinceLast)
        assertEquals(0, Calls.brief(listOf(call(at(2026, 3, 11, 3))), null, CivilDate(2026, 3, 10), lima).daysSinceLast)
    }

    @Test
    fun `the timeline puts a call in its local year`() {
        assertEquals(listOf(2027), Feed.timeline(listOf(call(at(2026, 12, 31, 23))), madrid).map { it.first })
    }
}
