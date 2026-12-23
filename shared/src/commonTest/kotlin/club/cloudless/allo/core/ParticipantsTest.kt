package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The activity participant list (#59): how a row is read and written, and how
 * the recall and the timeline count it for every participant rather than for
 * the owner alone.
 */
class ParticipantsTest {
    private var n = 0
    private fun item(kind: Kind, contact: String?, vararg f: Pair<String, Any?>) =
        Item("L${++n}", "$n", kind, "/b/", contact, jsonObj(*f), 0)

    @Test
    fun `a row without the field reads as its owner alone`() {
        val data = jsonObj("summary" to "lunch")
        assertEquals(setOf("uid-ada"), Participants.of(data, "uid-ada"))
    }

    @Test
    fun `reading names the owner and every guest`() {
        val data = jsonObj("participants" to listOf("uid-ada", "uid-bob", "uid-carol"))
        assertEquals(setOf("uid-ada", "uid-bob", "uid-carol"), Participants.of(data, "uid-ada"))
    }

    @Test
    fun `the owner is still there when the field leaves it out`() {
        val data = jsonObj("participants" to listOf("uid-bob", "uid-carol"))
        assertEquals(setOf("uid-ada", "uid-bob", "uid-carol"), Participants.of(data, "uid-ada"))
    }

    @Test
    fun `writing puts the owner first and drops blanks and repeats`() {
        assertEquals(
            listOf("uid-ada", "uid-bob", "uid-carol"),
            Participants.list("uid-ada", listOf("uid-bob", " ", "uid-bob", "uid-carol")),
        )
    }

    @Test
    fun `guests are the field minus the owner`() {
        val data = jsonObj("participants" to listOf("uid-ada", "uid-bob", "uid-carol"))
        assertEquals(listOf("uid-bob", "uid-carol"), Participants.guests(data, "uid-ada"))
        assertEquals(emptyList(), Participants.guests(jsonObj(), "uid-ada"))
    }

    @Test
    fun `involves answers by membership`() {
        val data = jsonObj("participants" to listOf("uid-ada", "uid-bob"))
        assertTrue(Participants.involves(data, "uid-ada", "uid-bob"))
        assertFalse(Participants.involves(data, "uid-ada", "uid-carol"))
    }

    @Test
    fun `last activity is counted for every participant`() {
        val items = listOf(
            item(Kind.ACTIVITY, "uid-ada", "happened_at" to 1000L, "participants" to listOf("uid-ada", "uid-bob", "uid-carol")),
            item(Kind.ACTIVITY, "uid-ada", "happened_at" to 500L),
        )
        val last = Feed.lastActivity(items)
        assertEquals(1000L, last["uid-ada"])
        assertEquals(1000L, last["uid-bob"])
        assertEquals(1000L, last["uid-carol"])
    }

    @Test
    fun `an older row still counts for its owner`() {
        val last = Feed.lastActivity(listOf(item(Kind.ACTIVITY, "uid-ada", "happened_at" to 500L)))
        assertEquals(mapOf("uid-ada" to 500L), last)
    }

    @Test
    fun `a row is about every participant`() {
        val i = item(Kind.ACTIVITY, "uid-ada", "participants" to listOf("uid-ada", "uid-bob", "uid-carol"))
        assertEquals(listOf("uid-ada", "uid-bob", "uid-carol"), Feed.peopleIn(i))
        // And an older row is about its owner alone, as it always was.
        assertEquals(listOf("uid-ada"), Feed.peopleIn(item(Kind.ACTIVITY, "uid-ada")))
    }
}
