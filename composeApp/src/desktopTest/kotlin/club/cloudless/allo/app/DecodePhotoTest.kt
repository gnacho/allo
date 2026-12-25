package club.cloudless.allo.app

import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A card's photo becomes a picture the size of its circle, or nothing (#336).
 */
class DecodePhotoTest {
    private fun image(w: Int, h: Int, format: EncodedImageFormat = EncodedImageFormat.PNG): ByteArray {
        val s = Surface.makeRasterN32Premul(w, h)
        s.canvas.clear(Color.makeRGB(200, 80, 40))
        return assertNotNull(s.makeImageSnapshot().encodeToData(format)).bytes
    }

    @Test
    fun `a large photo is drawn down to the circle, its shape kept`() {
        val p = assertNotNull(decodePhoto(image(800, 600), 120))
        assertEquals(120, p.height)
        assertEquals(160, p.width)
    }

    @Test
    fun `a jpeg is read as well as a png`() {
        val p = assertNotNull(decodePhoto(image(400, 400, EncodedImageFormat.JPEG), 100))
        assertEquals(100, p.width)
    }

    @Test
    fun `a small photo is not blown up`() {
        val p = assertNotNull(decodePhoto(image(48, 48), 120))
        assertEquals(48, p.width)
    }

    @Test
    fun `bytes that are not an image are no photo rather than a crash`() {
        assertNull(decodePhoto(ByteArray(0), 120))
        assertNull(decodePhoto("not an image at all".encodeToByteArray(), 120))
        // A JPEG that starts right and stops: what a card cut short by a bad
        // copy looks like.
        assertNull(decodePhoto(image(400, 400, EncodedImageFormat.JPEG).copyOf(40), 120))
    }
}
