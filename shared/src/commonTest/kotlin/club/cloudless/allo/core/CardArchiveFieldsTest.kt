package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The fields a card carries that no screen in this app shows: `ADR`, `URL`,
 * `NICKNAME` (#164).
 *
 * They were always kept and always synced back untouched, because a card is
 * stored whole. What they were not in is the readable export, the file
 * somebody archives and still has when the phone and the server are gone - and
 * a postal address is exactly what they would want in it.
 */
class CardArchiveFieldsTest {
    private fun card(vararg lines: String) = VCard.parse(
        (listOf("BEGIN:VCARD", "VERSION:3.0", "UID:uid-ada", "FN:Ada Lovelace") + lines + "END:VCARD")
            .joinToString("\r\n", postfix = "\r\n"),
    )

    @Test
    fun `an address is read as a line somebody can read`() {
        // Seven components, three of them filled, which is the ordinary card.
        val c = card("ADR;TYPE=home:;;Calle Mayor 1;Madrid;;28001;ES")

        assertEquals(listOf("Calle Mayor 1, Madrid, 28001, ES"), c.addresses)
    }

    @Test
    fun `an address of nothing but separators is no address`() {
        // What a client writes when somebody opens the address fields and types
        // nothing. Written out it would be an empty bullet under their name.
        assertEquals(emptyList(), card("ADR:;;;;;;").addresses)
    }

    @Test
    fun `two addresses stay two`() {
        val c = card(
            "ADR;TYPE=home:;;Calle Mayor 1;Madrid;;28001;ES",
            "ADR;TYPE=work:;;Gran Vía 2;Madrid;;28013;ES",
        )

        assertEquals(
            listOf("Calle Mayor 1, Madrid, 28001, ES", "Gran Vía 2, Madrid, 28013, ES"),
            c.addresses,
        )
    }

    @Test
    fun `an escaped comma in an address survives`() {
        // `\,` is a comma somebody typed, not a separator, and it has to come
        // out as one - the components are joined with commas themselves.
        val c = card("ADR:;;Calle Mayor 1\\, 3º B;Madrid;;28001;ES")

        assertEquals(listOf("Calle Mayor 1, 3º B, Madrid, 28001, ES"), c.addresses)
    }

    @Test
    fun `websites come out as written`() {
        val c = card("URL:https://ada.test", "URL;TYPE=work:https://work.test")

        assertEquals(listOf("https://ada.test", "https://work.test"), c.websites)
    }

    @Test
    fun `a nickname with several names keeps them all`() {
        // The standard says comma-separated, and a nickname somebody is known
        // by is not a detail to pick between.
        assertEquals("Addy, Countess", card("NICKNAME:Addy,Countess").nickname)
    }

    @Test
    fun `an empty nickname is none`() {
        assertNull(card("NICKNAME:").nickname)
        assertNull(card("NICKNAME: , ").nickname)
    }

    @Test
    fun `a card with none of them says so`() {
        val c = card("TEL:+34 600 111 222")

        assertEquals(emptyList(), c.addresses)
        assertEquals(emptyList(), c.websites)
        assertNull(c.nickname)
    }

    @Test
    fun `reading them does not change the card`() {
        // The card goes back to the server as it came, which is the whole
        // reason these fields survive a round trip at all.
        val text = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:uid-ada\r\nFN:Ada Lovelace\r\n" +
            "ADR;TYPE=home:;;Calle Mayor 1;Madrid;;28001;ES\r\nURL:https://ada.test\r\nNICKNAME:Addy\r\nEND:VCARD\r\n"
        val c = VCard.parse(text)

        c.addresses; c.websites; c.nickname

        assertEquals(text, c.write())
    }
}
