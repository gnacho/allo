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
                // Written as that version wrote it - plain SQL over the
                // columns it had - rather than through today's generated
                // query, which names columns added since and would fail
                // against this file for the wrong reason.
                old.execute(
                    null,
                    """
                    INSERT INTO contact (href, book, etag, vcard, uid, name, sort_key, is_group, dirty, is_new, deleted, conflict)
                    VALUES ('local:default/ada.vcf', 'local:default/', NULL, 'BEGIN:VCARD' || char(10) || 'END:VCARD', 'ada', 'Ada', 'ada', 0, 1, 1, 0, NULL)
                    """.trimIndent(),
                    0,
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
    fun `a row's name on the server survives becoming text`() {
        // The one thing version 2 is for. A phone that had synced carries ids
        // as integers; the new code compares them as strings, so `42` has to
        // come out as `"42"` and not as something that never matches - which
        // would show every synced row as unsynced and then take a second copy
        // of each from the server.
        //
        // Written with raw SQL because the generated queries are this build's,
        // and this build has no `server_id` to insert into.
        val file = File.createTempFile("allo-ids-", ".db")
        try {
            schemas.first().copyTo(file, overwrite = true)
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { old ->
                old.execute(null, "PRAGMA user_version = 1", 0)
                old.execute(
                    null,
                    "INSERT INTO item(local_id, server_id, kind, book, contact, data, updated_at, next_at) " +
                        "VALUES ('L1', 42, 'note', '/b/', 'ada', '{\"id\":42,\"body\":\"hola\"}', 7, NULL)",
                    0,
                )
                // A row that never reached the server stays unsent: CAST(NULL)
                // is NULL, and the screens read that as "sin sincronizar".
                old.execute(
                    null,
                    "INSERT INTO item(local_id, server_id, kind, book, contact, data, updated_at, next_at) " +
                        "VALUES ('L2', NULL, 'note', '/b/', 'ada', '{\"body\":\"sin enviar\"}', 8, NULL)",
                    0,
                )
                // And a queued delete, which carries the name of a row that is
                // already gone locally: it has to ask the server for "42" too.
                old.execute(
                    null,
                    "INSERT INTO pending_op(op_id, type, local_id, kind, book, contact, server_id, input) " +
                        "VALUES (1, 'delete', 'L9', 'note', '/b/', NULL, 99, NULL)",
                    0,
                )
            }
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { reopened ->
                Migrations.open(reopened)
                val q = OcrmDatabase(reopened).ocrmQueries
                assertEquals("42", q.itemByLocalId("L1").executeAsOne().remote_id)
                assertEquals("hola", q.itemByLocalId("L1").executeAsOne().data_.let { it.substringAfter("\"body\":\"").substringBefore("\"") })
                assertEquals(null, q.itemByLocalId("L2").executeAsOne().remote_id)
                // Found by the name the new code looks rows up with.
                assertEquals("L1", q.itemByRemoteId("note", "42").executeAsOne().local_id)
                assertEquals("99", q.pendingOps().executeAsOne().remote_id)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun `an unstamped database is adopted and then migrated the whole way`() {
        // What every desktop file written by the first releases looks like:
        // the old code called create() and never wrote user_version, so they
        // all read 0 while holding a full version 1 schema. Creating again
        // throws, which is the failure this whole thing is about.
        //
        // Built from the frozen 1.db rather than from Schema.create(), which
        // is how it used to be written: create() builds *today's* schema, so
        // that version of this test stopped describing a legacy file the
        // moment a second version existed, and passed by checking that a
        // current schema was stamped as version 1.
        //
        // The second half is the part that was missing. Adopting used to stamp
        // 1 and stop, so a file like this would have been marked up to date at
        // a version it was not and skipped every migration ever added.
        val file = File.createTempFile("allo-unstamped", ".db").apply { delete() }
        try {
            schemas.first().copyTo(file, overwrite = true)
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { old ->
                assertEquals(0L, Migrations.version(old), "the frozen file is meant to carry no stamp")
            }
            JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}").use { reopened ->
                Migrations.open(reopened)
                assertEquals(OcrmDatabase.Schema.version, Migrations.version(reopened))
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
