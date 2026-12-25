package club.cloudless.allo.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import club.cloudless.allo.data.Ocrm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// --- Photos on the circles (#336) --------------------------------------------
//
// A card's PHOTO drawn inside somebody's circle, the rhythm ring still around
// it. Only what the card carries inline is shown - see `CardPhoto` for why a
// link to a photo elsewhere is never fetched.
//
// Three things keep a list that scrolls from paying for this:
//
//  - Decoding is off the main thread, and the circle shows the initials until
//    it is done, so a slow photo is a late photo rather than a stutter.
//  - Decoding is to the size of the circle. A phone that took the photo may
//    have put the camera original on the card, and twelve megapixels decoded
//    whole for a circle of forty points is the kind of thing that ends in an
//    out-of-memory on a long list.
//  - What was decoded is kept, keyed by the bytes it came from, so scrolling
//    back up or a sync that touched some other card decodes nothing again.

/**
 * The image in [bytes], scaled down so its shorter side is about [side]
 * pixels and never decoded at full size first when the platform can avoid it.
 * Null for anything that is not an image this platform reads, so a corrupt
 * photo is the initials again rather than a crash on a screen somebody opened.
 */
internal expect fun decodePhoto(bytes: ByteArray, side: Int): ImageBitmap?

/** Large enough for the biggest circle on a dense screen, small enough that a
 *  cache full of them stays a few megabytes. */
internal const val MAX_PHOTO_SIDE = 320

/**
 * The last few pictures decoded, by circle, least recently used out first.
 *
 * A failed decode is remembered too, as a null picture: a corrupt photo would
 * otherwise be decoded again, and fail again, every time the list moved.
 */
internal class PhotoCache<T : Any>(private val capacity: Int = 160) {
    class Known<T>(val picture: T?)

    private class Entry<T>(val hash: Int, val picture: T?)

    private val entries = LinkedHashMap<String, Entry<T>>()

    /** What [key] showed last, whatever it was decoded from - what a circle
     *  draws while the card is read again, so it does not blink. */
    fun latest(key: String): T? = entries[key]?.picture

    /** The picture decoded for [key] from bytes hashing to [hash], if any. */
    fun known(key: String, hash: Int): Known<T>? {
        val e = entries.remove(key) ?: return null
        // Put back at the end: the common LinkedHashMap has no access order,
        // so recency is kept by hand.
        entries[key] = e
        return if (e.hash == hash) Known(e.picture) else null
    }

    fun put(key: String, hash: Int, picture: T?) {
        entries.remove(key)
        entries[key] = Entry(hash, picture)
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    fun forget(key: String) { entries.remove(key) }

    val size: Int get() = entries.size
}

/**
 * The database the circles read photos from. Null where no app is running -
 * a preview, a test - and the circles are initials there.
 */
val LocalOcrm = staticCompositionLocalOf<Ocrm?> { null }

private val photos = PhotoCache<ImageBitmap>()

/**
 * The photo on [uid]'s card, at a size for a circle of [size], or null while
 * it is being read and when there is none.
 *
 * Read again when the data changes, because a sync can bring a new photo; the
 * bytes are hashed so an unchanged photo is not decoded again.
 */
@Composable
internal fun cardPhoto(uid: String, size: Dp): ImageBitmap? {
    val ocrm = LocalOcrm.current ?: return null
    val side = with(LocalDensity.current) { size.roundToPx() }.coerceIn(1, MAX_PHOTO_SIDE)
    val key = "$uid|$side"
    val version by ocrm.version.collectAsState()
    return produceState(photos.latest(key), key, version) {
        val bytes = withContext(Dispatchers.Default) { runCatching { ocrm.photoAnywhere(uid) }.getOrNull() }
        if (bytes == null) {
            photos.forget(key)
            value = null
            return@produceState
        }
        val hash = bytes.contentHashCode()
        photos.known(key, hash)?.let { value = it.picture; return@produceState }
        val picture = withContext(Dispatchers.Default) { decodePhoto(bytes, side) }
        photos.put(key, hash, picture)
        value = picture
    }.value
}
