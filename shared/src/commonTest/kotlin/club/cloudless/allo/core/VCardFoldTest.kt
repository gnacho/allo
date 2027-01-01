package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Long lines are folded between characters, and an emoji is one character. */
class VCardFoldTest {
    @Test
    fun `an emoji survives wherever the line is folded`() {
        for (n in 0..80) {
            val note = "a".repeat(n) + "\uD83D\uDE00 end"
            val wire = VCard.create("u1", "Ana").also { it.set("NOTE", note) }.write().encodeToByteArray()

            assertEquals(note, VCard.parse(wire.decodeToString()).note, "with $n letters before it")
            assertTrue(wire.decodeToString().split("\r\n").all { it.encodeToByteArray().size <= 75 })
        }
    }
}
