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
    fun `name parts that spell a different name are not sent to the phone`() {
        // Measured on a device (#246): the provider rebuilds the display name
        // out of the parts and drops the one it was handed, so `FN:Dona
        // Carmen` with `N:Ruiz;Carmen;;;` turned up in the address book, and
        // then in the dialer, as "Carmen Ruiz" - a name nobody wrote here.
        val carmen = Mirror.card(vcard("UID:c-1", "FN:Dona Carmen", "N:Ruiz;Carmen;;;", "TEL:+34600999111"))!!
        assertEquals("Dona Carmen", carmen.displayName)
        assertNull(carmen.given)
        assertNull(carmen.family)

        // The same shape with a title kept in N: FN is prefix plus family, so
        // the parts say "George Byron" and the card says "Lord Byron".
        val byron = Mirror.card(vcard("UID:b-1", "FN:Lord Byron", "N:Byron;George;;Lord;", "TEL:+34600777888"))!!
        assertNull(byron.given)
        assertNull(byron.family)
    }

    @Test
    fun `dropping the parts counts as a change`() {
        // Otherwise the rows already written keep the wrong name until
        // something else about the person happens to change, which for most
        // people is never.
        val before = Mirror.Card(
            uid = "c-1", displayName = "Dona Carmen", given = "Carmen", family = "Ruiz",
            phones = emptyList(), emails = emptyList(), birthday = null, organization = null,
            note = null, addresses = emptyList(), websites = emptyList(), nickname = null,
        )
        val after = Mirror.card(vcard("UID:c-1", "FN:Dona Carmen", "N:Ruiz;Carmen;;;", "TEL:+34600999111"))!!
        assertNotEquals(before.fingerprint, after.fingerprint)
    }

    @Test
    fun `name parts that spell the same name are kept`() {
        // They are worth keeping when they are right: her card splits her as
        // `Mary Somerville` / `A`, and letting the provider guess would make
        // it `Mary` / `Somerville A` - wrong in the Contacts app and wrong in
        // the order it sorts her into.
        val mary = Mirror.card(vcard("UID:m-1", "FN:Mary Somerville A", "N:A;Mary Somerville;;;"))!!
        assertEquals("Mary Somerville", mary.given)
        assertEquals("A", mary.family)

        // A middle name spelled out in FN still agrees.
        val ana = Mirror.card(vcard("UID:a-1", "FN:Ana Maria Ruiz", "N:Ruiz;Ana;Maria;;"))!!
        assertEquals("Ana", ana.given)
        assertEquals("Ruiz", ana.family)
    }

    @Test
    fun `a card written family name first keeps its parts`() {
        // Name order is not the same everywhere - Android keeps a
        // FULL_NAME_STYLE for exactly that reason - so a card whose FN reads
        // family first is not a card whose parts are wrong.
        val c = Mirror.card(vcard("UID:y-1", "FN:Yamada Taro", "N:Yamada;Taro;;;"))!!
        assertEquals("Taro", c.given)
        assertEquals("Yamada", c.family)
    }

    @Test
    fun `a card with no name of its own keeps its parts`() {
        // Nothing for them to disagree with, and they are the only name this
        // person has here: dropping them would leave the phone showing a
        // number.
        val c = Mirror.card(vcard("UID:n-1", "N:Ruiz;Carmen;;;", "TEL:+34600999111"))!!
        assertEquals("Carmen", c.given)
        assertEquals("Ruiz", c.family)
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
        val p = Mirror.plan(listOf(card("a", "Ana"), card("a", "Ana Ruiz Soler")), emptyMap())
        assertEquals(1, p.add.size)
        // The fullest name, not the first: the UID says both cards are her, so
        // the longer spelling cannot be somebody else (#252).
        assertEquals("Ana Ruiz Soler", p.add[0].displayName)
    }

    @Test
    fun `the fingerprint notices what the address book would show`() {
        // Each of these is a visible difference in the dialer, and each one
        // has to be worth a rewrite.
        val base = Mirror.card(vcard("UID:a", "FN:Ana Ruiz", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"))!!
        val others = listOf(
            vcard("UID:a", "FN:Ana", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"),
            // The parts stop agreeing with the name, so they stop being sent
            // at all: still a difference in what the phone would show (#246).
            vcard("UID:a", "FN:Ana Ruiz", "N:Soto;Ana;;;", "TEL;TYPE=CELL:+34600", "EMAIL:a@b.c", "BDAY:1983-04-12", "ORG:Domatix", "NOTE:hola"),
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
    fun `swapping parts nobody is shown is not worth a rewrite`() {
        // The other half of the same rule: for somebody whose parts are not
        // sent, because they spell a different name, changing them changes
        // nothing the phone shows - and a rewrite moves the contact's
        // last-updated stamp, telling every app on the phone that somebody
        // changed when they did not.
        val a = Mirror.card(vcard("UID:a", "FN:Dona Carmen", "N:Ruiz;Carmen;;;", "TEL;TYPE=CELL:+34600"))!!
        val b = Mirror.card(vcard("UID:a", "FN:Dona Carmen", "N:Soto;Carmen;;;", "TEL;TYPE=CELL:+34600"))!!
        assertEquals(a.fingerprint, b.fingerprint)
    }

    @Test
    fun `the street, the site and the name they go by are rows too`() {
        // All three were kept here and left out of the phone, including a
        // street this app had read out of the phone's own address book (#204).
        val c = Mirror.card(
            vcard(
                "UID:ana-1", "FN:Ana Ruiz",
                "ADR;TYPE=HOME:;;Calle Mayor 3;Teruel;;44001;España",
                "ADR;TYPE=WORK:;;Calle del Trabajo 1;Madrid;;;",
                "URL:https://ana.example", "NICKNAME:Anita",
            ),
        )!!
        assertEquals(2, c.addresses.size)
        // In parts, because the address book has the same seven fields and the
        // Contacts app lays them out: a whole address in the street field
        // reads as a street everywhere else on the phone.
        assertEquals(listOf("", "", "Calle Mayor 3", "Teruel", "", "44001", "España"), c.addresses[0].parts)
        assertEquals("home", c.addresses[0].type)
        assertEquals("Calle Mayor 3, Teruel, 44001, España", c.addresses[0].readable)
        assertEquals("work", c.addresses[1].type)
        assertEquals(listOf("https://ana.example"), c.websites)
        assertEquals("Anita", c.nickname)
    }

    @Test
    fun `an address written as one line arrives as one line`() {
        // What the importer writes when the phone gave it nothing but a
        // formatted address, comma and all. The comma is escaped in the card
        // and must not come out as a field separator or as a backslash.
        val c = Mirror.card(vcard("UID:a", "FN:A", "ADR:;;Plaza del Torico 7\\, Teruel;;;;"))!!
        assertEquals("Plaza del Torico 7, Teruel", c.addresses.single().readable)
    }

    @Test
    fun `an empty address is not a row`() {
        // `ADR:;;;;;;` is what a client writes when somebody deleted theirs,
        // and a blank row in the Contacts app is worse than none.
        assertTrue(Mirror.card(vcard("UID:a", "FN:A", "TEL:+34600", "ADR:;;;;;;"))!!.addresses.isEmpty())
    }

    @Test
    fun `the fingerprint notices these three as well`() {
        // The quiet half of #204: written but left out of the fingerprint, an
        // address would reach the phone only on the day the card changed for
        // some other reason, and never otherwise.
        val base = Mirror.card(vcard("UID:a", "FN:Ana", "TEL:+34600"))!!
        val others = listOf(
            vcard("UID:a", "FN:Ana", "TEL:+34600", "ADR;TYPE=HOME:;;Calle Mayor 3;Teruel;;;"),
            vcard("UID:a", "FN:Ana", "TEL:+34600", "URL:https://ana.example"),
            vcard("UID:a", "FN:Ana", "TEL:+34600", "NICKNAME:Anita"),
        )
        for (o in others) assertNotEquals(base.fingerprint, Mirror.card(o)!!.fingerprint, o)

        // And a change within one of them, not only its presence.
        val home = Mirror.card(vcard("UID:a", "FN:Ana", "TEL:+34600", "ADR;TYPE=HOME:;;Calle Mayor 3;Teruel;;;"))!!
        val work = Mirror.card(vcard("UID:a", "FN:Ana", "TEL:+34600", "ADR;TYPE=WORK:;;Calle Mayor 3;Teruel;;;"))!!
        val moved = Mirror.card(vcard("UID:a", "FN:Ana", "TEL:+34600", "ADR;TYPE=HOME:;;Calle Mayor 4;Teruel;;;"))!!
        assertNotEquals(home.fingerprint, work.fingerprint)
        assertNotEquals(home.fingerprint, moved.fingerprint)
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

    @Test
    fun `the number on the other book's card reaches the dialer`() {
        // Measured on a device (#252): the same person in two books, the
        // server's card holding her name and an email and the one written
        // here holding everything else. The address book got the name and the
        // email, so the dialer could not find her - which is the half of
        // "they turn up in Contacts and in the dialer" somebody switches this
        // on for.
        val server = Mirror.card(vcard("UID:ada", "FN:Ada Lovelace", "N:Lovelace;Ada;;;", "EMAIL:ada@example.org"))!!
        val here = Mirror.card(
            vcard(
                "UID:ada", "FN:Ada Lovelace", "N:Lovelace;Ada;;;",
                "EMAIL:ada@example.org", "TEL;TYPE=CELL:+34600111222",
                "ADR;TYPE=HOME:;;Calle Mayor 3;Teruel;;44001;Spain",
                "URL:https://ada.example.org", "NICKNAME:La Condesa",
            ),
        )!!
        val p = Mirror.plan(listOf(server, here), emptyMap())
        assertEquals(1, p.add.size)
        val c = p.add[0]
        assertEquals(listOf("+34600111222"), c.phones.map { it.value })
        assertEquals("La Condesa", c.nickname)
        assertEquals(listOf("https://ada.example.org"), c.websites)
        assertEquals(1, c.addresses.size)
        assertTrue(c.addresses[0].readable.contains("Calle Mayor 3"))
        // And still one person: the point was never to write her twice.
        assertEquals("Ada Lovelace", c.displayName)
    }

    @Test
    fun `the same email on both cards is one row in the Contacts app`() {
        // `distinct()` would compare the text and call these two addresses, and
        // two identical emails in the Contacts app is the kind of mess that
        // gets a mirror switched off.
        val a = Mirror.card(vcard("UID:ada", "FN:Ada", "EMAIL:ada@example.org"))!!
        val b = Mirror.card(vcard("UID:ada", "FN:Ada", "EMAIL:Ada@Example.org", "TEL:+34 600 111 222"))!!
        val c = Mirror.plan(listOf(a, b), emptyMap()).add.single()
        assertEquals(listOf("ada@example.org"), c.emails.map { it.value })
        // The first spelling wins, here as in the export: a card formats what
        // it holds, and this is not the place to decide which is tidier.
        assertEquals(listOf("+34 600 111 222"), c.phones.map { it.value })
    }

    @Test
    fun `the label on one card survives the merge`() {
        // Bare card first, so the label has to come out of the second one: the
        // Contacts app shows nothing for a number nobody labelled, and `cell`
        // is written on one of her cards rather than guessed.
        val bare = Mirror.card(vcard("UID:ada", "FN:Ada", "TEL:+34600111222"))!!
        val labelled = Mirror.card(vcard("UID:ada", "FN:Ada", "TEL;TYPE=CELL:+34600111222"))!!
        val phones = Mirror.plan(listOf(bare, labelled), emptyMap()).add.single().phones
        assertEquals(1, phones.size)
        assertEquals("cell", phones.single().type)
    }

    @Test
    fun `the parts come from the card the name came from`() {
        // The provider rebuilds the name out of the parts, so the parts of the
        // short name next to the full one put the short one in the dialer.
        val short = Mirror.card(vcard("UID:u1", "FN:Ana", "N:;Ana;;;", "TEL:+34600000000"))!!
        val full = Mirror.card(vcard("UID:u1", "FN:Ana Ruiz Gil", "N:Ruiz;Ana;;;", "TEL:+34600000000"))!!

        for (copies in listOf(listOf(short, full), listOf(full, short))) {
            val one = Mirror.merge(copies)
            assertEquals("Ana Ruiz Gil", one.displayName)
            assertEquals(listOf(null, null), listOf(one.given, one.family))
        }
    }

    @Test
    fun `one refused card does not take the rest of the batch with it`() {
        val cards = (1..9).map { card("u$it", "Person $it") }
        val written = mutableListOf<String>()

        val done = Mirror.write(cards) { some ->
            if (some.any { it.uid == "u4" }) 0 else some.size.also { written += some.map { c -> c.uid } }
        }

        assertEquals(8, done)
        assertEquals(cards.map { it.uid } - "u4", written)
    }

    @Test
    fun `a merge of one card changes nothing`() {
        // The control: every person with a single card has to come out of this
        // exactly as before.
        val one = Mirror.card(vcard("UID:ana-1", "FN:Ana Ruiz", "N:Ruiz;Ana;;;", "TEL;TYPE=CELL:+34600111222"))!!
        assertEquals(one, Mirror.merge(listOf(one)))
        assertEquals(one, Mirror.plan(listOf(one), emptyMap()).add.single())
    }
}
