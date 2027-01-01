package club.cloudless.allo.core

import kotlin.test.assertContains
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The failure that matters here is not an ugly document: it is a document that
 * is missing something, or that says something the app does not. Both are
 * invisible until the export is needed, which is the worst moment to find out.
 */
class ExportTest {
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
        moods = Journal.moods.associateWith { "[$it]" },
        mood = "Ánimo",
        whoWasThere = "Quién estaba",
        mentions = "Quién sale",
        place = "Dónde",
        breed = "Raza",
        every = { slug, n -> if (slug == "weekly") "cada $n semanas" else null },
        slug = { "<$it>" },
    )

    private val today = CivilDate.ofEpochDay(20_000)

    private fun day(epochDay: Long) = CivilDate.ofEpochDay(epochDay).toEpochDay() * 86_400 + 3_600

    private fun item(id: String, kind: Kind, contact: String?, vararg data: Pair<String, Any?>) =
        Item(id, null, kind, "local:default/", contact, jsonObj(*data), 0)

    private val ana = Export.Person("ana", "Ana Ruiz", phones = listOf("+34 600 123 456"), emails = listOf("ana@example.com"))
    private val luis = Export.Person("luis", "luis bravo", organization = "Fontanería Bravo")

    @Test
    fun `a call is dated by the day it was where the phone is`() {
        // Half past midnight in Madrid is still the day before in UTC. The
        // day a task is due is written as a day, and stays as it is.
        val midnight = today.toEpochDay() * 86_400
        val items = listOf(
            item("a", Kind.ACTIVITY, "ana", "summary" to "Llamada", "happened_at" to midnight - 1_800),
            item("t", Kind.TASK, "ana", "title" to "Carta", "due_at" to midnight - 86_400, "completed_at" to midnight - 1_800),
        )
        val out = Export.markdown(listOf(ana), items, today, words) { 3_600 }
        assertContains(out, "#### ${Export.day(today)} · Llamada")
        assertContains(out, "#### ${Export.day(today.plusDays(-1))} · Carta")
        assertContains(out, "- Hecha: ${Export.day(today)}")
    }

    @Test
    fun `a debt that was paid back says so, above the amount`() {
        // Measured before this: the file read the same whether the money had
        // come back or not, and the settled one was the larger of the two, so
        // a reader taking the archive at its word came away believing they
        // were owed nine hundred euros (#210).
        val md = Export.markdown(
            listOf(ana),
            listOf(
                item("d1", Kind.DEBT, "ana", "reason" to "El taladro", "amount" to 2_000L, "currency" to "EUR", "direction" to "they_owe"),
                item("d2", Kind.DEBT, "ana", "reason" to "Ya pagada", "amount" to 90_000L, "currency" to "EUR", "direction" to "they_owe", "status" to "settled"),
            ),
            CivilDate.ofEpochDay(20_000),
            words,
        )
        assertContains(md, "Estado: Saldada")
        // Once: the live one is not announced as settled.
        assertEquals(1, md.split("Estado: Saldada").size - 1, md)
        // And before the number it changes the meaning of.
        assertTrue(md.indexOf("Estado: Saldada") < md.indexOf("900.00 EUR"), md)
    }

    @Test
    fun `the fields a sheet shows are written down too`() {
        // Measured before this, on a device and then straight at the exporter:
        // six fields that a person's sheet reads out loud and the file did not
        // carry (#286). Written as a table of what somebody typed in, because
        // the failure is always the same shape - a kind gains a field, the
        // sheet shows it, and `details` never hears about it - and a list of
        // assertions one per field is a list somebody forgets to grow.
        val rows = listOf(
            Triple(Kind.JOURNAL_ENTRY, listOf("title" to "El dia", "mood" to "great"), "[great]"),
            Triple(Kind.LIFE_EVENT, listOf("title" to "Boda", "place" to "Granada"), "Granada"),
            Triple(Kind.RELATIONSHIP, listOf("other" to "luis", "type" to "sibling", "note" to "se ven poco"), "se ven poco"),
            Triple(Kind.GIFT, listOf("name" to "Bufanda", "status" to "idea", "amount" to 4_500L, "currency" to "EUR"), "45.00 EUR"),
            Triple(Kind.PET, listOf("name" to "Nube", "species" to "cat", "breed" to "siamés"), "siamés"),
        )
        for ((kind, data, expected) in rows) {
            val md = Export.markdown(
                listOf(ana, luis),
                listOf(item("x", kind, if (kind.bookScoped) null else "ana", *data.toTypedArray())),
                today,
                words,
            )
            assertContains(md, expected, message = "el fichero no dice $expected de un ${kind.wire}")
        }
    }

    @Test
    fun `a repeat of several periods is not written down as one`() {
        // The worst of the six: the file did not leave the repeat out, it said
        // a different one. A row the sheet reads out as "every 2 weeks" went
        // in as "weekly", and the file is the archive (#164, #210).
        val md = Export.markdown(
            listOf(ana),
            listOf(
                item("r1", Kind.REMINDER, "ana", "label" to "Regar", "frequency" to "weekly", "recur_every" to 2L),
                item("r2", Kind.REMINDER, "ana", "label" to "Llamar", "frequency" to "weekly", "recur_every" to 1L),
            ),
            today,
            words,
        )
        assertContains(md, "Repetición: cada 2 semanas")
        // Once: the one that really is weekly keeps saying so, rather than
        // every reminder growing a number it never had.
        assertEquals(1, md.split("Repetición: cada 2 semanas").size - 1, md)
        assertContains(md, "Repetición: <weekly>")
    }

    @Test
    fun `a repeat this reader has no phrase for is still written down`() {
        // `every` answers null for a frequency it has no plural for, and the
        // answer to not having the words is the slug, not silence.
        val md = Export.markdown(
            listOf(ana),
            listOf(item("r", Kind.REMINDER, "ana", "label" to "Pagar", "frequency" to "monthly", "recur_every" to 3L)),
            today,
            words,
        )
        assertContains(md, "Repetición: <monthly>")
    }

    @Test
    fun `a row written under two people names them both`() {
        // An event and an entry are each written out once under everybody
        // they are about. A copy that names nobody else reads as something
        // that happened alone, which is the row's own reason on a sheet and a
        // stronger one here: the file outlives the app that could join them
        // back up (#286).
        val md = Export.markdown(
            listOf(ana, luis),
            listOf(
                item("e", Kind.LIFE_EVENT, null, "title" to "Boda", "type" to "married",
                    "participants" to listOf(
                        jsonObj("contact" to "ana"),
                        jsonObj("contact" to "luis", "role" to "testigo"),
                    )),
                item("j", Kind.JOURNAL_ENTRY, null, "title" to "El dia", "mentions" to listOf("ana", "luis")),
            ),
            today,
            words,
        )
        // Under each of them, and in both copies.
        assertEquals(2, md.split("Quién estaba: Ana Ruiz, luis bravo (testigo)").size - 1, md)
        assertEquals(2, md.split("Quién sale: Ana Ruiz, luis bravo").size - 1, md)
    }

    @Test
    fun `a task that was finished says when`() {
        val md = Export.markdown(
            listOf(ana),
            listOf(
                item("t1", Kind.TASK, "ana", "title" to "Pendiente", "due_at" to 1_700_000_000L),
                item("t2", Kind.TASK, "ana", "title" to "Ya hecha", "due_at" to 1_700_000_000L, "completed_at" to 1_700_500_000L),
            ),
            CivilDate.ofEpochDay(20_000),
            words,
        )
        assertContains(md, "Hecha: 2023-11-20")
        // The open one carries no such line, which is what tells them apart.
        assertEquals(1, md.split("Hecha: ").size - 1, md)
    }

    @Test
    fun `every row held is written out`() {
        // The whole point. One of each kind, including the two that belong to
        // the book rather than to a person.
        val items = Kind.entries.mapIndexed { n, kind ->
            item("i$n", kind, if (kind.bookScoped) null else "ana", "title" to "T$n", "summary" to "T$n", "label" to "T$n", "name" to "T$n", "reason" to "T$n", "other_name" to "T$n")
        }
        val out = Export.markdown(listOf(ana), items, today, words)
        // Counted rather than eyeballed: one heading per row, so a kind that
        // falls through the formatting shows up here as a missing heading
        // instead of as a gap somebody notices years later.
        assertEquals(items.size, out.lines().count { it.startsWith("#### ") })
        for (n in items.indices) assertTrue("T$n" in out, "falta T$n en el documento")
    }

    @Test
    fun `the birthday and the rhythm are written down with the rest of the facts`() {
        // Both are things the app itself reads - the birthday goes on Upcoming
        // even when no row holds it, and the rhythm decides who turns up on
        // Home - so a file promising everything written about somebody has to
        // carry them (#162).
        val out = Export.markdown(
            listOf(ana.copy(birthday = Triple(1815, 12, 10), cadence = Cadence.WEEKLY)),
            emptyList(), today, words,
        )
        assertTrue("- Nacimiento: 1815-12-10" in out, "falta el cumpleanos:\n$out")
        assertTrue("- Cada cuánto: weekly" in out, "falta el ritmo:\n$out")
    }

    @Test
    fun `the address, the website and the nickname are written too`() {
        // No screen in this app shows these, and the file is an archive: a
        // postal address on a card is exactly what somebody reading it in ten
        // years wants to find (#164).
        val out = Export.markdown(
            listOf(
                ana.copy(
                    addresses = listOf("Calle Mayor 1, Madrid, 28001, ES"),
                    websites = listOf("https://ana.test"),
                    nickname = "Anita",
                ),
            ),
            emptyList(), today, words,
        )
        assertTrue("- Dirección: Calle Mayor 1, Madrid, 28001, ES" in out, out)
        assertTrue("- Web: https://ana.test" in out, out)
        assertTrue("- Apodo: Anita" in out, out)
    }

    @Test
    fun `the groups somebody is in are written on one line`() {
        // Sorted by hand, here or in another client, and filtered by on the
        // People screen: an archive without them has lost the sorting (#337).
        val out = Export.markdown(listOf(ana.copy(groups = listOf("Familia", "Amigos, viejos"))), emptyList(), today, words)
        assertTrue("- Grupos: Familia, Amigos, viejos" in out, out)
        assertFalse("- Grupos:" in Export.markdown(listOf(ana), emptyList(), today, words))
    }

    @Test
    fun `a group in two books is one group, whatever the capitals`() {
        val merged = Export.merge(
            listOf(ana.copy(groups = listOf("Family", "Work")), ana.copy(groups = listOf("family", "Climbing"))),
        )
        assertEquals(listOf("Family", "Work", "Climbing"), merged.groups)
    }

    @Test
    fun `the nickname is read before the numbers, as part of the name`() {
        val out = Export.markdown(
            listOf(ana.copy(nickname = "Anita")),
            emptyList(), today, words,
        )
        assertTrue(out.indexOf("- Apodo:") < out.indexOf("- Teléfono:"), out)
    }

    @Test
    fun `two addresses are both written`() {
        // Home and work is the ordinary case, and picking one would be
        // choosing for somebody which of their houses matters.
        val out = Export.markdown(
            listOf(ana.copy(addresses = listOf("Calle Mayor 1, Madrid", "Gran Vía 2, Madrid"))),
            emptyList(), today, words,
        )
        assertEquals(2, out.lines().count { it.startsWith("- Dirección: ") }, out)
    }

    @Test
    fun `a birthday with no year is written as the day it is`() {
        // `--MMDD` is a real card: somebody knows the day and not the year, and
        // inventing one would be worse than the shorter line.
        val out = Export.markdown(listOf(ana.copy(birthday = Triple(null, 2, 29))), emptyList(), today, words)
        assertTrue("- Nacimiento: 02-29" in out, out)
    }

    @Test
    fun `somebody with neither gets neither line`() {
        val out = Export.markdown(listOf(ana), emptyList(), today, words)
        assertTrue("Nacimiento" !in out && "Cada cuánto" !in out, out)
    }

    @Test
    fun `a rhythm with no wording of its own still says something`() {
        // The map comes from outside, so a build that forgot one must not print
        // an empty label: the wire name is worth more than a blank.
        val bare = words.copy(cadences = emptyMap())
        val out = Export.markdown(listOf(ana.copy(cadence = Cadence.MONTHLY)), emptyList(), today, bare)
        assertTrue("- Cada cuánto: monthly" in out, out)
    }

    @Test
    fun `a row whose person has gone is written anyway, not dropped`() {
        // The row is still somebody's history. Losing it quietly would be the
        // one bug an export cannot have.
        val out = Export.markdown(
            listOf(ana),
            listOf(
                item("a", Kind.NOTE, "ana", "title" to "De Ana"),
                item("b", Kind.NOTE, "fantasma", "title" to "De alguien que ya no está"),
            ),
            today, words,
        )
        assertTrue("De alguien que ya no está" in out)
        assertTrue("## Sin persona" in out)
    }

    @Test
    fun `a note with two paragraphs does not break what follows`() {
        // Written as a list item, the second paragraph would end the list and
        // everything after it would reparent. Headings cannot be broken that
        // way, which is why they are used.
        val body = "Primera línea.\n\nSegunda, después de un hueco.\n- y una viñeta suelta"
        val out = Export.markdown(
            listOf(ana),
            listOf(
                item("a", Kind.NOTE, "ana", "title" to "Larga", "body" to body),
                item("b", Kind.NOTE, "ana", "title" to "La siguiente"),
            ),
            today, words,
        )
        assertTrue(body in out, "el cuerpo tiene que ir tal cual")
        // Both notes are still headings at the same level afterwards.
        assertEquals(2, out.lines().count { it.startsWith("#### ") })
        assertTrue(out.indexOf("#### Larga") < out.indexOf(body))
        assertTrue(out.indexOf(body) < out.indexOf("La siguiente"))
    }

    @Test
    fun `a title with a newline in it does not become two headings`() {
        val out = Export.markdown(
            listOf(ana),
            listOf(item("a", Kind.NOTE, "ana", "title" to "Primera\n## Falsa cabecera")),
            today, words,
        )
        assertTrue("#### Primera ## Falsa cabecera" in out)
        assertFalse(out.lines().any { it == "## Falsa cabecera" }, "un título no puede abrir una sección")
    }

    @Test
    fun `dates are written the unambiguous way round`() {
        // 03/04 is two different days depending on who reads it.
        val out = Export.markdown(
            listOf(ana),
            listOf(item("a", Kind.ACTIVITY, "ana", "summary" to "Café", "happened_at" to day(19_815))),
            today, words,
        )
        val d = CivilDate.ofEpochDay(19_815)
        assertTrue("${d.year}-" in out)
        assertTrue("#### ${Export.day(d)} · Café" in out)
    }

    @Test
    fun `the most recent thing is first`() {
        val out = Export.markdown(
            listOf(ana),
            listOf(
                item("a", Kind.ACTIVITY, "ana", "summary" to "Vieja", "happened_at" to day(19_000)),
                item("b", Kind.ACTIVITY, "ana", "summary" to "Reciente", "happened_at" to day(19_990)),
            ),
            today, words,
        )
        assertTrue(out.indexOf("Reciente") < out.indexOf("Vieja"))
    }

    @Test
    fun `a row with no date still appears, after the dated ones`() {
        val out = Export.markdown(
            listOf(ana),
            listOf(
                item("a", Kind.ACTIVITY, "ana", "summary" to "Sin fecha"),
                item("b", Kind.ACTIVITY, "ana", "summary" to "Con fecha", "happened_at" to day(19_990)),
            ),
            today, words,
        )
        assertTrue("Sin fecha" in out)
        assertTrue(out.indexOf("Con fecha") < out.indexOf("Sin fecha"))
    }

    @Test
    fun `the card's own details are there`() {
        val out = Export.markdown(listOf(ana, luis), emptyList(), today, words)
        assertTrue("Teléfono: +34 600 123 456" in out)
        assertTrue("Correo: ana@example.com" in out)
        assertTrue("Organización: Fontanería Bravo" in out)
    }

    @Test
    fun `people are listed and ordered by name, whatever case it is in`() {
        val out = Export.markdown(listOf(ana, luis), emptyList(), today, words)
        assertTrue("## Contenido" in out)
        assertTrue(out.indexOf("- Ana Ruiz") < out.indexOf("- luis bravo"))
        assertTrue(out.indexOf("## Ana Ruiz") < out.indexOf("## luis bravo"))
    }

    @Test
    fun `a row about several people is under each of them`() {
        // A wedding with two people in it is not a row about one of them.
        val out = Export.markdown(
            listOf(ana, luis),
            listOf(
                item(
                    "a", Kind.LIFE_EVENT, null,
                    "title" to "La boda",
                    "participants" to JsonValue.Arr(listOf(jsonObj("contact" to "ana"), jsonObj("contact" to "luis"))),
                ),
            ),
            today, words,
        )
        assertEquals(2, Regex("La boda").findAll(out).count())
        assertFalse("## Sin persona" in out, "ya está bajo las dos personas")
    }

    @Test
    fun `the header counts what is in the file`() {
        val out = Export.markdown(
            listOf(ana, luis),
            listOf(item("a", Kind.NOTE, "ana", "title" to "x"), item("b", Kind.NOTE, "ana", "title" to "y")),
            today, words,
        )
        assertTrue("2 personas" in out)
        assertTrue("2 apuntes" in out)
    }

    @Test
    fun `a book with nothing in it is still a valid document`() {
        val out = Export.markdown(emptyList(), emptyList(), today, words)
        assertTrue(out.startsWith("# Allo"))
        assertTrue("0 personas" in out)
        assertFalse("## Contenido" in out, "un índice vacío es ruido")
    }

    @Test
    fun `money is written as money`() {
        val out = Export.markdown(
            listOf(ana),
            listOf(item("a", Kind.DEBT, "ana", "reason" to "La cena", "amount" to 2_050L, "currency" to "EUR", "direction" to "they_owe")),
            today, words,
        )
        assertTrue("Cantidad: 20.50 EUR" in out, out.substringAfter("La cena").take(120))
    }

    @Test
    fun `a birthday with no year keeps the day it has`() {
        // Half the birthdays in an address book have no year, and printing
        // 0000-05-09 would be worse than printing 05-09.
        val out = Export.markdown(
            listOf(ana),
            listOf(item("a", Kind.DATE, "ana", "label" to "Cumple", "kind" to "birthday", "month" to 5L, "day" to 9L)),
            today, words,
        )
        assertTrue("Fecha: 05-09" in out)
        assertFalse("0-05-09" in out)
    }

    @Test
    fun `a relationship says who it is with, not just what kind it is`() {
        val out = Export.markdown(
            listOf(ana, luis),
            listOf(item("a", Kind.RELATIONSHIP, "ana", "type" to "sibling", "other" to "luis")),
            today, words,
        )
        // Under Ana, the row reads as being with Luis. "sibling" alone would
        // leave the file saying she has a sibling and not who.
        assertTrue("#### luis bravo" in out, out.substringAfter("## Ana Ruiz").take(200))
        assertTrue("Tipo: <sibling>" in out)
    }


    @Test
    fun `no entry labels two different fields with the same word`() {
        // A debt once read "Tipo: Me debe" and "Tipo: 20.50 EUR", which is not
        // wrong so much as unreadable - and it was only visible by reading a
        // real export, which is why it is a test now. One row of every kind,
        // with every field filled in.
        val items = Kind.entries.mapIndexed { n, kind ->
            item(
                "i$n", kind, if (kind.bookScoped) null else "ana",
                "title" to "T$n", "summary" to "T$n", "label" to "T$n", "name" to "T$n", "reason" to "T$n",
                "kind" to "meeting", "type" to "sibling", "species" to "cat", "status" to "idea",
                "direction" to "they_owe", "frequency" to "monthly", "amount" to 1_000L, "currency" to "EUR",
                "month" to 5L, "day" to 9L, "next_at" to day(20_001), "due_at" to day(20_002),
                "happened_at" to day(19_999), "born" to jsonObj("year" to 2019L, "month" to 3L, "day" to 1L),
            )
        }
        val out = Export.markdown(listOf(ana), items, today, words)
        // Each block of "- Label: value" lines, between one heading and the next.
        var labels = mutableListOf<String>()
        for (line in out.lines() + "#### end") {
            if (line.startsWith("#")) {
                assertEquals(labels.size, labels.toSet().size, "etiqueta repetida en una entrada: $labels")
                labels = mutableListOf()
            } else if (line.startsWith("- ") && ": " in line) {
                labels.add(line.removePrefix("- ").substringBefore(": "))
            }
        }
    }

    @Test
    fun `a date in the heading is not repeated underneath it`() {
        // It read as if the two were different dates.
        val out = Export.markdown(
            listOf(ana),
            listOf(item("a", Kind.TASK, "ana", "title" to "Pagar", "due_at" to day(20_002))),
            today, words,
        )
        val stamp = Export.day(CivilDate.ofEpochDay(20_002))
        assertEquals(1, Regex(Regex.escape(stamp)).findAll(out).count(), out)
    }

    @Test
    fun `the card's own note is not filed as if it were a note row`() {
        // Two sections called "Nota" meaning different things, one of them the
        // vCard's NOTE and one of them the rows, is a document that has to be
        // explained before it can be read.
        val out = Export.markdown(
            listOf(ana.copy(note = "La conocí en la facultad.")),
            listOf(item("a", Kind.NOTE, "ana", "title" to "Alergias")),
            today, words,
        )
        assertTrue("### Sobre esta persona" in out)
        assertEquals(1, out.lines().count { it == "### ${words.kinds[Kind.NOTE]}" })
    }

    @Test
    fun `the file is named after the day it was made`() {
        assertEquals("allo-${Export.day(today)}.md", Export.fileName(today))
    }

    @Test
    fun `rows from different books gather under the one person`() {
        // Since #116 the export covers every book the phone holds, so one
        // person's section can be fed by two of them: what was written before
        // an account was connected, and what was written after. Which book a
        // row came from is an implementation detail of syncing, and has no
        // business being a heading in a file meant to be read in ten years.
        val out = Export.markdown(
            listOf(ana),
            listOf(
                Item("a", null, Kind.NOTE, "local:default/", "ana", jsonObj("title" to "Antes de la cuenta"), day(19_990)),
                Item("b", null, Kind.NOTE, "/carddav/u/work/", "ana", jsonObj("title" to "Despues de la cuenta"), day(19_995)),
            ),
            today, words,
        )

        assertEquals(1, out.lines().count { it == "## Ana Ruiz" })
        assertTrue("Antes de la cuenta" in out && "Despues de la cuenta" in out)
        assertFalse("local:default/" in out || "/carddav/" in out, "a book is not something a reader has to know about")
        assertTrue("1 personas · 2 apuntes" in out)
    }

    @Test
    fun `the archive keeps the words that were written, not the ones the server kept of them`() {
        // Measured on a device before this: a note whose edit the server
        // refused went into the file as the server's older sentence, and the
        // words its author wrote were nowhere in it. They are nowhere else
        // either - the op carrying them was dropped, and `rejectedInput` is
        // what is left (#234). The file promises "everything written about
        // them" and is the copy somebody keeps (#164, #238), so leaving them
        // out leaves them out of the only copy there is (#250).
        val out = Export.markdown(
            listOf(ana),
            listOf(
                item("n1", Kind.NOTE, "ana", "title" to "SEGUNDO", "body" to "lo que el servidor conservo").copy(
                    rejectedAt = 1_700_000_500,
                    rejectedStatus = 400,
                    rejectedInput = jsonObj("title" to "TERCER INTENTO", "body" to "lo que yo escribi"),
                ),
            ),
            today, words,
        )

        assertContains(out, "TERCER INTENTO")
        assertContains(out, "lo que yo escribi")
        assertFalse("SEGUNDO" in out, "the server's older heading is not what somebody wrote")
        assertFalse("lo que el servidor conservo" in out, "nor its older words")
    }

    @Test
    fun `a refused edit is filed under the date it was given, so the file reads in the order it says`() {
        // The conversion is done once for the whole document rather than
        // where an entry is printed: a refused edit that moved a date would
        // otherwise be shown under the new date and sorted under the old one.
        val out = Export.markdown(
            listOf(ana),
            listOf(
                item("t1", Kind.TASK, "ana", "title" to "Llamar al taller", "due_at" to day(19_990)).copy(
                    rejectedAt = 1_700_000_500,
                    rejectedInput = jsonObj("due_at" to day(19_995)),
                ),
                item("t2", Kind.TASK, "ana", "title" to "Recoger el coche", "due_at" to day(19_992)),
            ),
            today, words,
        )

        val order = out.lines().filter { it.startsWith("#### ") }
        assertEquals(
            listOf("#### 2024-09-29 · Llamar al taller", "#### 2024-09-26 · Recoger el coche"),
            order,
            "the written date is both what is shown and what the order is made of",
        )
    }

    @Test
    fun `a row nobody refused reads exactly as it did`() {
        // The conversion is a no-op for every row but one, and a change that
        // touches every row of every export has to be measured saying so.
        val rows = listOf(
            item("n1", Kind.NOTE, "ana", "title" to "Una nota", "body" to "su texto"),
            item("t1", Kind.TASK, "ana", "title" to "Una tarea", "due_at" to day(19_990)),
        )
        assertEquals(
            Export.markdown(listOf(ana), rows, today, words),
            Export.markdown(listOf(ana), rows.map { it.copy(rejectedInput = null) }, today, words),
        )
    }
}
