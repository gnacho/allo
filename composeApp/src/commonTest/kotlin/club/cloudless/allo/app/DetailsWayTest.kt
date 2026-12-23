package club.cloudless.allo.app

import club.cloudless.allo.core.LocalBook
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Which way out the empty Details tab of a card names (#316).
 *
 * It said "Edit the contact on the web to add phones or emails" about every
 * card. Measured on a device: Marta Gil, kept in *This phone*, no phone and no
 * email, was sent to the web with no account connected and again with one
 * connected. Neither has a web copy of her card.
 */
class DetailsWayTest {
    private val work = "/carddav/u/work/"

    @Test
    fun `an account's card is edited on the web`() {
        assertEquals(DetailsWay.WEB, detailsWay(work, canImport = true))
        assertEquals(DetailsWay.WEB, detailsWay(work, canImport = false))
    }

    @Test
    fun `a card kept on this phone is not sent to the web`() {
        assertEquals(DetailsWay.IMPORT, detailsWay(LocalBook.ID, canImport = true))
    }

    @Test
    fun `any book of the phone's own counts, not only the default one`() {
        assertEquals(DetailsWay.IMPORT, detailsWay("local:other/", canImport = true))
    }

    @Test
    fun `where there is nothing to import from, it says so instead of naming the import`() {
        assertEquals(DetailsWay.NOWHERE, detailsWay(LocalBook.ID, canImport = false))
    }
}
