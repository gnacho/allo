package club.cloudless.allo.data

import club.cloudless.allo.core.JsonException
import club.cloudless.allo.core.OfflineException
import club.cloudless.allo.core.ServerException
import club.cloudless.allo.core.Updates
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException

/**
 * Asks GitHub for the app's releases and downloads the APK of one (#333).
 *
 * A client of its own rather than the sync one: that one never follows a
 * redirect, so as not to replay the app token to another host, and an asset
 * download is always a redirect to GitHub's storage. This one carries no
 * credentials at all, so following is harmless.
 */
class ReleaseFeed internal constructor(engine: HttpClient, private val installed: String) {
    private val client = engine.config {
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 10 * 60_000
            socketTimeoutMillis = 30_000
        }
        expectSuccess = false
        followRedirects = true
    }

    /** Whether a release newer than [installed] is out, or why that cannot be told. */
    suspend fun check(): Updates.Check {
        val response = try {
            client.get(Updates.RELEASES_URL) {
                header("Accept", "application/vnd.github+json")
                header("X-GitHub-Api-Version", "2022-11-28")
                // GitHub refuses API requests that do not say who is asking.
                header("User-Agent", "Allo/$installed")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Updates.Check.Offline
        }
        val status = response.status.value
        if (Updates.rateLimited(status, response.headers["x-ratelimit-remaining"])) return Updates.Check.RateLimited
        if (status !in 200..299) return Updates.Check.Failed(status)
        val body = try {
            response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Updates.Check.Offline
        }
        return try {
            Updates.check(Updates.parse(body), installed)
        } catch (e: JsonException) {
            Updates.Check.Failed(status)
        }
    }

    /**
     * Streams [apk] into [write], telling [progress] the bytes so far and the
     * total (0 when unknown). Refuses anything [Updates.installable] does not
     * allow; checking the digest of what was written is the caller's, which
     * is where the bytes are. Throws [OfflineException] when the network
     * fails and [ServerException] when GitHub refuses.
     */
    suspend fun download(apk: Updates.Apk, write: (ByteArray, Int) -> Unit, progress: (Long, Long) -> Unit) {
        require(Updates.installable(apk)) { "not an APK of this app's releases" }
        try {
            client.prepareGet(apk.url) {
                header("Accept", "application/octet-stream")
                header("User-Agent", "Allo/$installed")
            }.execute { response ->
                val status = response.status.value
                if (status !in 200..299) throw ServerException(status, "")
                val total = apk.size.takeIf { it > 0 } ?: response.headers["Content-Length"]?.toLongOrNull() ?: 0
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = channel.readAvailable(buffer, 0, buffer.size)
                    if (n < 0) break
                    if (n == 0) {
                        if (channel.isClosedForRead) break
                        continue
                    }
                    try {
                        write(buffer, n)
                    } catch (e: Exception) {
                        throw WriteFailed(e)
                    }
                    done += n
                    progress(done, total)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerException) {
            throw e
        } catch (e: WriteFailed) {
            // The phone's own storage, not the network: said as what it is.
            throw e.cause
        } catch (e: Exception) {
            throw OfflineException(e.message ?: "network error", e)
        }
    }
}

private class WriteFailed(override val cause: Exception) : Exception(cause)
