package club.cloudless.allo.data

import club.cloudless.allo.core.OfflineException
import club.cloudless.allo.core.ServerException
import club.cloudless.allo.core.Updates
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** How each answer GitHub can give comes out of the update check (#333). */
class ReleaseFeedTest {
    private val hex = "a".repeat(64)
    private val url = "https://github.com/gnacho/allo/releases/download/v0.2.0/allo.apk"
    private val body = """[{"tag_name":"v0.2.0","html_url":"https://github.com/gnacho/allo/releases/tag/v0.2.0","body":"New","draft":false,"prerelease":false,
        "assets":[{"name":"allo.apk","size":3,"browser_download_url":"$url","digest":"sha256:$hex"}]}]"""

    private fun feed(installed: String = "0.1.0", answer: MockEngine) = ReleaseFeed(HttpClient(answer), installed)

    @Test
    fun aNewerReleaseIsFound() = runBlocking<Unit> {
        var agent: String? = null
        val check = feed(answer = MockEngine { r ->
            agent = r.headers["User-Agent"]
            respond(body, HttpStatusCode.OK)
        }).check()
        assertIs<Updates.Check.Newer>(check)
        assertEquals("v0.2.0", check.release.version)
        assertEquals("Allo/0.1.0", agent)
    }

    @Test
    fun theSameVersionIsUpToDate() = runBlocking<Unit> {
        assertIs<Updates.Check.UpToDate>(feed("0.2.0-e11ed0a", MockEngine { respond(body, HttpStatusCode.OK) }).check())
    }

    @Test
    fun noReleasesIsSaidSo() = runBlocking<Unit> {
        assertEquals(Updates.Check.NoReleases, feed(answer = MockEngine { respond("[]", HttpStatusCode.OK) }).check())
    }

    @Test
    fun theHourlyLimitIsSaidSo() = runBlocking<Unit> {
        val limited = MockEngine { respond("{}", HttpStatusCode.Forbidden, headersOf("x-ratelimit-remaining", "0")) }
        assertEquals(Updates.Check.RateLimited, feed(answer = limited).check())
        val forbidden = MockEngine { respond("{}", HttpStatusCode.Forbidden, headersOf("x-ratelimit-remaining", "40")) }
        assertEquals(Updates.Check.Failed(403), feed(answer = forbidden).check())
    }

    @Test
    fun noNetworkIsOffline() = runBlocking<Unit> {
        assertEquals(Updates.Check.Offline, feed(answer = MockEngine { throw java.io.IOException("unreachable") }).check())
    }

    @Test
    fun somethingThatIsNotReleasesIsAFailure() = runBlocking<Unit> {
        assertEquals(Updates.Check.Failed(200), feed(answer = MockEngine { respond("<html>", HttpStatusCode.OK) }).check())
    }

    @Test
    fun theApkIsStreamedToTheCaller() = runBlocking<Unit> {
        val apk = Updates.Apk("allo.apk", url, 3, hex)
        val got = java.io.ByteArrayOutputStream()
        feed(answer = MockEngine { respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK) })
            .download(apk, { b, n -> got.write(b, 0, n) }, { _, _ -> })
        assertContentEquals(byteArrayOf(1, 2, 3), got.toByteArray())
    }

    @Test
    fun aRefusedDownloadSaysWho() = runBlocking<Unit> {
        val apk = Updates.Apk("allo.apk", url, 3, hex)
        assertFailsWith<ServerException> {
            feed(answer = MockEngine { respond("", HttpStatusCode.NotFound) }).download(apk, { _, _ -> }, { _, _ -> })
        }
        assertFailsWith<OfflineException> {
            feed(answer = MockEngine { throw java.io.IOException("gone") }).download(apk, { _, _ -> }, { _, _ -> })
        }
        Unit
    }

    @Test
    fun onlyThisAppsApksAreDownloaded() = runBlocking<Unit> {
        val elsewhere = Updates.Apk("allo.apk", "https://example.com/allo.apk", 3, hex)
        assertFailsWith<IllegalArgumentException> {
            feed(answer = MockEngine { respond(byteArrayOf(1), HttpStatusCode.OK) }).download(elsewhere, { _, _ -> }, { _, _ -> })
        }
        val unchecked = Updates.Apk("allo.apk", url, 3, null)
        assertFailsWith<IllegalArgumentException> {
            feed(answer = MockEngine { respond(byteArrayOf(1), HttpStatusCode.OK) }).download(unchecked, { _, _ -> }, { _, _ -> })
        }
        Unit
    }
}
