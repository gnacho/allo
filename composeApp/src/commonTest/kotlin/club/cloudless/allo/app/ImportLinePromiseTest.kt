package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the one line above the import list is allowed to say.
 *
 * It is the only sentence on that screen that says what the button is about to
 * do, and it was chosen by how many address books the app has. Measured on a
 * device with one book, a phone contact called `Nuevo Vecino` nobody here
 * knows and a phone contact called `Marta Gil` whose card is already here with
 * nothing but a name: the header read "They will be copied to This phone" two
 * lines above "Tick one and it is completed instead of copied again", about
 * the same person (#306). With a second book and nothing else changed, the
 * same screen said the true thing, so the sentence existed and the book count
 * was all that stood in front of it.
 *
 * A card already here is completed where it lives, whether there is one book
 * or ten (#288, #294). These four cases are the whole of it, and they are
 * tested here rather than on the screen because the condition used to live
 * inside a `LazyColumn` item, where no test could reach it - which is how
 * #294's reasoning went unchallenged.
 */
class ImportLinePromiseTest {
    @Test
    fun `somebody new and nobody to complete is a copy and nothing else`() {
        assertEquals(ImportLine.COPYING, importLine(anyNew = true, anyCompleting = false))
    }

    @Test
    fun `somebody new and somebody to complete says both halves`() {
        assertEquals(
            ImportLine.COPYING_AND_COMPLETING,
            importLine(anyNew = true, anyCompleting = true),
        )
    }

    @Test
    fun `nobody new copies nothing anywhere, whatever the book count`() {
        // #306 itself: this came out as the sentence naming a destination,
        // because the only question asked was how many books there were.
        assertEquals(ImportLine.COMPLETING_ONLY, importLine(anyNew = false, anyCompleting = true))
    }

    @Test
    fun `everybody here already with everything the phone knows promises no copying`() {
        // Measured with the address-book mirror on, so the phone held nothing
        // but this app's own three people: every row said "Already has
        // everything the phone knows" under a header naming where they would
        // be copied to.
        assertEquals(ImportLine.NOTHING, importLine(anyNew = false, anyCompleting = false))
    }
}
