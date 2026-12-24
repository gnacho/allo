package club.cloudless.allo.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Desktop target, for developing the screens without an emulator. The secret
 * is a file readable only by the user; this target is not meant to ship.
 */
class FileSecretStore(private val file: File) : SecretStore {
    override fun load(): String? = file.takeIf { it.exists() }?.readText()
    override fun save(value: String) {
        file.parentFile?.mkdirs()
        file.writeText(value)
        runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
    }
    override fun clear() { file.delete() }
}

object DesktopPlatform {
    fun ocrm(dir: File = File(System.getProperty("user.home"), ".ocrm")): Ocrm {
        dir.mkdirs()
        val dbFile = File(dir, "allo.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        // Not `if (fresh) create(...)`: that opened an existing file without
        // ever asking what version it was, so a migrated build would have read
        // an old file as though it were current. The Android driver does this
        // itself; the JDBC one does not, and the difference was invisible until
        // there was a migration to miss.
        Migrations.open(driver)
        return Ocrm(OcrmDatabase(driver), FileSecretStore(File(dir, "connection")), HttpClient(CIO), allowHttp = true)
    }

    /** The app's releases on GitHub, for the build named [installed] (#333). */
    fun releases(installed: String): ReleaseFeed = ReleaseFeed(HttpClient(CIO), installed)
}
