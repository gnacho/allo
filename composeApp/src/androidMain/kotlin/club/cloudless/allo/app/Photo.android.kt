package club.cloudless.allo.app

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Bounds first, then the image subsampled by a power of two, which the
 * decoder does while reading rather than after: a camera original on a card
 * never exists in memory at full size.
 */
internal actual fun decodePhoto(bytes: ByteArray, side: Int): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val shorter = minOf(bounds.outWidth, bounds.outHeight)
    if (shorter <= 0) return null
    var sample = 1
    while (shorter / (sample * 2) >= side) sample *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        ?.asImageBitmap()
}.getOrNull()
