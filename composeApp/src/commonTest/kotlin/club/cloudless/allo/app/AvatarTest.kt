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
    fun `an accent written separately stays on its letter`() {
        // "é" comes two ways: one character, or `e` with the accent as its own
        // character after it. Several address books export the second, so this
        // is ordinary Spanish and French names, not a trick input. Counting
        // units gave the accent its own turn and cut the name between the two,
        // so the circle read E and the accent was left behind (#97).
        assertEquals("\u00c9M", initials("\u00e9lodie Martin"))
        assertEquals("E\u0301M", initials("e\u0301lodie Martin"))
        // Both spellings draw the same letter, which is the whole point.
        assertEquals("\u00c9", initials("\u00e9lodie").take(1).uppercase())
        assertEquals("E\u0301L", initials("e\u0301lodie"))
        // And a mark on the second word, which is the other end of the string.
        assertEquals("ME\u0301", initials("Marta e\u0301lodie"))
    }

    @Test
    fun `a flag is one flag or none of it`() {
        // Two regional indicators draw a flag together and two bare letters
        // apart, so taking one is not taking a smaller flag.
        // One word, so two characters of it - the flag and the P, the same
        // rule that reads "Ana" as "AN". Before the fix this came out as the
        // flag alone, and only by accident: the two halves each took a turn
        // and used up both. The issue expected the flag alone because that is
        // what the web client does, and the web client reads a one-word name
        // differently.
        assertEquals("\ud83c\uddea\ud83c\uddf8P", initials("\ud83c\uddea\ud83c\uddf8pa\u00f1a"))
        // Two words, which is where it really broke: half a flag draws as a
        // bare letter E.
        assertEquals("\ud83c\uddea\ud83c\uddf8L", initials("\ud83c\uddea\ud83c\uddf8 Luis"))
        // Exactly two: three in a row are a flag and a stray letter, so the
        // first initial ends after the second one. Swallowing the run whole
        // would put all three in a circle with room for two, which is why this
        // is checked on a two-word name - on one word the cap hides it.
        assertEquals("\ud83c\uddea\ud83c\uddf8L", initials("\ud83c\uddea\ud83c\uddf8\ud83c\uddea Luis"))
    }

    @Test
    fun `an emoji held together by a joiner is not split at the join`() {
        // A family emoji is several people and a joiner between each. Cut at a
        // joiner and it falls into its pieces, which is a worse circle than
        // the one emoji it was meant to be.
        assertEquals("\ud83d\udc68\u200d\ud83d\udc69", initials("\ud83d\udc68\u200d\ud83d\udc69 Familia").take(5))
        // A variation selector is what makes a glyph the emoji one rather than
        // the text one, and it is not a character of its own either.
        assertEquals("\u2764\ufe0fL", initials("\u2764\ufe0f Luis"))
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
