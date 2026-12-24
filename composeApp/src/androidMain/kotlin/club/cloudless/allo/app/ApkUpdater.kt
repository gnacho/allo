package club.cloudless.allo.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import club.cloudless.allo.core.OfflineException
import club.cloudless.allo.core.ServerException
import club.cloudless.allo.core.Updates
import club.cloudless.allo.data.AndroidPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Downloads a release's APK into the cache and hands it to the system
 * installer (#333).
 *
 * Only assets of this repository's releases, and only kept when the file
 * matches the SHA-256 GitHub publishes for it. Android itself refuses an APK
 * signed with another key, so the digest guards against a corrupt or
 * truncated download rather than against somebody else's build.
 */
class ApkUpdater(private val context: Context, installed: String) : Updater {
    private val feed = AndroidPlatform.releases(installed)
    private val directory get() = File(context.cacheDir, DIRECTORY)

    override val installsInPlace: Boolean = !BuildConfig.DEBUG

    override suspend fun check(): Updates.Check = feed.check()

    override fun allowedToInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun openInstallSettings() {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    override suspend fun download(release: Updates.Release, progress: (Long, Long) -> Unit): Downloaded = withContext(Dispatchers.IO) {
        val apk = release.apk?.takeIf { Updates.installable(it) } ?: return@withContext Downloaded.FAILED
        val dir = directory.apply { mkdirs() }
        val part = File(dir, "download.part")
        val kept = apkFor(release)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            part.outputStream().use { out ->
                feed.download(apk, { bytes, n ->
                    out.write(bytes, 0, n)
                    digest.update(bytes, 0, n)
                }, progress)
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!Updates.matches(apk, actual)) {
                part.delete()
                return@withContext Downloaded.MISMATCH
            }
            if (!part.renameTo(kept)) {
                part.delete()
                return@withContext Downloaded.FAILED
            }
            // Only this release's APK is kept: an older one is not going to be installed.
            dir.listFiles()?.forEach { if (it.name != kept.name) it.delete() }
            Downloaded.DONE
        } catch (e: CancellationException) {
            part.delete()
            throw e
        } catch (e: OfflineException) {
            part.delete()
            Downloaded.OFFLINE
        } catch (e: ServerException) {
            part.delete()
            Downloaded.REFUSED
        } catch (e: Exception) {
            part.delete()
            Downloaded.FAILED
        }
    }

    override fun install(release: Updates.Release): Boolean {
        val file = apkFor(release).takeIf { it.exists() } ?: return false
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.isSuccess
    }

    override fun open(url: String): Boolean = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** The name a release's APK is kept under: its tag, with nothing in it that means a path. */
    private fun apkFor(release: Updates.Release) =
        File(directory, "allo-" + release.version.replace(Regex("[^0-9A-Za-z.-]"), "_").replace("..", "_") + ".apk")

    private companion object {
        /** Matches `res/xml/update_paths.xml`, the only folder the provider shares. */
        const val DIRECTORY = "updates"
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}

/**
 * The provider the system installer reads the downloaded APK through. A class
 * of its own so it can never be confused with another library's FileProvider
 * declared in the merged manifest.
 */
class UpdateFileProvider : FileProvider()
