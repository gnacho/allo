package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.core.Backup
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.db.OcrmDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A favourite survives moving to another phone (#212).
 *
 * Measured end to end before this: somebody marked, a backup taken through
 * the real picker, and the word `favorite` nowhere in the file. Then the whole
 * round trip - clear the app, start with no account, restore - and five people
 * came back with nobody marked.
 *
 * It matters more than one column looks because there is no other route. The
 * mark is not in the vCard and is never sent, so sync cannot bring it back:
 * the backup is the only copy, and it was not carrying it.
 *
 * These tests are against a real database rather than the planner alone,
 * because half of the rule lives in SQL - `upsertContact` takes the larger of
 * what is here and what is arriving - and a planner test would not see a query
 * that wiped the mark on the way in.
 */
class FavouriteSurvivesTest {
    private val book = "/carddav/u/work/"
    private val db = OcrmDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it) })
    private val store = SqlStore(db)

    private fun card(uid: String, name: String = "Ada Lovelace") =
        "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:$uid\r\nFN:$name\r\nTEL:+34600123456\r\nEND:VCARD\r\n"

    private fun put(href: String, uid: String, favorite: Boolean = false, name: String = "Ada Lovelace") =
        store.upsertContact(StoredContact(href, book, "\"e1\"", card(uid, name), favorite = favorite))

    @Test
    fun `the mark goes into the file and comes back out`() {
        put("/b/ada.vcf", "ada-1")
        db.ocrmQueries.setFavorite(1L, "/b/ada.vcf")

        val text = Backup.write(Backup.Content(1_700_000_000, store.contacts(book), emptyList(), emptyList()))
        assertTrue(text.contains("favorite"), "the file has to carry it at all")
        assertEquals(true, Backup.read(text)?.contacts?.single()?.favorite)
    }

    @Test
    fun `a card arriving from the server does not clear it`() {
        // The reason the query takes the larger of the two rather than simply
        // writing what arrives: every pull rewrites the row, and sync has no
        // idea anybody was marked.
        put("/b/ada.vcf", "ada-1")
        db.ocrmQueries.setFavorite(1L, "/b/ada.vcf")

        put("/b/ada.vcf", "ada-1", name = "Ada Byron Lovelace")

        val row = store.contacts(book).single()
        assertEquals(true, row.favorite, "a newer card is not a reason to forget a choice")
        assertTrue(row.vcard.contains("Ada Byron Lovelace"), "and the card itself is still updated")
    }

    @Test
    fun `restoring a marked card onto an empty phone marks them`() {
        val file = Backup.Content(
            1_700_000_000,
            listOf(StoredContact("/b/ada.vcf", book, "\"e1\"", card("ada-1"), favorite = true)),
            emptyList(),
            emptyList(),
        )
        Backup.plan(file, emptyList(), emptyList()).contacts.forEach { store.upsertContact(it) }
        assertEquals(true, store.contacts(book).single().favorite)
    }

    @Test
    fun `restoring an unmarked card over a marked one leaves the mark`() {
        put("/b/ada.vcf", "ada-1")
        db.ocrmQueries.setFavorite(1L, "/b/ada.vcf")

        val file = Backup.Content(
            1_700_000_000,
            listOf(StoredContact("/b/ada.vcf", book, "\"e1\"", card("ada-1"), favorite = false)),
            emptyList(),
            emptyList(),
        )
        val plan = Backup.plan(file, store.contacts(book), emptyList())
        plan.contacts.forEach { store.upsertContact(it) }
        plan.markFavorite.forEach { db.ocrmQueries.setFavorite(1L, it) }

        assertEquals(true, store.contacts(book).single().favorite, "a restore adds; it never takes away")
    }
}
