package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Whether the people found in the other address books were found by name.
 *
 * The people screen promised one thing about all of them: *"Not in this
 * address book. Somebody by that name is in another one."* Measured on a
 * device with two books, with Lucia Vega - phone `+34611222333`, email
 * `lucia@panaderia.example`, organisation `Panaderia Vega`, address `Calle
 * Mayor 3` - in the book that was not open:
 *
 * | typed | matched on | what was said |
 * |---|---|---|
 * | `Lucia` | the name | by that name - true |
 * | `611222333` | a phone | by that name - **false** |
 * | `lucia@panaderia.example` | an email | by that name - **false** |
 * | `Panaderia` | the organisation | by that name - **false** |
 * | `Calle Mayor` | the address | by that name - **false** |
 *
 * The search matches all of those on purpose - the field says "people, phones,
 * emails" - so the fix is not to search less, nor to say less to everybody
 * (#314). When it *was* the name, saying so is what tells somebody their
 * spelling was fine and the book was wrong.
 */
class FoundByNamePromiseTest {
    @Test
    fun `the name typed is the name found`() {
        assertTrue(foundByName("Lucia", listOf("Lucia Vega")))
    }

    @Test
    fun `a phone number is nobody's name`() {
        // The measured case: this answered "somebody by that name".
        assertFalse(foundByName("611222333", listOf("Lucia Vega")))
    }

    @Test
    fun `an email address is nobody's name`() {
        assertFalse(foundByName("lucia@panaderia.example", listOf("Lucia Vega")))
    }

    @Test
    fun `the place somebody works is not their name`() {
        assertFalse(foundByName("Panaderia", listOf("Lucia Vega")))
    }

    @Test
    fun `a street is not a name either`() {
        assertFalse(foundByName("Calle Mayor", listOf("Lucia Vega")))
    }

    @Test
    fun `part of a surname still counts`() {
        // The search matches a fragment anywhere, and so must this: somebody
        // typing half a name got the book wrong, not the name.
        assertTrue(foundByName("Veg", listOf("Lucia Vega")))
    }

    @Test
    fun `accents and case are read the way the search read them`() {
        // `Names.fold` is what wrote every sort key, and the search folds the
        // query the same way; a second opinion here would disagree with it.
        assertTrue(foundByName("jose", listOf("José Pérez")))
        assertTrue(foundByName("PÉREZ", listOf("José Pérez")))
    }

    @Test
    fun `one of them being a name is enough`() {
        // Two people answered: one by their phone, one by their name. The
        // sentence is true of the second, so it stays.
        assertTrue(foundByName("611222333", listOf("Pedro Soto", "611222333 Fontaneria")))
        assertTrue(foundByName("Lucia", listOf("Marta Gil", "Lucia Vega")))
    }

    @Test
    fun `nobody found says nothing about names`() {
        // Not a case the screen asks about - the hint only exists when there
        // is somebody elsewhere - but a false answer here would be the wrong
        // half of a promise if it ever were.
        assertFalse(foundByName("Lucia", emptyList()))
    }

    @Test
    fun `an empty query is not a name match`() {
        // `Names.matches` answers true for an empty query, by design: a picker
        // with nothing typed shows everybody. Read as "was it the name", that
        // would promise a name nobody typed.
        assertFalse(foundByName("", listOf("Lucia Vega")))
        assertFalse(foundByName("   ", listOf("Lucia Vega")))
    }
}
