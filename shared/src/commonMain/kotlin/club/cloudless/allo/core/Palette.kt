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
        /** What sits on the page: groups of rows, sheets, the navigation bar. */
        val card: Long,
        /** The ring of somebody past their rhythm. A shape and not text, so it
         *  answers to 3:1 where [tertiary], the same colour for words, answers
         *  to 4.5:1. */
        val late: Long,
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
            Triple("onSurface on card", onSurface, card),
            Triple("onSurfaceVariant on card", onSurfaceVariant, card),
            Triple("onSurfaceVariant on surface", onSurfaceVariant, surface),
            Triple("tertiary on card", tertiary, card),
            Triple("primary on card", primary, card),
        )
    }

    /**
     * The colours somebody can choose between, and the only part of the
     * palette a choice is allowed to move.
     *
     * Everything else - surface, outline, the text colours - stays neutral on
     * purpose. One reason is taste: an app tinted end to end is a theme engine
     * and this is a contacts app. The other is mechanical: the surface colour
     * is duplicated in `colors.xml`, because Android paints the window before
     * Compose runs, and a static resource cannot follow a runtime choice.
     *
     * None of these numbers were picked by eye. Each one is the blue's own
     * lightness and chroma rotated to another hue in OKLCH, with the lightness
     * then walked until it clears 4.5:1 against whatever it sits on, which is
     * what `PaletteTest` checks for every accent in both schemes. A rose was
     * tried and left out: its light and dark tones land 15.2 degrees apart in
     * hue, past the 12 the test allows, and the nearby hues that do pass are
     * indistinguishable from the amber.
     */
    enum class Accent(
        internal val lightPrimary: Long,
        internal val container: Long,
        internal val onContainer: Long,
        internal val darkPrimary: Long,
        internal val darkOnPrimary: Long,
        internal val darkContainer: Long,
    ) {
        /** The icon's violet, and so the app's. */
        VIOLET(0xFF6B3DC6, 0xFFE3DEFC, 0xFF50398A, 0xFFC8BDFA, 0xFF362064, 0xFF4E308E),

        /** What the app looked like before it had a face of its own. */
        BLUE(0xFF0B57D0, 0xFFD6E3FF, 0xFF0B4A8F, 0xFFAAC7FF, 0xFF002E69, 0xFF004395),
        GREEN(0xFF007F25, 0xFFCFEBD7, 0xFF005E29, 0xFF9AD8AF, 0xFF004014, 0xFF005D1F),
        AMBER(0xFF9F4500, 0xFFF3E0C6, 0xFF723D00, 0xFFE8BF88, 0xFF512400, 0xFF733500),
        ;

        companion object {
            val DEFAULT = VIOLET

            /** Reads back what was stored, tolerating anything that is not a name. */
            fun of(name: String?): Accent = entries.firstOrNull { it.name == name } ?: DEFAULT
        }
    }

    /** The light scheme in a given accent. */
    fun light(accent: Accent): Scheme = light.copy(
        primary = accent.lightPrimary,
        primaryContainer = accent.container,
        onPrimaryContainer = accent.onContainer,
        secondaryContainer = accent.container,
        onSecondaryContainer = accent.onContainer,
    )

    /** The dark one. The container's light tone becomes the text on it. */
    fun dark(accent: Accent): Scheme = dark.copy(
        primary = accent.darkPrimary,
        onPrimary = accent.darkOnPrimary,
        primaryContainer = accent.darkContainer,
        onPrimaryContainer = accent.container,
        secondaryContainer = accent.darkContainer,
        onSecondaryContainer = accent.container,
    )

    /**
     * The default scheme, spelled out rather than built from [Accent.DEFAULT],
     * because the build checks these literals against `colors.xml`. A test
     * holds the two copies of the accent together.
     */
    val light = Scheme(
        primary = 0xFF6B3DC6,
        onPrimary = 0xFFFFFFFF,
        primaryContainer = 0xFFE3DEFC,
        onPrimaryContainer = 0xFF50398A,
        secondaryContainer = 0xFFE3DEFC,
        onSecondaryContainer = 0xFF50398A,
        tertiary = 0xFFA14A00,
        surface = 0xFFF5F4F9,
        onSurface = 0xFF1B1725,
        surfaceVariant = 0xFFE8E5F0,
        onSurfaceVariant = 0xFF5E586C,
        outline = 0xFF857F94,
        outlineVariant = 0xFFDEDAE8,
        card = 0xFFFFFFFF,
        late = 0xFFC45A00,
    )

    /**
     * The same hues at night. Light and dark are not each other's inverse in
     * Material: the accent gets lighter rather than the background getting
     * darker, because a saturated colour that reads on white glows on black.
     */
    val dark = Scheme(
        primary = 0xFFC8BDFA,
        onPrimary = 0xFF362064,
        primaryContainer = 0xFF4E308E,
        onPrimaryContainer = 0xFFE3DEFC,
        secondaryContainer = 0xFF4E308E,
        onSecondaryContainer = 0xFFE3DEFC,
        tertiary = 0xFFFFB871,
        surface = 0xFF131118,
        onSurface = 0xFFECE9F3,
        surfaceVariant = 0xFF312D3B,
        onSurfaceVariant = 0xFFABA5B9,
        outline = 0xFF857F94,
        outlineVariant = 0xFF443F51,
        card = 0xFF1F1C27,
        late = 0xFFF09A4A,
    )

    /**
     * The eight circles, as a pale tone and a deep one of the same hue: deep
     * letters on pale by day, the two swapped at night.
     *
     * They were eight saturated colours with white letters on all of them, and
     * five of the eight missed 4.5:1 - 3.0 on the green, 3.1 on the amber -
     * where no test looked, because the list lived with the composables. The
     * order is the old one's, hue for hue, so nobody's circle changes colour
     * family.
     */
    data class Tone(val pale: Long, val deep: Long)

    val avatars: List<Tone> = listOf(
        Tone(0xFFDCE3FF, 0xFF2B3BA6),
        Tone(0xFFD3EEDD, 0xFF0B5A33),
        Tone(0xFFFBE3C4, 0xFF7A3E00),
        Tone(0xFFFADCE9, 0xFF8B1650),
        Tone(0xFFE3DEFC, 0xFF4A2F96),
        Tone(0xFFCDEBF2, 0xFF0A5266),
        Tone(0xFFFBDAD6, 0xFF8C1D18),
        Tone(0xFFE1EDCB, 0xFF3F5A0A),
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
