package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The same person's two cards end up in the file as one person with both
 * cards' fields (#238).
 *
 * The document listed them once, which is right, by keeping the first card and
 * dropping the other whole. Measured on a device, one person in two books:
 *
 * ```
 * local:default/     EMAIL ada@example.org, TEL +34600111222,
 *                    EMAIL ada@example.com, ADR Calle Mayor 3 Teruel,
 *                    ADR Plaza del Torico 7, TEL;WORK +34 900 112 233,
 *                    URL https://ada.example.org, URL https://ada.phone.example,
 *                    NICKNAME La Condesa
 * /carddav/u/work/   EMAIL ada@example.org
 *
 * exportado          ## Ada Lovelace
 *
 *                    - Email: ada@example.org
 * ```
 *
 * Nothing in the file said a card had been left out: the counts under
 * `Contents` add up either way. Since #164 the `.md` is the archive, so this
 * was the copy somebody keeps losing the fields.
 */
class ExportMergesCardsTest {
    private val words = Export.Words(
        title = "Allo",
        exportedOn = "Exportado el",
        people = "personas",
        entries = "apuntes",
        contents = "Contenido",
        withoutPerson = "Sin persona",
        phone = "Teléfono",
        email = "Correo",
        organization = "Organización",
        address = "Dirección",
        website = "Web",
        nickname = "Apodo",
        groups = "Grupos",
        note = "Nota",
        type = "Tipo",
        due = "Fecha",
        next = "Próximo",
        amount = "Cantidad",
        status = "Estado",
        settled = "Saldada",
        done = "Hecha",
        born = "Nacimiento",
        repeats = "Repetición",
        about = "Sobre esta persona",
        nobody = "Sin nombre",
        unknownEnd = "Alguien que no está en esta libreta",
        howOften = "Cada cuánto",
        cadences = Cadence.entries.associateWith { it.wire },
        kinds = Kind.entries.associateWith { it.wire },
        slug = { "<$it>" },
    )

    /** The two cards of the measurement above, as the export sees them. */
    private val fromThePhone = Export.Person(
        uid = "uid-ada",
        name = "Ada Lovelace",
        phones = listOf("+34600111222", "+34 900 112 233"),
        emails = listOf("ada@example.org", "ada@example.com"),
        addresses = listOf("Calle Mayor 3, Teruel, 44001, Spain", "Plaza del Torico 7, Teruel"),
        websites = listOf("https://ada.example.org", "https://ada.phone.example"),
        nickname = "La Condesa",
    )
    private val fromTheServer = Export.Person(
        uid = "uid-ada",
        name = "Ada Lovelace",
        emails = listOf("ada@example.org"),
    )

    @Test
    fun `the fields of both cards are in the file`() {
        val one = Export.merge(listOf(fromTheServer, fromThePhone))

        assertEquals(listOf("+34600111222", "+34 900 112 233"), one.phones)
        assertEquals(listOf("ada@example.org", "ada@example.com"), one.emails)
        assertEquals(2, one.addresses.size)
        assertEquals(listOf("https://ada.example.org", "https://ada.phone.example"), one.websites)
        assertEquals("La Condesa", one.nickname)
    }

    @Test
    fun `what both cards hold is written once`() {
        // `ada@example.org` is on both cards in the measurement. A file
        // listing an address twice is wrong in the direction that gets an
        // export mistrusted.
        val one = Export.merge(listOf(fromTheServer, fromThePhone))

        assertEquals(1, one.emails.count { it == "ada@example.org" })
    }

    @Test
    fun `the same thing spelled differently is still the same thing`() {
        // The importer's comparisons, not `distinct()`: a card formats what it
        // holds, and two books format it differently.
        val one = Export.merge(
            listOf(
                Export.Person("u", "A", phones = listOf("+34600111222"), emails = listOf("ada@example.org"),
                    addresses = listOf("Plaza del Torico 7, Teruel"), websites = listOf("https://ada.example.org")),
                Export.Person("u", "A", phones = listOf("600 111 222"), emails = listOf("Ada@Example.ORG"),
                    addresses = listOf("plaza del torico 7, teruel, 44001"), websites = listOf("ada.example.org/")),
            ),
        )

        assertEquals(listOf("+34600111222"), one.phones, "the same number, written twice")
        assertEquals(listOf("ada@example.org"), one.emails, "case is not a second address")
        assertEquals(listOf("Plaza del Torico 7, Teruel"), one.addresses)
        assertEquals(listOf("https://ada.example.org"), one.websites, "a scheme is not a second site")
    }

    @Test
    fun `the first spelling is the one kept`() {
        // Not the tidiest: deciding that `+34 600 111 222` reads better than
        // `+34600111222` is not this file's business, and picking by hand
        // would mean the file disagrees with every screen.
        val one = Export.merge(
            listOf(
                Export.Person("u", "A", phones = listOf("+34600111222")),
                Export.Person("u", "A", phones = listOf("+34 600 111 222")),
            ),
        )

        assertEquals(listOf("+34600111222"), one.phones)
    }

    @Test
    fun `the fullest name is the heading`() {
        // A heading has to be picked. Both cards are this person - the UID
        // says so - so the longer name cannot lose anybody.
        assertEquals(
            "Ada Lovelace",
            Export.merge(
                listOf(Export.Person("u", "Ada"), Export.Person("u", "Ada Lovelace")),
            ).name,
        )
        assertEquals(
            "Ada Lovelace",
            Export.merge(
                listOf(Export.Person("u", "Ada Lovelace"), Export.Person("u", "")),
            ).name,
            "a card with no name on it does not blank the heading",
        )
    }

    @Test
    fun `two different notes are both kept`() {
        // A note is text somebody wrote, and the document gives it a paragraph,
        // so both fit. Keeping one would be the same bug a field along.
        val one = Export.merge(
            listOf(
                Export.Person("u", "A", note = "met at the conference"),
                Export.Person("u", "A", note = "owes me a book"),
            ),
        )

        assertTrue(one.note!!.contains("met at the conference"))
        assertTrue(one.note!!.contains("owes me a book"))
    }

    @Test
    fun `the same note on both cards is not written twice`() {
        assertEquals(
            "met at the conference",
            Export.merge(
                listOf(
                    Export.Person("u", "A", note = "met at the conference"),
                    Export.Person("u", "A", note = "met at the conference"),
                ),
            ).note,
        )
    }

    @Test
    fun `a birthday or a cadence on either card survives`() {
        // Both are read by the app itself - a birthday on a card and in no row
        // is still put on Upcoming - so losing one to the other book would take
        // something off a screen as well as out of the file.
        val one = Export.merge(
            listOf(
                Export.Person("u", "A", organization = null, birthday = null, cadence = null),
                Export.Person("u", "A", organization = "Analytical Engines", birthday = Triple(1815, 12, 10), cadence = Cadence.MONTHLY),
            ),
        )

        assertEquals(Triple(1815, 12, 10), one.birthday)
        assertEquals(Cadence.MONTHLY, one.cadence)
        assertEquals("Analytical Engines", one.organization)
    }

    @Test
    fun `one card is itself, untouched`() {
        // The overwhelmingly common case, and the one that must not be made
        // slower or stranger by any of the above.
        assertEquals(fromThePhone, Export.merge(listOf(fromThePhone)))
    }

    @Test
    fun `blank fields do not become entries`() {
        val one = Export.merge(
            listOf(
                Export.Person("u", "A", phones = listOf(""), emails = listOf("   "), nickname = "  "),
                Export.Person("u", "A", emails = listOf("a@b.c")),
            ),
        )

        assertEquals(emptyList(), one.phones)
        assertEquals(listOf("a@b.c"), one.emails)
        assertNull(one.nickname)
    }

    @Test
    fun `the document itself comes out with both cards in it`() {
        // End to end, because the point is the file somebody reads.
        val text = Export.markdown(
            people = listOf(Export.merge(listOf(fromTheServer, fromThePhone))),
            items = emptyList(),
            today = CivilDate(2026, 12, 22),
            w = words,
        )

        assertTrue(text.contains("ada@example.com"), "the email only the phone's card had")
        assertTrue(text.contains("+34600111222"), "the number only the phone's card had")
        assertTrue(text.contains("La Condesa"), "the nickname only the phone's card had")
        assertEquals(1, Regex("ada@example\\.org").findAll(text).count(), "and the shared address once")
    }
}
