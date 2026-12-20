package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FormatsTest {

    @Test
    fun theStyleFollowsThePhoneRatherThanTheTranslation() {
        // The two the app ships, each as its reader writes numbers.
        assertEquals(Formats.EUROPEAN, Formats.styleOf("es", "ES"))
        assertEquals(Formats.AMERICAN, Formats.styleOf("en", "US"))
        // Spanish where the point is the decimal separator. Going by language
        // alone would show a Mexican phone 1.234,56, a different number there.
        assertEquals(Formats.BRITISH, Formats.styleOf("es", "MX"))
        // English where the day comes first, which is most of it.
        assertEquals(Formats.BRITISH, Formats.styleOf("en", "GB"))
        assertEquals(Formats.BRITISH, Formats.styleOf("en", "AU"))
        // A language with no translation still gets its own numbers: the
        // strings fall back to English, the amount does not.
        assertEquals(Formats.EUROPEAN, Formats.styleOf("de", "DE"))
        assertEquals(Formats.BRITISH, Formats.styleOf("ja", "JP"))
        // Nothing at all: most of the world, not an American default.
        assertEquals(Formats.EUROPEAN, Formats.styleOf("", ""))
    }

    @Test
    fun anAmountIsWrittenTheWayItsReaderWritesIt() {
        assertEquals("12,50 EUR", Formats.money(1250, "EUR", Formats.EUROPEAN))
        assertEquals("12.50 EUR", Formats.money(1250, "EUR", Formats.AMERICAN))
        // Thousands, each family with the other one's separator.
        assertEquals("1.234,56 EUR", Formats.money(123456, "EUR", Formats.EUROPEAN))
        assertEquals("1,234.56 EUR", Formats.money(123456, "EUR", Formats.AMERICAN))
        assertEquals("12.345.678,90 EUR", Formats.money(1234567890, "EUR", Formats.EUROPEAN))
        // The currency decides the decimals, not the reader: a yen has none
        // and a dinar has three, in every language.
        assertEquals("1.250 JPY", Formats.money(1250, "JPY", Formats.EUROPEAN))
        assertEquals("1,250 JPY", Formats.money(1250, "JPY", Formats.AMERICAN))
        assertEquals("1,250 KWD", Formats.money(1250, "KWD", Formats.EUROPEAN))
        // A debt owed the other way is still an amount.
        assertEquals("-0,05 EUR", Formats.money(-5, "EUR", Formats.EUROPEAN))
        assertEquals("0,00 EUR", Formats.money(0, "EUR", Formats.EUROPEAN))
        // No amount is not zero.
        assertEquals("", Formats.money(null, "EUR", Formats.EUROPEAN))
        // The row's currency is missing far more often than it is wrong.
        assertEquals("12,50 EUR", Formats.money(1250, null, Formats.EUROPEAN))
        assertEquals("12,50 EUR", Formats.money(1250, " ", Formats.EUROPEAN))
    }

    @Test
    fun anAmountIsReadWithEitherKeyboard() {
        // The same amount from a Spanish keyboard and from a numeric keypad.
        // Refusing one of them because of the phone's language would leave
        // whoever has the other keyboard unable to type a debt at all.
        assertEquals(1250L, Formats.parseMoney("12,50", "EUR"))
        assertEquals(1250L, Formats.parseMoney("12.50", "EUR"))
        assertEquals(1250L, Formats.parseMoney(" 12,5 ", "EUR"))
        assertEquals(1200L, Formats.parseMoney("12", "EUR"))
        // Both separators: the last one is the decimal point.
        assertEquals(123456L, Formats.parseMoney("1.234,56", "EUR"))
        assertEquals(123456L, Formats.parseMoney("1,234.56", "EUR"))
        // One separator with exactly three digits after it could be grouping,
        // and is read as grouping: being wrong by a factor of a thousand is
        // worse than a rule that can be written down.
        assertEquals(123400L, Formats.parseMoney("1.234", "EUR"))
        assertEquals(123L, Formats.parseMoney("1.23", "EUR"))
        assertEquals(1300L, Formats.parseMoney("12.9999", "EUR"))
        // Three decimals is the precision, so three digits is not grouping.
        assertEquals(1500L, Formats.parseMoney("1.500", "KWD"))
        // With no decimals every separator is grouping.
        assertEquals(1250L, Formats.parseMoney("1.250", "JPY"))
        assertEquals(1250L, Formats.parseMoney("1,250", "JPY"))
        // Three digits after the separator is grouping even here, because the
        // rule has to be the same one in both directions: "12,499" is read as
        // twelve thousand four hundred and ninety nine, not as twelve fifty.
        assertEquals(1249900L, Formats.parseMoney("12,499", "EUR"))
        // Extra precision is rounded, not refused: the field shows back what
        // was kept and the reader sees it.
        assertEquals(1250L, Formats.parseMoney("12,4999", "EUR"))
        assertEquals(1300L, Formats.parseMoney("12,9951", "EUR"))
        // What is not an amount.
        assertNull(Formats.parseMoney("", "EUR"))
        assertNull(Formats.parseMoney("   ", "EUR"))
        assertNull(Formats.parseMoney("-", "EUR"))
        assertNull(Formats.parseMoney("1-2", "EUR"))
        assertNull(Formats.parseMoney("abc", "EUR"))
    }

    @Test
    fun whatIsTypedBackIsWhatWasShown() {
        // The debt field is filled in with the stored amount, so the pair has
        // to round trip or editing a debt changes it by a thousand.
        for (style in listOf(Formats.EUROPEAN, Formats.AMERICAN, Formats.BRITISH)) {
            for (code in listOf("EUR", "JPY", "KWD")) {
                for (minor in listOf(1L, 5L, 99L, 1250L, 123456L, 1234567890L)) {
                    val shown = Formats.money(minor, code, style).substringBefore(' ')
                    assertEquals(minor, Formats.parseMoney(shown, code), "$minor $code as $shown")
                }
            }
        }
    }

    @Test
    fun aDayIsReadInTheOrderItsFieldShows() {
        assertEquals(Triple(1980, 5, 17), Formats.parseDay("17/5/1980", Formats.EUROPEAN))
        assertEquals(Triple(1980, 5, 17), Formats.parseDay("5/17/1980", Formats.AMERICAN))
        assertEquals(Triple(null, 5, 17), Formats.parseDay("17/5", Formats.EUROPEAN))
        assertEquals(Triple(null, 5, 17), Formats.parseDay("5/17", Formats.AMERICAN))
        // Ambiguous is read as the field says it will be read, which is what
        // the example under it shows.
        assertEquals(Triple(2010, 6, 5), Formats.parseDay("5/6/2010", Formats.EUROPEAN))
        assertEquals(Triple(2010, 5, 6), Formats.parseDay("5/6/2010", Formats.AMERICAN))
        // And unambiguous is read as what it can only be. Somebody who learnt
        // to write 17/5 and has the phone in English was told "that is not a
        // real day", which is true of the 17th month and no use as an answer.
        assertEquals(Triple(1980, 5, 17), Formats.parseDay("17/5/1980", Formats.AMERICAN))
        assertEquals(Triple(1980, 5, 17), Formats.parseDay("5/17/1980", Formats.EUROPEAN))
        // ISO is what a machine wrote and means the same in every locale.
        assertEquals(Triple(1980, 5, 17), Formats.parseDay("1980-05-17", Formats.AMERICAN))
        // A day that exists in no order at all is still refused.
        assertNull(Formats.parseDay("31/4/2020", Formats.EUROPEAN))
        assertNull(Formats.parseDay("30/2/2020", Formats.AMERICAN))
        assertNull(Formats.parseDay("", Formats.EUROPEAN))
        assertNull(Formats.parseDay("soon", Formats.EUROPEAN))
        // 29 February exists, with a year and without one.
        assertEquals(Triple(2020, 2, 29), Formats.parseDay("29/2/2020", Formats.EUROPEAN))
        assertEquals(Triple(null, 2, 29), Formats.parseDay("29/2", Formats.EUROPEAN))
        assertNull(Formats.parseDay("29/2/2021", Formats.EUROPEAN))
    }

    @Test
    fun aFieldsExampleComesFromItsOwnFormatter() {
        // The placeholder and the parser are the same two functions, so the
        // field cannot promise an order it will not read.
        for (style in listOf(Formats.EUROPEAN, Formats.AMERICAN, Formats.BRITISH)) {
            val shown = Formats.formatDay(1980, 5, 17, style)
            assertEquals(Triple(1980, 5, 17), Formats.parseDay(shown, style), shown)
            val yearless = Formats.formatDay(null, 5, 17, style)
            assertEquals(Triple(null, 5, 17), Formats.parseDay(yearless, style), yearless)
            // An ambiguous day survives the trip too, which is the case that
            // tells the two orders apart.
            val both = Formats.formatDay(2010, 6, 5, style)
            assertEquals(Triple(2010, 6, 5), Formats.parseDay(both, style), both)
        }
        assertEquals("17/5/1980", Formats.formatDay(1980, 5, 17, Formats.EUROPEAN))
        assertEquals("5/17/1980", Formats.formatDay(1980, 5, 17, Formats.AMERICAN))
    }

    @Test
    fun aRememberedDateKeepsWhateverWasRemembered() {
        // The life event field takes as much of a date as there is, and hands
        // the same text back when the event is opened again.
        for (style in listOf(Formats.EUROPEAN, Formats.AMERICAN)) {
            for (parts in listOf(Triple(1998, null, null), Triple(1998, 6, null), Triple(1998, 6, 5))) {
                val shown = Formats.formatWhen(parts.first, parts.second, parts.third, style)
                assertEquals(parts, LifeEvents.parseWhen(shown, style), shown)
            }
        }
        // A month and a year read the same way round for everybody: the year
        // is last and there is no day to confuse it with.
        assertEquals("6/1998", Formats.formatWhen(1998, 6, null, Formats.AMERICAN))
        assertEquals(Triple(1998, 6, null), LifeEvents.parseWhen("6/1998", Formats.AMERICAN))
        assertEquals(Triple(1998, 6, 5), LifeEvents.parseWhen("6/5/1998", Formats.AMERICAN))
        assertEquals(Triple(1998, 6, 5), LifeEvents.parseWhen("5/6/1998", Formats.EUROPEAN))
        // The same fallback: the 17th month is not a date in any order.
        assertEquals(Triple(1998, 5, 17), LifeEvents.parseWhen("17/5/1998", Formats.AMERICAN))
        assertNull(LifeEvents.parseWhen("30/2/2020", Formats.AMERICAN))
    }
}
