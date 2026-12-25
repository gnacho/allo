package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * What keeps a scrolling list from decoding the same photos again (#336).
 */
class PhotoCacheTest {
    @Test
    fun `a photo decoded once is not decoded again while its bytes are the same`() {
        val c = PhotoCache<String>()
        c.put("ada|120", 7, "ada")
        assertEquals("ada", c.known("ada|120", 7)?.picture)
    }

    @Test
    fun `new bytes on the card are a new photo, the old one shown meanwhile`() {
        val c = PhotoCache<String>()
        c.put("ada|120", 7, "old")
        assertNull(c.known("ada|120", 8))
        assertEquals("old", c.latest("ada|120"))
    }

    @Test
    fun `a photo that would not decode is remembered as none`() {
        // Or a corrupt photo is decoded, and fails, every time the list moves.
        val c = PhotoCache<String>()
        c.put("ada|120", 7, null)
        val known = assertNotNull(c.known("ada|120", 7))
        assertNull(known.picture)
    }

    @Test
    fun `the least recently shown goes first when the cache is full`() {
        val c = PhotoCache<String>(capacity = 2)
        c.put("a", 1, "a")
        c.put("b", 1, "b")
        c.known("a", 1)
        c.put("c", 1, "c")
        assertEquals(2, c.size)
        assertEquals("a", c.latest("a"))
        assertNull(c.latest("b"))
        assertEquals("c", c.latest("c"))
    }

    @Test
    fun `a card that lost its photo shows none`() {
        val c = PhotoCache<String>()
        c.put("ada|120", 7, "ada")
        c.forget("ada|120")
        assertNull(c.latest("ada|120"))
    }
}
