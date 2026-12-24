package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the in-app update check believes about GitHub's answer (#333). */
class UpdatesTest {
    private val hex = "a".repeat(64)

    private fun asset(name: String, url: String, digest: String?) =
        """{"name":"$name","size":1234,"browser_download_url":"$url"${digest?.let { ",\"digest\":\"$it\"" } ?: ""}}"""

    private fun release(tag: String, draft: Boolean = false, pre: Boolean = false, assets: List<String> = emptyList()) =
        """{"tag_name":"$tag","html_url":"https://github.com/gnacho/allo/releases/tag/$tag","body":"Notes for $tag","draft":$draft,"prerelease":$pre,"assets":[${assets.joinToString(",")}],"unknown":{"x":1}}"""

    private val ours = "https://github.com/gnacho/allo/releases/download/v0.2.0/allo-0.2.0.apk"

    @Test
    fun readsReleasesAndLeavesDraftsOut() {
        val body = "[" + listOf(
            release("v0.3.0", draft = true),
            release("v0.2.0", assets = listOf(asset("allo-0.2.0.apk", ours, "sha256:$hex"))),
            release("v0.1.0"),
        ).joinToString(",") + "]"
        val releases = Updates.parse(body)
        assertEquals(listOf("v0.2.0", "v0.1.0"), releases.map { it.version })
        val apk = releases[0].apk!!
        assertEquals(ours, apk.url)
        assertEquals(1234, apk.size)
        assertEquals(hex, apk.sha256)
        assertEquals("Notes for v0.2.0", releases[0].notes)
        assertNull(releases[1].apk)
    }

    @Test
    fun anythingButAListIsRefused() {
        assertFailsWith<JsonException> { Updates.parse("""{"message":"Not Found"}""") }
        assertFailsWith<JsonException> { Updates.parse("<!DOCTYPE html>") }
    }

    @Test
    fun onlyApksOfThisRepositoryAreKept() {
        val elsewhere = "https://example.com/allo.apk"
        val otherRepo = "https://github.com/someone/allo/releases/download/v0.2.0/allo.apk"
        val plain = "http://github.com/gnacho/allo/releases/download/v0.2.0/allo.apk"
        val body = "[" + release(
            "v0.2.0",
            assets = listOf(
                asset("allo.apk", elsewhere, "sha256:$hex"),
                asset("allo.apk", otherRepo, "sha256:$hex"),
                asset("allo.apk", plain, "sha256:$hex"),
                asset("allo.aab", ours.replace(".apk", ".aab"), "sha256:$hex"),
            ),
        ) + "]"
        assertNull(Updates.parse(body).single().apk)
    }

    @Test
    fun anApkWithoutADigestIsNotInstallable() {
        val body = "[" + release("v0.2.0", assets = listOf(asset("allo.apk", ours, null))) + "]"
        val apk = Updates.parse(body).single().apk!!
        assertNull(apk.sha256)
        assertFalse(Updates.installable(apk))
        assertFalse(Updates.installable(null))
        assertTrue(Updates.installable(apk.copy(sha256 = hex)))
    }

    @Test
    fun aDigestIsSha256Hex() {
        assertEquals(hex, Updates.sha256Of("sha256:$hex"))
        assertEquals(hex, Updates.sha256Of("sha256:${hex.uppercase()}"))
        assertNull(Updates.sha256Of("md5:$hex"))
        assertNull(Updates.sha256Of("sha256:abc"))
        assertNull(Updates.sha256Of("sha256:" + "g".repeat(64)))
        assertNull(Updates.sha256Of(null))
    }

    @Test
    fun aDownloadMatchesOnlyItsDigest() {
        val apk = Updates.Apk("allo.apk", ours, 1, hex)
        assertTrue(Updates.matches(apk, hex.uppercase()))
        assertFalse(Updates.matches(apk, "b".repeat(64)))
        assertFalse(Updates.matches(apk.copy(sha256 = null), hex))
    }

    @Test
    fun versionsCompareAsNumbers() {
        assertTrue(Updates.isNewer("v0.10.0", "0.9.9"))
        assertTrue(Updates.isNewer("v1.0.0", "0.99.99"))
        assertTrue(Updates.isNewer("0.1.1", "0.1"))
        assertFalse(Updates.isNewer("v0.1.0", "0.1.0"))
        assertFalse(Updates.isNewer("v0.1.0", "0.2.0"))
        assertFalse(Updates.isNewer("0.1.0.0", "0.1"))
    }

    @Test
    fun aDebugBuildIsItsNumbers() {
        // #332: a debug build ends with the commit it was made from.
        assertFalse(Updates.isNewer("v0.1.0", "0.1.0-e11ed0a"))
        assertFalse(Updates.isNewer("v0.1.0", "0.1.0-dev"))
        assertTrue(Updates.isNewer("v0.1.1", "0.1.0-e11ed0a"))
        assertTrue(Updates.isNewer("v0.2.0", "0.1.0+build.5"))
    }

    @Test
    fun somethingThatIsNotAVersionIsNeverOld() {
        assertFalse(Updates.isNewer("v9.0.0", "local"))
        assertFalse(Updates.isNewer("nightly", "0.1.0"))
    }

    @Test
    fun theNewestStableReleaseIsTheOneOffered() {
        val releases = Updates.parse(
            "[" + listOf(
                release("v0.4.0", pre = true),
                release("v0.3.0-beta"),
                release("v0.2.0"),
                release("v0.2.1"),
            ).joinToString(",") + "]",
        )
        val check = Updates.check(releases, "0.1.0")
        assertIs<Updates.Check.Newer>(check)
        assertEquals("v0.2.1", check.release.version)
        assertEquals(Updates.Check.UpToDate(releases[3]), Updates.check(releases, "0.2.1"))
        assertIs<Updates.Check.UpToDate>(Updates.check(releases, "0.3.0-e11ed0a"))
    }

    @Test
    fun noStableReleaseIsSaidSo() {
        assertEquals(Updates.Check.NoReleases, Updates.check(emptyList(), "0.1.0"))
        val onlyPre = Updates.parse("[" + release("v0.2.0", pre = true) + "]")
        assertEquals(Updates.Check.NoReleases, Updates.check(onlyPre, "0.1.0"))
    }

    @Test
    fun theHourlyLimitIsToldApartFromOtherRefusals() {
        assertTrue(Updates.rateLimited(403, "0"))
        assertTrue(Updates.rateLimited(429, "0"))
        assertFalse(Updates.rateLimited(403, "12"))
        assertFalse(Updates.rateLimited(403, null))
        assertFalse(Updates.rateLimited(500, "0"))
    }
}
