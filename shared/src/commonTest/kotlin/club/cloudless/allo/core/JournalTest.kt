package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JournalTest {
    @Test
    fun `an entry is about a whole day`() {
        assertEquals(Journal.Problem.NO_DATE, Journal.check(2011, 3, null, "t", "", null))
        assertEquals(Journal.Problem.BAD_DATE, Journal.check(2011, 2, 29, "t", "", null))
        assertNull(Journal.check(2012, 2, 29, "t", "", null))
    }

    @Test
    fun `an entry has something written in it`() {
        assertEquals(Journal.Problem.EMPTY, Journal.check(2026, 1, 2, "  ", "   ", "good"))
        assertNull(Journal.check(2026, 1, 2, "", "went for a walk", null))
        assertNull(Journal.check(2026, 1, 2, "A walk", "", null))
    }

    @Test
    fun `the mood is one of the five, or none at all`() {
        assertEquals(Journal.Problem.UNKNOWN_MOOD, Journal.check(2026, 1, 2, "t", "", "happy"))
        assertNull(Journal.check(2026, 1, 2, "t", "", null))
        assertNull(Journal.check(2026, 1, 2, "t", "", ""))
        for (m in Journal.moods) assertNull(Journal.check(2026, 1, 2, "t", "", m))
        assertEquals(listOf("great", "good", "ok", "down", "awful"), Journal.moods)
        assertTrue(Journal.moods.all { Journal.emojiOf(it).isNotEmpty() })
        assertEquals("", Journal.emojiOf(null))
    }

    @Test
    fun `an entry without a mood is not filed as ok`() {
        val none = Journal.input(2026, 1, 2, "A walk", "", "", emptyList())
        assertEquals(false, none.fields.containsKey("mood"))
        assertEquals("down", Journal.input(2026, 1, 2, "A walk", "", "down", emptyList()).string("mood"))
    }

    @Test
    fun `mentions go out once each`() {
        // The server drops a repeat rather than refusing it, so sending one is
        // a silent difference between what the phone shows and what it kept.
        val e = Journal.input(2026, 1, 2, "", "saw them both", null, listOf("uid-a", " uid-a ", "", "uid-b"))
        assertEquals(listOf("uid-a", "uid-b"), Journal.mentionsOf(e))
        assertTrue(Journal.mentions(e, "uid-b"))
        assertEquals(false, Journal.mentions(e, "uid-c"))
    }

    @Test
    fun `an entry is filed under the day it is about`() {
        val e = Journal.input(2011, 3, 14, "t", "", null, emptyList())
        assertEquals(CivilDate(2011, 3, 14).toEpochDay() * 86_400L, Journal.writtenAbout(e))
        assertNull(Journal.writtenAbout(jsonObj("title" to "t")))
        assertEquals(listOf("year", "month", "day"), e.obj("date")!!.fields.keys.toList())
    }
}
