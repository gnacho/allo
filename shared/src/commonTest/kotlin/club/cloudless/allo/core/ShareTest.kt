package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShareTest {
    @Test
    fun `a link shared from a browser keeps the page title and the link`() {
        assertEquals(
            Share.Text("Cómo podar un olivo", "https://example.org/podar-olivo"),
            Share.read("Cómo podar un olivo", "https://example.org/podar-olivo"),
        )
    }

    @Test
    fun `a message shared with no subject is all body`() {
        // The common case, and the reason the title is allowed to be empty: a
        // note with no title shows its first line, so there is nothing to
        // invent here.
        assertEquals(Share.Text("", "Te dejo la dirección: calle Mayor 3"), Share.read(null, "Te dejo la dirección: calle Mayor 3"))
        assertEquals(Share.Text("", "una línea\notra línea"), Share.read("", "una línea\notra línea"))
    }

    @Test
    fun `a title sent twice is kept once`() {
        // Several apps send the page title as the subject and again as the
        // first line of the text. Filed verbatim it reads as the row's name
        // and as its first line, the same sentence above itself.
        assertEquals(
            Share.Text("Cómo podar un olivo", "https://example.org/podar-olivo"),
            Share.read("Cómo podar un olivo", "Cómo podar un olivo\nhttps://example.org/podar-olivo"),
        )
    }

    @Test
    fun `a title repeated as the whole text leaves nothing underneath it`() {
        assertEquals(Share.Text("Cómo podar un olivo", ""), Share.read("Cómo podar un olivo", "Cómo podar un olivo"))
    }

    @Test
    fun `a first line that only looks similar is left alone`() {
        // Only an exact repetition is dropped. Guessing at near-matches would
        // silently throw away text somebody meant to keep.
        assertEquals(
            Share.Text("Podar un olivo", "Cómo podar un olivo\nhttps://example.org/x"),
            Share.read("Podar un olivo", "Cómo podar un olivo\nhttps://example.org/x"),
        )
    }

    @Test
    fun `an empty share is nothing to open a screen for`() {
        assertNull(Share.read(null, null))
        assertNull(Share.read("", ""))
        assertNull(Share.read("   ", "\n\n"))
    }

    @Test
    fun `a subject with no text at all is still something`() {
        assertEquals(Share.Text("Cumpleaños de Ana", ""), Share.read("Cumpleaños de Ana", null))
    }

    @Test
    fun `carriage returns from a web page do not become blank lines`() {
        // Text copied out of a web page arrives CRLF, and the \r travels all
        // the way to the list, the export and the server if nothing removes it.
        assertEquals(Share.Text("Título", "primera\nsegunda\ntercera"), Share.read("Título\r\n", "primera\r\nsegunda\rtercera\r\n"))
    }

    @Test
    fun `surrounding blank space is not part of what was shared`() {
        assertEquals(Share.Text("Título", "cuerpo"), Share.read("  Título  ", "\n  cuerpo \n\n"))
    }

    @Test
    fun `blank lines inside the text are kept, because somebody put them there`() {
        assertEquals(Share.Text("", "primer párrafo\n\nsegundo párrafo"), Share.read(null, "primer párrafo\n\nsegundo párrafo"))
    }

    @Test
    fun `a share with no subject gives up its first line to name an activity`() {
        // An activity shows only its summary in a list, so it cannot be
        // body-only the way a note can.
        val read = Share.read(null, "Quedamos el jueves\nDijo que llevaría las llaves")!!
        assertEquals(Share.Text("Quedamos el jueves", "Dijo que llevaría las llaves"), read.titled())
    }

    @Test
    fun `the line promoted to the title does not stay in the body as well`() {
        val read = Share.read(null, "Una sola línea")!!
        assertEquals(Share.Text("Una sola línea", ""), read.titled())
    }

    @Test
    fun `a share that already has a title is left exactly as it is`() {
        val read = Share.read("Título", "cuerpo")!!
        assertEquals(read, read.titled())
    }
}
