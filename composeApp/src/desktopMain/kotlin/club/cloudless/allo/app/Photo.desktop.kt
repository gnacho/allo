package club.cloudless.allo.app

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/**
 * Skia has no subsampled decode to reach from here, so the size is read from
 * the header first and anything absurd is refused before a pixel is decoded;
 * the rest is decoded and drawn down to the circle's size, and only that copy
 * is kept.
 */
internal actual fun decodePhoto(bytes: ByteArray, side: Int): ImageBitmap? = runCatching {
    val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
    val w = codec.width
    val h = codec.height
    codec.close()
    if (w <= 0 || h <= 0 || w.toLong() * h > MAX_DECODED_PIXELS) return null
    val image = Image.makeFromEncoded(bytes)
    val scale = side.toFloat() / minOf(w, h)
    if (scale >= 1f) return image.toComposeImageBitmap()
    val sw = maxOf(1, (w * scale).toInt())
    val sh = maxOf(1, (h * scale).toInt())
    val surface = Surface.makeRasterN32Premul(sw, sh)
    surface.canvas.drawImageRect(image, Rect.makeWH(sw.toFloat(), sh.toFloat()))
    surface.makeImageSnapshot().toComposeImageBitmap().also { surface.close(); image.close() }
}.getOrNull()

/** Fifty megapixels, a camera original and then some, decoded whole is two
 *  hundred megabytes: past that the card gets its initials. */
private const val MAX_DECODED_PIXELS = 50_000_000L
