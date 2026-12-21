package club.cloudless.allo.data

import app.cash.sqldelight.db.SqlDriver
import club.cloudless.allo.db.OcrmDatabase

/**
 * Brings a database file up to the schema this build expects.
 *
 * The Android driver is handed the schema and does this itself. The JDBC one
 * is not: it opens whatever file is there and asks nothing, so without this
 * the desktop target would read an old file as though it were current, and
 * every migration would silently not happen.
 */
object Migrations {
    fun open(driver: SqlDriver) {
        val target = OcrmDatabase.Schema.version
        val stamped = version(driver)

        // A brand new file: build today's schema and say so.
        if (stamped == 0L && !exists(driver)) {
            OcrmDatabase.Schema.create(driver).value
            stamp(driver, target)
            return
        }

        // A file written before the schema had a version at all. It holds the
        // first schema, whatever today's is, because that is the only one that
        // shipped without a stamp. Creating it again would throw `table
        // contact already exists`, which is the failure this whole thing is
        // about; so it is read as version 1 and walked up from there.
        //
        // Adopting it used to be the whole of this branch, which was right
        // only while version 1 was also the current version: the file was
        // stamped 1 and then nothing migrated it, so the first migration added
        // after that would have skipped exactly the files that most needed it.
        val current = if (stamped == 0L) 1L else stamped

        when {
            current == target -> if (stamped == 0L) stamp(driver, target)
            current < target -> {
                OcrmDatabase.Schema.migrate(driver, current, target).value
                stamp(driver, target)
            }
            // Opened by an older build of the app after a newer one wrote it.
            // Nothing good can be done here, and carrying on would write rows
            // the newer schema cannot read back.
            else -> error("Database is at version $current but this build only knows version $target")
        }
    }

    /** Reads `user_version`, which is 0 for a file nobody has stamped. */
    fun version(driver: SqlDriver): Long = driver.executeQuery(
        null,
        "PRAGMA user_version",
        { cursor -> app.cash.sqldelight.db.QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L) },
        0,
    ).value

    /** Whether the first schema is already in there, version stamp or not. */
    private fun exists(driver: SqlDriver): Boolean = driver.executeQuery(
        null,
        "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = 'contact'",
        { cursor -> app.cash.sqldelight.db.QueryResult.Value(if (cursor.next().value) (cursor.getLong(0) ?: 0L) > 0L else false) },
        0,
    ).value

    // PRAGMA takes no bind parameters, hence the interpolation; the value is a
    // number from the generated schema, never anything typed by a person.
    private fun stamp(driver: SqlDriver, version: Long) {
        driver.execute(null, "PRAGMA user_version = $version", 0)
    }
}
