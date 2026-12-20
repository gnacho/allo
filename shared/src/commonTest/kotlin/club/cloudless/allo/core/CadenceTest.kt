package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CadenceTest {
    private val today = CivilDate(2026, 12, 20)
    private val now = 1_766_188_800L

    private fun card(vararg lines: String): VCard =
        VCard.parse((listOf("BEGIN:VCARD", "VERSION:3.0", "UID:u", "FN:Quien Sea") + lines + "END:VCARD").joinToString("\r\n"))

    private var n = 0
    private fun item(kind: Kind, contact: String, vararg f: Pair<String, Any?>) =
        Item("L${++n}", n.toLong(), kind, "/b/", contact, jsonObj(*f), 0)
    private fun activity(uid: String, daysAgo: Long) =
        item(Kind.ACTIVITY, uid, "happened_at" to now - daysAgo * 86_400)

    @Test
    fun `a card with no cadence has none`() {
        assertNull(Cadence.of(card()))
    }

    @Test
    fun `a cadence written on a card is read back`() {
        for (c in Cadence.entries) {
            assertEquals(c, Cadence.of(Cadence.put(card(), c)), "${c.wire} did not survive a round trip")
        }
    }

    @Test
    fun `clearing a cadence removes the line rather than writing an empty one`() {
        val cleared = Cadence.put(Cadence.put(card(), Cadence.WEEKLY), null)
        assertNull(Cadence.of(cleared))
        assertTrue(Cadence.PROPERTY !in cleared.write(), "the property is still in the card:\n${cleared.write()}")
    }

    @Test
    fun `everything else on the card survives being given a cadence`() {
        // The whole card is pushed when it is dirty, so a field this app does
        // not model has to come back out exactly as it went in.
        val before = card("TEL;TYPE=CELL:+34600111222", "X-SOMETHING-ELSE:keep me", "NOTE:hola")
        val after = Cadence.put(before, Cadence.YEARLY).write()
        assertTrue("X-SOMETHING-ELSE:keep me" in after, after)
        assertTrue("TEL;TYPE=CELL:+34600111222" in after, after)
    }

    @Test
    fun `a cadence this version does not know reads as none rather than failing`() {
        // The field travels between clients and versions. Refusing to show
        // somebody because of one unreadable line is a worse answer than not
        // chasing them.
        assertNull(Cadence.of(card("${Cadence.PROPERTY}:fortnightly")))
        assertNull(Cadence.of(card("${Cadence.PROPERTY}:")))
    }

    @Test
    fun `the cadence is read whatever case it was written in`() {
        assertEquals(Cadence.MONTHLY, Cadence.of(card("${Cadence.PROPERTY}:Monthly")))
        assertEquals(Cadence.WEEKLY, Cadence.of(card("${Cadence.PROPERTY}: weekly ")))
    }

    @Test
    fun `somebody with no cadence is never stale, however long the silence`() {
        val people = listOf(Feed.Person("a", "Ana"))
        val a = Feed.attention(listOf(activity("a", 4_000)), people, today, now)
        assertEquals(emptyList(), a.filterIsInstance<Feed.Attention.Stale>())
    }

    @Test
    fun `somebody inside their own cadence is not listed`() {
        val people = listOf(Feed.Person("a", "Ana", Cadence.QUARTERLY))
        val a = Feed.attention(listOf(activity("a", 60)), people, today, now)
        assertEquals(emptyList(), a.filterIsInstance<Feed.Attention.Stale>())
    }

    @Test
    fun `the same silence is stale for one person and not for another`() {
        // This is the whole point of the issue: 40 days is nothing for a
        // supplier and too long for a sister.
        val people = listOf(Feed.Person("a", "Ana", Cadence.MONTHLY), Feed.Person("b", "Bruno", Cadence.YEARLY))
        val stale = Feed.attention(listOf(activity("a", 40), activity("b", 40)), people, today, now)
            .filterIsInstance<Feed.Attention.Stale>()
        assertEquals(listOf("Ana"), stale.map { it.person.name })
    }

    @Test
    fun `a cadence with nothing ever logged is listed as never, not as a number`() {
        val people = listOf(Feed.Person("a", "Ana", Cadence.MONTHLY))
        val stale = Feed.attention(emptyList(), people, today, now).filterIsInstance<Feed.Attention.Stale>()
        assertEquals(1, stale.size)
        assertNull(stale[0].days)
    }

    @Test
    fun `never contacted sorts above the longest measured silence`() {
        val people = listOf(Feed.Person("a", "Ana", Cadence.MONTHLY), Feed.Person("b", "Bruno", Cadence.MONTHLY))
        val stale = Feed.attention(listOf(activity("b", 3_000)), people, today, now).filterIsInstance<Feed.Attention.Stale>()
        assertEquals(listOf("Ana", "Bruno"), stale.map { it.person.name })
    }

    @Test
    fun `a note is not contact`() {
        // #67 drew this line and it holds here: filing a link somebody sent is
        // not having spoken to them, so it cannot reset the clock.
        val note = item(Kind.NOTE, "a", "created_at" to now, "body" to "un enlace")
        val people = listOf(Feed.Person("a", "Ana", Cadence.WEEKLY))
        val stale = Feed.attention(listOf(note), people, today, now).filterIsInstance<Feed.Attention.Stale>()
        assertEquals(1, stale.size)
        assertNull(stale[0].days)
    }
}
