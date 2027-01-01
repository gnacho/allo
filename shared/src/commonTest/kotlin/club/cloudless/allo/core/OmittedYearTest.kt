package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** iPhones write a birthday without a year as 1604 and say so in a parameter. */
class OmittedYearTest {
    private fun birthday(line: String) =
        VCard.parse("BEGIN:VCARD\r\nVERSION:3.0\r\nUID:u1\r\nFN:Ana\r\n$line\r\nEND:VCARD\r\n").birthday

    @Test
    fun `a year the card says it left out is not read as one`() {
        assertEquals(Triple(null, 5, 9), birthday("BDAY;X-APPLE-OMIT-YEAR=1604:1604-05-09"))
    }

    @Test
    fun `any other year is kept`() {
        assertEquals(Triple(1980, 5, 9), birthday("BDAY:1980-05-09"))
        assertEquals(Triple(1980, 5, 9), birthday("BDAY;X-APPLE-OMIT-YEAR=1604:1980-05-09"))
    }
}
