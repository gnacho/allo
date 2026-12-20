package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The first tests in this module, and they exist because #69 was right: these
 * two functions draw a circle on nearly every screen, have no Compose in them
 * at all, and nothing had ever looked at them.
 */
class AvatarTest {
    @Test
    fun `initials read a name the way a person would`() {
        assertEquals("AR", initials("Ana Ruiz"))
        // The first and the LAST word, not the first two: the last word is the
        // family name in the order this app's cards are written.
        assertEquals("MG", initials("María José García"))
        assertEquals("AN", initials("Ana"))
        assertEquals("?", initials(""))
        assertEquals("?", initials("   "))
        assertEquals("AR", initials("  Ana   Ruiz  "))
        assertEquals("AR", initials("ana ruiz"))
    }

    @Test
    fun `a one letter name is one letter, not padded and not crashed`() {
        assertEquals("Q", initials("Q"))
        assertEquals("AB", initials("A B"))
    }

    @Test
    fun `initials are never more than two letters wide`() {
        // The circle has room for two. Uppercasing can make a letter wider
        // than itself - German ß becomes SS - so a name starting with one used
        // to come out three letters wide and overflow the circle.
        for (name in listOf("ßeta", "Straße", "ßa ßb", "ﬁn", "Ana Ruiz", "Ana", "Q", "")) {
            assertTrue(initials(name).length <= 2, "initials(${name.let { "\"$it\"" }}) = ${initials(name)}")
        }
    }

    @Test
    fun `an initial is a whole character, not half of one`() {
        // Taking one UTF-16 unit off an emoji takes half a surrogate pair,
        // which renders as a tofu box rather than as the emoji. Somebody
        // naming a contact with one is unusual, but a broken glyph in the
        // circle looks like the app is broken, which is worse than unusual.
        assertEquals("😀L", initials("😀 Luis"))
        assertEquals("😀", initials("😀"))
    }

    @Test
    fun `the same seed always gets the same colour, and a different one usually does not`() {
        // Nothing is stored, so the colour has to come back out of the name
        // every time or a contact changes colour between screens.
        assertEquals(avatarColor("ana-uid-1"), avatarColor("ana-uid-1"))
        val spread = listOf("ana", "luis", "marta", "pedro", "sara", "tomás", "ada", "nuria")
            .map { avatarColor(it) }.toSet()
        assertTrue(spread.size >= 4, "eight names landed on ${spread.size} colours")
    }

    @Test
    fun `no seed picks a colour outside the palette`() {
        // The hash is masked, and this says why that matters: an unmasked
        // 32-bit hash goes negative, and a negative index is a crash on a
        // screen somebody opened, not a test failure here.
        for (i in 0..5_000) {
            val index = avatarIndex(seedHash("c$i-${i * 7919}"))
            assertTrue(index in AVATAR_COLORS.indices, "index $index for c$i")
        }
        assertTrue(avatarIndex(Int.MIN_VALUE) in AVATAR_COLORS.indices, "Int.MIN_VALUE")
        assertTrue(avatarIndex(-1) in AVATAR_COLORS.indices)
        assertTrue(avatarIndex(0) in AVATAR_COLORS.indices)
    }

    @Test
    fun `an empty seed still gets a colour`() {
        // The screens pass "?" for somebody with no name, but not all of them
        // do, and the one that forgets must not get a different circle.
        assertEquals(avatarColor("?"), avatarColor(""))
    }
}
