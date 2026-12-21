package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Back when a screen is in a mode rather than on a page (#118).
 *
 * On Android back is how people leave a mode. A back that navigated away
 * instead would throw away the selection and the place in the list at once,
 * which is the one thing somebody who has ticked fifteen people cannot afford.
 */
class NavigatorBackTest {
    @Test
    fun `back leaves the mode first and the screen second`() {
        val nav = Navigator()
        nav.go(Screen.Contact("/carddav/u/work/ada.vcf"))
        var selecting = true
        nav.closeFirst = { if (selecting) { selecting = false; true } else false }

        assertTrue(nav.back(), "handled")
        assertFalse(selecting, "the selection is what closed")
        assertEquals(Screen.Contact("/carddav/u/work/ada.vcf"), nav.current, "and the screen stayed")

        assertTrue(nav.back())
        assertEquals(Screen.Home, nav.current, "the second press navigates")
    }

    @Test
    fun `a mode that has nothing to close does not swallow the press`() {
        val nav = Navigator()
        nav.go(Screen.Upcoming)
        nav.closeFirst = { false }

        assertTrue(nav.back())

        assertEquals(Screen.Home, nav.current)
    }

    @Test
    fun `without a mode back is exactly what it was`() {
        val nav = Navigator()

        assertFalse(nav.back(), "nothing to go back to: the platform closes the app")
        assertEquals(Screen.Home, nav.current)
    }

    @Test
    fun `the last screen with a mode on it still refuses to close the app twice`() {
        // Home with a selection: back closes the selection, and the next press
        // reports that there is nowhere left to go, rather than closing the app
        // while people are still looking at what they ticked.
        val nav = Navigator()
        var selecting = true
        nav.closeFirst = { if (selecting) { selecting = false; true } else false }

        assertTrue(nav.back())
        assertFalse(selecting)
        assertFalse(nav.back(), "now the platform may close it")
    }
}
