package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NamesTest {
    private val book = listOf("José Pérez", "Ana Ruiz", "Tomás Muñoz", "Álvaro Gil", "Zoe Çelik")

    @Test
    fun `a name typed without its accent finds the person`() {
        // #76, measured against the real query: none of these found anybody.
        assertTrue(Names.matches("jose", "José Pérez"))
        assertTrue(Names.matches("perez", "José Pérez"))
        assertTrue(Names.matches("munoz", "Tomás Muñoz"))
        assertTrue(Names.matches("tomas", "Tomás Muñoz"))
        assertTrue(Names.matches("alvaro", "Álvaro Gil"))
        assertTrue(Names.matches("celik", "Zoe Çelik"))
    }

    @Test
    fun `typing the accent still works, which is the half that already did`() {
        assertTrue(Names.matches("José", "José Pérez"))
        assertTrue(Names.matches("josé", "José Pérez"))
        assertTrue(Names.matches("MUÑOZ", "Tomás Muñoz"))
    }

    @Test
    fun `it does not match somebody else`() {
        assertFalse(Names.matches("luis", "José Pérez"))
        assertFalse(Names.matches("ruiza", "Ana Ruiz"))
    }

    @Test
    fun `an empty search offers everybody`() {
        // A picker that shows nothing until something is typed hides the short
        // address book it was opened for.
        assertEquals(book, Names.search("", book) { it })
        assertEquals(book, Names.search("   ", book) { it })
    }

    @Test
    fun `the limit is applied after matching, not before`() {
        // Taking the first six and then filtering shows four people and calls
        // it the answer.
        val many = List(20) { "Persona $it" } + "José Pérez"
        assertEquals(listOf("José Pérez"), Names.search("jose", many, limit = 6) { it })
        assertEquals(6, Names.search("", many, limit = 6) { it }.size)
    }

    @Test
    fun `the order it was given in is the order it comes back in`() {
        // The lists handed to it are already sorted by sort key, and a picker
        // that reorders them is a picker nobody can find anybody in twice.
        assertEquals(listOf("José Pérez", "Ana Ruiz", "Álvaro Gil"), Names.search("r", book) { it })
    }

    @Test
    fun `folding is the same answer the stored sort key holds`() {
        // The search reads `sort_key`, which was written by an older build.
        // If these two ever disagree the column stops being searchable, and
        // nothing would say so: the rows simply stop being found.
        assertEquals("jose perez", Names.fold("José Pérez"))
        assertEquals("tomas munoz", Names.fold("Tomás Muñoz"))
        assertEquals("alvaro gil", Names.fold("Álvaro Gil"))
        assertEquals("zoe celik", Names.fold("Zoe Çelik"))
        // A letter with no folding of its own is left alone rather than
        // dropped, so a name outside this alphabet stays findable as itself.
        assertEquals("анна", Names.fold("Анна"))
        assertTrue(Names.matches("анна", "Анна Иванова"))
    }

    @Test
    fun `searching reads the name through the accessor it was given`() {
        data class Person(val uid: String, val name: String)
        val people = listOf(Person("a", "José Pérez"), Person("b", "Ana Ruiz"))
        assertEquals(listOf("a"), Names.search("jose", people) { it.name }.map { it.uid })
    }
}
