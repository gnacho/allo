package club.cloudless.allo.core

import kotlin.io.encoding.Base64

/**
 * The picture a card carries, as the bytes of the image file (#336).
 *
 * Cards synced over CardDAV often hold a `PHOTO`, which [VCard] has always
 * kept on write-back and nothing ever showed. Only a photo written into the
 * card itself counts:
 *
 *     PHOTO;ENCODING=b;TYPE=JPEG:/9j/4AAQ…                 (vCard 3.0)
 *     PHOTO;ENCODING=BASE64;JPEG:/9j/4AAQ…                 (vCard 2.1)
 *     PHOTO:data:image/jpeg;base64,/9j/4AAQ…               (vCard 4.0)
 *
 * A `PHOTO` pointing somewhere else - `https://…`, `cid:…` - is left alone on
 * purpose. Fetching it would mean the address book makes requests to servers
 * nobody chose every time a list scrolls, and tells them who is looking at
 * whom. Showing what is already on the phone costs nothing of the kind.
 *
 * Bytes, not a picture: decoding is the platform's business and so is deciding
 * how large to decode. This only says whether the card holds image bytes and
 * hands them over, and anything it cannot read is "no photo", so a broken card
 * falls back to the initials instead of to an error.
 */
object CardPhoto {

    /**
     * What a card can carry and still be worth trying to decode. Far above
     * any contact photo (a few kilobytes to a few hundred), and low enough
     * that a card holding a camera original is not turned into a second copy
     * of it in memory for a circle forty pixels wide.
     */
    const val MAX_BYTES = 4 * 1024 * 1024

    // Padding optional: some writers drop the trailing `=`, and the picture is
    // the same picture without it.
    private val base64 = Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

    /** The first `PHOTO` on [card] that is an inline image, or null. */
    fun of(card: VCard): ByteArray? = card.all("PHOTO").firstNotNullOfOrNull(::of)

    /** The image bytes [p] holds inline, or null when it holds none. */
    fun of(p: VCard.Property): ByteArray? {
        val text = inlineBase64(p) ?: return null
        // Whitespace is not base64 but turns up inside it: a card folded by a
        // writer that indents continuation lines by more than the one space
        // unfolding removes, or one that wraps at 76 the way MIME does.
        val clean = text.filterNot { it.isWhitespace() }
        if (clean.isEmpty() || clean.length / 4L * 3 > MAX_BYTES) return null
        return runCatching { base64.decode(clean) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** The base64 text of an inline photo, or null for a reference to one elsewhere. */
    private fun inlineBase64(p: VCard.Property): String? {
        val v = p.value.trim()
        if (v.startsWith("data:", ignoreCase = true)) {
            // data:[<mediatype>][;base64],<data>. Without `;base64` the data is
            // percent-encoded text, which no photo writer produces.
            val comma = v.indexOf(',')
            if (comma < 0) return null
            val head = v.substring(5, comma)
            if (!head.split(';').any { it.trim().equals("base64", ignoreCase = true) }) return null
            if (!head.substringBefore(';').let { it.isBlank() || it.trim().startsWith("image/", ignoreCase = true) }) return null
            return v.substring(comma + 1)
        }
        val encoded = p.param("ENCODING").any { it.trim().equals("b", true) || it.trim().equals("base64", true) }
        val uri = p.param("VALUE").any { it.trim().equals("uri", true) }
        return v.takeIf { encoded && !uri }
    }
}
