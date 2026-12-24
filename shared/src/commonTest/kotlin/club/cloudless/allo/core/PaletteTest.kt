package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A palette has one job it can fail at silently: text nobody can read. Taste
 * is not testable, contrast is, so contrast is what is tested.
 *
 * The thresholds are WCAG's: 4.5 for body text, 3.0 for large text and for
 * things that are shapes rather than words. Material's own palettes are built
 * to clear them, which is the point of staying inside its tones rather than
 * picking colours by eye.
 */
class PaletteTest {
    private fun check(name: String, scheme: Palette.Scheme) {
        for ((what, fg, bg) in scheme.pairs) {
            val r = Contrast.ratio(fg, bg)
            assertTrue(r >= 4.5, "$name: $what is ${fmt(r)}:1, needs 4.5")
        }
    }

    private fun fmt(r: Double): String = ((r * 10).toInt() / 10.0).toString()

    @Test
    fun `the light palette can be read`() = check("light", Palette.light)

    @Test
    fun `the dark palette can be read`() {
        // The one that did not exist until now, and the one most likely to be
        // written by eye at midnight.
        check("dark", Palette.dark)
    }

    @Test
    fun `dark is dark and light is light`() {
        // Cheap, but it is the mistake worth catching: a dark scheme whose
        // surface was copied from the light one and never changed.
        assertTrue(Contrast.luminance(Palette.light.surface) > 0.8, "light surface should be near white")
        assertTrue(Contrast.luminance(Palette.dark.surface) < 0.05, "dark surface should be near black")
    }

    @Test
    fun `the accent keeps its hue between the two`() {
        // Same colour, different tone: if the dark accent drifted to another
        // hue the app would look like a different app at night.
        assertEquals(hue(Palette.light.primary), hue(Palette.dark.primary), absoluteTolerance = 12.0)
    }

    @Test
    fun `every accent can be read, in both schemes`() {
        // The whole point of letting somebody choose: a choice that cannot be
        // read is a bug the person who made it will blame on the app.
        for (accent in Palette.Accent.entries) {
            check("${accent.name} light", Palette.light(accent))
            check("${accent.name} dark", Palette.dark(accent))
        }
    }

    @Test
    fun `every accent keeps its hue between the two`() {
        for (accent in Palette.Accent.entries) {
            val light = hue(Palette.light(accent).primary)
            val dark = hue(Palette.dark(accent).primary)
            val apart = kotlin.math.abs(light - dark).let { if (it > 180) 360 - it else it }
            assertTrue(apart <= 12.0, "${accent.name}: light and dark are ${fmt(apart)} degrees apart in hue")
        }
    }

    @Test
    fun `the default scheme is the default accent`() {
        // The literals in `light` and `dark` exist twice: once there, because
        // the build checks them against colors.xml, and once in the accent.
        // Two copies of a number drift; this is the one thing holding them.
        assertEquals(Palette.light(Palette.Accent.DEFAULT), Palette.light)
        assertEquals(Palette.dark(Palette.Accent.DEFAULT), Palette.dark)
    }

    @Test
    fun `an unknown accent falls back instead of failing`() {
        // What a stored name turns into after an upgrade removes a colour, or
        // after somebody edits the preferences file by hand.
        assertEquals(Palette.Accent.DEFAULT, Palette.Accent.of(null))
        assertEquals(Palette.Accent.DEFAULT, Palette.Accent.of("CHARTREUSE"))
        assertEquals(Palette.Accent.BLUE, Palette.Accent.of("BLUE"))
    }

    @Test
    fun `the letters in every circle can be read`() {
        // One pair per circle covers both schemes: night swaps the two tones,
        // and contrast does not care which of them is behind.
        for ((i, t) in Palette.avatars.withIndex()) {
            val r = Contrast.ratio(t.pale, t.deep)
            assertTrue(r >= 4.5, "avatar $i is ${fmt(r)}:1, needs 4.5")
        }
    }

    @Test
    fun `the ring of somebody late can be seen`() {
        for (s in listOf(Palette.light, Palette.dark)) {
            assertTrue(Contrast.ratio(s.late, s.card) >= 3.0, "on a card")
            assertTrue(Contrast.ratio(s.late, s.surface) >= 3.0, "on the page")
            assertTrue(Contrast.ratio(s.outline, s.card) >= 3.0, "the dashed one, on a card")
        }
    }

    /** Degrees on the colour wheel, which is all that is compared here. */
    private fun hue(argb: Long): Double {
        val r = ((argb shr 16) and 0xFF) / 255.0
        val g = ((argb shr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        if (d == 0.0) return 0.0
        val h = when (max) {
            r -> 60 * (((g - b) / d) % 6)
            g -> 60 * (((b - r) / d) + 2)
            else -> 60 * (((r - g) / d) + 4)
        }
        return if (h < 0) h + 360 else h
    }

    @Test
    fun `contrast is the WCAG one`() {
        // Black on white is 21:1 and a colour against itself is 1:1. If these
        // two move, the thresholds above stop meaning anything.
        assertEquals(21.0, Contrast.ratio(0xFF000000, 0xFFFFFFFF), 0.01)
        assertEquals(1.0, Contrast.ratio(0xFF0B57D0, 0xFF0B57D0), 0.001)
    }
}
