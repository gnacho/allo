package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the share screen offers somebody who has not picked anybody yet.
 *
 * It is the one screen in this app that arrives holding something nothing else
 * is keeping: another app handed over a text, the intent is spent on opening
 * it, and leaving lands on Home with no way back to it. Measured with a
 * plain-text share into a fresh install, the screen said "Add somebody first
 * and the share will have somewhere to go" and had nothing on it that adds
 * anybody - back, two kind chips and a search box. Doing what it asked and
 * then looking: the contact was there, `select count(*) from item` was 0, and
 * the text was gone (#308).
 *
 * The people list shows the same empty state, under the same title, and offers
 * its way out there, with the reason written beside it: somebody who has just
 * arrived is who needs it most.
 */
class ShareWayOutTest {
    @Test
    fun `nobody at all is offered the first person`() {
        // #308 itself: this was an empty state and nothing else.
        assertEquals(ShareWayOut.ADD_SOMEBODY, shareWayOut(anybody = false, anyMatch = false))
    }

    @Test
    fun `people and somebody matching is a list to tap`() {
        assertEquals(ShareWayOut.PICK, shareWayOut(anybody = true, anyMatch = true))
    }

    @Test
    fun `people but no match is the search to change, not a card to make`() {
        // The line the people list draws too: no match under a query means the
        // search found nobody, not that there is nobody, and a card made from
        // a half-typed name is a card nobody asked for.
        assertEquals(ShareWayOut.NARROW_THE_SEARCH, shareWayOut(anybody = true, anyMatch = false))
    }

    @Test
    fun `nobody at all wins over whatever was typed`() {
        // An empty app with a query in the box is still an empty app: offering
        // "try another part of the name" to somebody with no contacts sends
        // them looking for people who do not exist.
        assertEquals(ShareWayOut.ADD_SOMEBODY, shareWayOut(anybody = false, anyMatch = true))
    }
}
