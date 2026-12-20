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
        when (val current = version(driver)) {
            target -> Unit
            // A file written before the schema had a version at all. It holds
            // the first schema and needs no work - only the stamp that says so.
            // Creating it again would throw `table contact already exists`,
            // which is the failure this whole change is about.
            0L -> if (exists(driver)) stamp(driver, 1) else {
                OcrmDatabase.Schema.create(driver).value
                stamp(driver, target)
            }
            in 1L until target -> {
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
