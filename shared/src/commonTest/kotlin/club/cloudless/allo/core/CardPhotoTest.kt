package club.cloudless.allo.core

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The photo a card already carries, read without fetching anything (#336).
 *
 * The bytes here are the start of a JPEG and some filler rather than a real
 * picture: whether they decode is the platform's question, and this is only
 * about getting them out of the card intact.
 */
class CardPhotoTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
        ByteArray(200) { (it * 7).toByte() }
    private val b64 = Base64.encode(jpeg)

    private fun card(vararg lines: String) = VCard.parse(
        (listOf("BEGIN:VCARD", "VERSION:3.0", "UID:ada", "FN:Ada") + lines + "END:VCARD").joinToString("\r\n"),
    )

    @Test
    fun `a vCard 3 photo written into the card is read`() {
        assertContentEquals(jpeg, CardPhoto.of(card("PHOTO;ENCODING=b;TYPE=JPEG:$b64")))
    }

    @Test
    fun `a vCard 2 photo, the type written bare, is read`() {
        assertContentEquals(jpeg, CardPhoto.of(card("PHOTO;ENCODING=BASE64;JPEG:$b64")))
    }

    @Test
    fun `a vCard 4 data uri is read`() {
        assertContentEquals(jpeg, CardPhoto.of(card("PHOTO:data:image/jpeg;base64,$b64")))
    }

    @Test
    fun `a photo folded over many lines comes back whole`() {
        // What every server sends: lines of 75 octets, each continuation
        // starting with a space.
        val folded = card("PHOTO;ENCODING=b;TYPE=JPEG:$b64").write()
        assertTrue(folded.lines().size > 5, "the photo should have been folded")
        assertContentEquals(jpeg, CardPhoto.of(VCard.parse(folded)))
    }

    @Test
    fun `whitespace inside the base64 is not part of the picture`() {
        // Continuation lines indented by more than the one space unfolding
        // takes away, as some writers do.
        val text = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Ada\r\nPHOTO;ENCODING=b;TYPE=JPEG:" +
            b64.chunked(60).joinToString("\r\n   ") + "\r\nEND:VCARD\r\n"
        assertContentEquals(jpeg, CardPhoto.of(VCard.parse(text)))
    }

    @Test
    fun `missing padding is the same picture`() {
        assertContentEquals(jpeg, CardPhoto.of(card("PHOTO;ENCODING=b;TYPE=JPEG:${b64.trimEnd('=')}")))
    }

    @Test
    fun `a photo somewhere else is not fetched, and is no photo`() {
        assertNull(CardPhoto.of(card("PHOTO;VALUE=uri:https://example.org/ada.jpg")))
        assertNull(CardPhoto.of(card("PHOTO:https://example.org/ada.jpg")))
        assertNull(CardPhoto.of(card("PHOTO;MEDIATYPE=image/jpeg:http://example.org/ada.jpg")))
        assertNull(CardPhoto.of(card("PHOTO;VALUE=URI;TYPE=JPEG:cid:ada@example.org")))
    }

    @Test
    fun `the first inline photo wins over a link before it`() {
        val c = card("PHOTO;VALUE=uri:https://example.org/ada.jpg", "PHOTO:data:image/jpeg;base64,$b64")
        assertContentEquals(jpeg, CardPhoto.of(c))
    }

    @Test
    fun `broken base64 is no photo rather than an error`() {
        assertNull(CardPhoto.of(card("PHOTO;ENCODING=b;TYPE=JPEG:not*base64!at all")))
        assertNull(CardPhoto.of(card("PHOTO;ENCODING=b;TYPE=JPEG:")))
        assertNull(CardPhoto.of(card("PHOTO:data:image/jpeg;base64,%%%")))
        assertNull(CardPhoto.of(card("PHOTO:data:image/jpeg;base64")))
    }

    @Test
    fun `a data uri that is not a base64 image is no photo`() {
        assertNull(CardPhoto.of(card("PHOTO:data:text/plain;base64,${Base64.encode("hola".encodeToByteArray())}")))
        assertNull(CardPhoto.of(card("PHOTO:data:image/svg+xml,%3Csvg%3E")))
    }

    @Test
    fun `a card without a photo has none`() {
        assertNull(CardPhoto.of(card("TEL:+34600111222")))
    }

    @Test
    fun `a photo larger than any contact photo is not decoded`() {
        val huge = Base64.encode(ByteArray(CardPhoto.MAX_BYTES + 3))
        assertNull(CardPhoto.of(card("PHOTO;ENCODING=b;TYPE=JPEG:$huge")))
    }

    @Test
    fun `editing the card keeps the photo it shows`() {
        // VCard has kept PHOTO on write-back since the start; showing it must
        // not be the change that loses it.
        val c = card("PHOTO;ENCODING=b;TYPE=JPEG:$b64").rename("Ada Lovelace")
        val back = VCard.parse(c.write())
        assertContentEquals(jpeg, CardPhoto.of(back))
        assertTrue(back.write().contains("PHOTO;ENCODING=b;TYPE=JPEG:"))
    }
}
