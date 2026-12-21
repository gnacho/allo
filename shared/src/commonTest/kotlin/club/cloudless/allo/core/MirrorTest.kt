package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What goes into the phone's address book, and what is written again.
 *
 * Worth testing rather than trying: a mistake here is not visible in this app
 * at all, it is visible in the dialer, in the messaging app, and in whatever
 * else reads contacts - and the way it shows up is duplicated people.
 */
class MirrorTest {

    private fun vcard(vararg lines: String) =
        (listOf("BEGIN:VCARD", "VERSION:3.0") + lines + "END:VCARD").joinToString("\r\n")

    @Test
    fun `a card becomes the rows the address book wants`() {
        val c = Mirror.card(
            vcard(
                "UID:ana-1", "FN:Ana Ruiz", "N:Ruiz;Ana;;;",
                "TEL;TYPE=CELL:+34600111222", "TEL;TYPE=WORK:+34910000000",
                "EMAIL;TYPE=HOME:ana@example.org",
                "BDAY:1983-04-12", "ORG:Domatix;Soporte", "NOTE:La de la bici",
            ),
        )!!
        assertEquals("ana-1", c.uid)
        assertEquals("Ana Ruiz", c.displayName)
        assertEquals("Ana", c.given)
        assertEquals("Ruiz", c.family)
        assertEquals(listOf("+34600111222" to "cell", "+34910000000" to "work"), c.phones.map { it.value to it.type })
        assertEquals(listOf("ana@example.org" to "home"), c.emails.map { it.value to it.type })
        assertEquals("1983-04-12", c.birthday)
        assertEquals("Domatix", c.organization)
        assertEquals("La de la bici", c.note)
    }

    @Test
    fun `a birthday with no year survives`() {
        // vCard 4.0 writes --MM-DD for somebody whose year nobody knows, and
        // it is the commonest birthday in a real address book.
        assertEquals("--04-12", Mirror.card(vcard("UID:x", "FN:X", "BDAY:--04-12"))!!.birthday)
    }

    @Test
    fun `a card with no UID is not mirrored`() {
        // The UID is how the row is found again. Without it the mirror could
        // only ever add the same person a second time, every sync.
        assertNull(Mirror.card(vcard("FN:Nadie", "TEL:+34600000000")))
        assertNull(Mirror.card(vcard("UID:", "FN:Nadie")))
    }

    @Test
    fun `a group is not a person`() {
        assertNull(Mirror.card(vcard("UID:g1", "FN:Familia", "KIND:group")))
        assertNull(Mirror.card(vcard("UID:g2", "FN:Equipo", "X-ADDRESSBOOKSERVER-KIND:group")))
    }

    @Test
    fun `an empty row is not a person either`() {
        assertNull(Mirror.card(vcard("UID:hueco")))
        // But a number with no name is somebody: that is how a card looks
        // right after a call from an unknown number is filed.
        assertEquals("ok", Mirror.card(vcard("UID:ok", "TEL:+34600123123"))?.uid)
    }

    @Test
    fun `rubbish is skipped rather than thrown`() {
        // One unparseable card must not stop the other three hundred.
        assertNull(Mirror.card("esto no es una vCard"))
        assertNull(Mirror.card(""))
    }

    @Test
    fun `a type the address book does not know is left unlabelled`() {
        val c = Mirror.card(vcard("UID:x", "FN:X", "TEL;TYPE=VOICE:+34600000000", "EMAIL;TYPE=INTERNET:x@y.z"))!!
        assertNull(c.phones[0].type)
        assertNull(c.emails[0].type)
    }

    // --- The plan ------------------------------------------------------------

    private fun card(uid: String, name: String, phone: String = "+34600000000") =
        Mirror.card(vcard("UID:$uid", "FN:$name", "TEL:$phone"))!!

    @Test
    fun `an empty address book gets everybody`() {
        val p = Mirror.plan(listOf(card("a", "Ana"), card("b", "Bea")), emptyMap())
        assertEquals(listOf("a", "b"), p.add.map { it.uid })
        assertTrue(p.update.isEmpty() && p.remove.isEmpty())
    }

    @Test
    fun `nothing is written when nothing changed`() {
        // The whole point of the fingerprint. Rewriting a card moves its
        // last-updated stamp, which tells every other app on the phone that
        // somebody changed when nobody did.
        val ana = card("a", "Ana")
        assertTrue(Mirror.plan(listOf(ana), mapOf("a" to ana.fingerprint)).isEmpty)
    }

    @Test
    fun `a changed card is rewritten, not added again`() {
        val before = card("a", "Ana")
        val after = card("a", "Ana Ruiz")
        assertNotEquals(before.fingerprint, after.fingerprint)
        val p = Mirror.plan(listOf(after), mapOf("a" to before.fingerprint))
        assertEquals(listOf("a"), p.update.map { it.uid })
        assertTrue(p.add.isEmpty())
    }

    @Test
    fun `somebody deleted in the app leaves the address book`() {
        // A mirror that only ever adds is how the dialer ends up full of
        // people who were removed months ago.
        val p = Mirror.plan(listOf(card("a", "Ana")), mapOf("a" to card("a", "Ana").fingerprint, "viejo" to "x"))
        assertEquals(listOf("viejo"), p.remove)
    }

    @Test
    fun `the same UID twice is written once`() {
        val p = Mirror.plan(listOf(card("a", "Ana"), card("a", "Ana otra vez")), emptyMap())
        assertEquals(1, p.add.size)
        assertEquals("Ana", p.add[0].displayName)
    }

    @Test
    fun `the fingerprint notices what the address book would show`() {
        // Each of these is a visible difference in the dialer, and each one
        // has to be worth a rewrite.
        val base = Mirror.card(vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"))!!
        val others = listOf(
            vcard("UID:a", "FN:Ana Ruiz", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"),
            vcard("UID:a", "FN:Ana", "N:Soto;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"),
            vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=HOME:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"),
            vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34601", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"),
            vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:otro@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"),
            vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1984-04-12", "ORG:Domatix", "NOTE:hola"),
            vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Otra", "NOTE:hola"),
            vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:adios"),
        )
        for (o in others) assertNotEquals(base.fingerprint, Mirror.card(o)!!.fingerprint, o)
    }

    @Test
    fun `what the address book does not show is not worth a rewrite`() {
        // A note, a reminder or a cadence changes the card's etag and nothing
        // the dialer can see, so syncing must not rewrite the row for it.
        val a = Mirror.card(vcard("UID:a", "FN:Ana", "TEL:+34600"))!!
        val b = Mirror.card(vcard("UID:a", "FN:Ana", "TEL:+34600", "X-ALLO-CADENCE:monthly"))!!
        assertEquals(a.fingerprint, b.fingerprint)
    }

    @Test
    fun `the order of two numbers is a difference, because the dialer shows the first`() {
        val a = Mirror.card(vcard("UID:a", "FN:A", "TEL:+34600", "TEL:+34601"))!!
        val b = Mirror.card(vcard("UID:a", "FN:A", "TEL:+34601", "TEL:+34600"))!!
        assertNotEquals(a.fingerprint, b.fingerprint)
    }
}
