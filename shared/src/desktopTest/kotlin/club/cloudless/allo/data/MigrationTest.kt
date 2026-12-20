package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.db.OcrmDatabase
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The schema used to have no migrations at all, which nothing noticed because
 * the generated `create` only ever ran against an empty file. These tests run
 * it against files that are not empty, which is the case that reaches phones.
 */
class MigrationTest {
    /** Every .sqm in the repository, which is what the schema is derived from. */
    private val migrations = File("src/commonMain/sqldelight/migrations")
        .listFiles { f -> f.extension == "sqm" }.orEmpty()
        .sortedBy { it.nameWithoutExtension.toInt() }

    /** The .db frozen for each released version. */
    private val schemas = File("src/commonMain/sqldelight/databases")
        .listFiles { f -> f.extension == "db" }.orEmpty()
        .sortedBy { it.nameWithoutExtension.toInt() }

    @Test
    fun `the schema version matches the migrations on disk`() {
        // A .sqm numbered wrongly, or one added without regenerating, shows up
        // as a version nobody meant to ship.
        assertEquals(migrations.size.toLong(), OcrmDatabase.Schema.version)
        assertEquals("0", migrations.first().nameWithoutExtension, "the first migration has to be 0.sqm, or the derived version jumps to 2 and every installed copy tries to create tables it already has")
    }

    @Test
    fun `every shipped version has its schema frozen in the repository`() {
        // Without this the .db files quietly stop matching what is released,
        // and the comparison below starts proving nothing.
        assertEquals(
            OcrmDatabase.Schema.version,
            schemas.lastOrNull()?.nameWithoutExtension?.toLong(),
            "run :shared:generateCommonMainOcrmDatabaseSchema after changing the schema",
        )
    }

    @Test
    fun `the migrations still produce the schema that was released`() {
        // The classic way to break people who already upgraded: edit a .sqm
        // that has shipped instead of adding the next one. A fresh install
        // stays fine, so only this catches it.
        val built = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OcrmDatabase.Schema.create(it).value }
        val frozen = JdbcSqliteDriver("jdbc:sqlite:${schemas.last().absolutePath}")
        assertEquals(objects(frozen), objects(built))
    }

    @Test
    fun `a database from the first released version keeps its rows`() {
        // Starts from the .db actually shipped as version 1, not from
        // `Schema.create`, which would only ever build today's schema and so
        // would exercise no migration at all. As versions are added this test
        // keeps migrating the whole way up without being touched.
        val first = schemas.first()
        val file = File.createTempFile("allo-v${first.nameWithoutExtension}-", ".db")
        try {
            first.copyTo(file, overwrite = true)
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { old ->
                // The frozen file carries no stamp; a phone on that version did.
                old.execute(null, "PRAGMA user_version = ${first.nameWithoutExtension}", 0)
                OcrmDatabase(old).ocrmQueries.upsertContact(
                    href = "local:default/ada.vcf", book = "local:default/", etag = null,
                    vcard = "BEGIN:VCARD\nEND:VCARD", uid = "ada", name = "Ada", sort_key = "ada",
                    is_group = 0, dirty = 1, is_new = 1, deleted = 0, conflict = null,
                )
            }
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { reopened ->
                Migrations.open(reopened)
                assertEquals(OcrmDatabase.Schema.version, Migrations.version(reopened))
                // The point of a migration: the row written by the old version
                // is still readable by the new one.
                val rows = OcrmDatabase(reopened).ocrmQueries.contactsInBook("local:default/").executeAsList()
                assertEquals(listOf("Ada"), rows.map { it.name })
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `an unstamped database is adopted instead of recreated`() {
        val file = File.createTempFile("allo-unstamped", ".db").apply { delete() }
        try {
            // What every desktop file in existence looks like: the old code
            // called create() and never wrote user_version, so they all read 0
            // while holding a full schema. Creating again throws.
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { old ->
                OcrmDatabase.Schema.create(old).value
                assertEquals(0L, Migrations.version(old))
            }
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { reopened ->
                Migrations.open(reopened)
                assertEquals(1L, Migrations.version(reopened))
                assertTrue(OcrmDatabase(reopened).ocrmQueries.contactsInBook("local:default/").executeAsList().isEmpty())
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `an empty file is created and stamped`() {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            Migrations.open(driver)
            assertEquals(OcrmDatabase.Schema.version, Migrations.version(driver))
            assertTrue(OcrmDatabase(driver).ocrmQueries.contactsInBook("local:default/").executeAsList().isEmpty())
        }
    }

    /** Tables and indexes as SQLite itself stored them, whitespace flattened. */
    private fun objects(driver: JdbcSqliteDriver): List<String> = driver.executeQuery(
        null,
        "SELECT sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY name",
        { cursor ->
            val out = mutableListOf<String>()
            while (cursor.next().value) out += cursor.getString(0).orEmpty().replace(Regex("\\s+"), " ").trim()
            app.cash.sqldelight.db.QueryResult.Value(out.toList())
        },
        0,
    ).value
}
