package club.cloudless.allo.core

import kotlin.math.pow

/**
 * The app's colours, as numbers rather than as a theme.
 *
 * They live here because a colour is a value like any other, and a value can
 * be checked: the one thing a palette has to get right is that text can be
 * read on what is behind it, and that is arithmetic, not taste. The Compose
 * theme turns these into a `ColorScheme`.
 *
 * The dark set is derived from the light one rather than chosen separately -
 * same hues, the Material tones swapped around, so the app looks like itself
 * at night instead of like a different app.
 */
object Palette {
    /** 0xAARRGGBB, which is what Compose's `Color(Long)` takes. */
    data class Scheme(
        val primary: Long,
        val onPrimary: Long,
        val primaryContainer: Long,
        val onPrimaryContainer: Long,
        val secondaryContainer: Long,
        val onSecondaryContainer: Long,
        val tertiary: Long,
        val surface: Long,
        val onSurface: Long,
        val surfaceVariant: Long,
        val onSurfaceVariant: Long,
        val outline: Long,
        val outlineVariant: Long,
    ) {
        /** Every pair that ends up as text or an icon on a background. */
        val pairs: List<Triple<String, Long, Long>> get() = listOf(
            Triple("onPrimary on primary", onPrimary, primary),
            Triple("onPrimaryContainer on primaryContainer", onPrimaryContainer, primaryContainer),
            Triple("onSecondaryContainer on secondaryContainer", onSecondaryContainer, secondaryContainer),
            Triple("onSurface on surface", onSurface, surface),
            Triple("onSurfaceVariant on surfaceVariant", onSurfaceVariant, surfaceVariant),
            Triple("tertiary on surface", tertiary, surface),
            Triple("primary on surface", primary, surface),
        )
    }

    /** The mockup's palette: Material 3 with a blue accent. */
    val light = Scheme(
        primary = 0xFF0B57D0,
        onPrimary = 0xFFFFFFFF,
        primaryContainer = 0xFFD6E3FF,
        onPrimaryContainer = 0xFF0B4A8F,
        secondaryContainer = 0xFFC4EED0,
        onSecondaryContainer = 0xFF0F5223,
        tertiary = 0xFF8C5000,
        surface = 0xFFFAFBFF,
        onSurface = 0xFF1A1C1E,
        surfaceVariant = 0xFFECEEF3,
        onSurfaceVariant = 0xFF44474E,
        outline = 0xFFC4C6D0,
        outlineVariant = 0xFFE1E3EA,
    )

    /**
     * The same hues at night. Light and dark are not each other's inverse in
     * Material: the accent gets lighter rather than the background getting
     * darker, because a saturated blue that reads on white glows on black.
     */
    val dark = Scheme(
        primary = 0xFFAAC7FF,
        onPrimary = 0xFF002E69,
        primaryContainer = 0xFF004395,
        onPrimaryContainer = 0xFFD6E3FF,
        secondaryContainer = 0xFF28513A,
        onSecondaryContainer = 0xFFC4EED0,
        tertiary = 0xFFFFB871,
        surface = 0xFF121316,
        onSurface = 0xFFE3E2E6,
        surfaceVariant = 0xFF44474E,
        onSurfaceVariant = 0xFFC4C6D0,
        outline = 0xFF8E9099,
        outlineVariant = 0xFF44474E,
    )
}

/**
 * WCAG relative luminance and contrast, which is how "can this be read" is
 * decided everywhere else and so is how it is decided here.
 */
object Contrast {
    private fun channel(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    fun luminance(argb: Long): Double {
        val r = ((argb shr 16) and 0xFF).toInt()
        val g = ((argb shr 8) and 0xFF).toInt()
        val b = (argb and 0xFF).toInt()
        return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
    }

    /** 1.0 is the same colour twice; 21.0 is black on white. */
    fun ratio(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val hi = if (la > lb) la else lb
        val lo = if (la > lb) lb else la
        return (hi + 0.05) / (lo + 0.05)
    }
}
