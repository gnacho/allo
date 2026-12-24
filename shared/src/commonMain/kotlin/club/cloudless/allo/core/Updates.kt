package club.cloudless.allo.core

/**
 * New versions of the app, as GitHub publishes them (#333).
 *
 * The rules only: which releases count, whether one is newer than what is
 * installed, and which asset may be downloaded and installed. Asking GitHub
 * and writing the file are the data layer's and the platform's, so all of
 * this is tested without a network.
 */
object Updates {
    const val OWNER = "gnacho"
    const val REPO = "allo"

    /** How many recent releases are read: the newest stable one is among them. */
    const val PER_PAGE = 10

    const val RELEASES_URL = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=$PER_PAGE"

    /** Where a release is read about when it cannot be installed from here. */
    const val RELEASES_PAGE = "https://github.com/$OWNER/$REPO/releases"

    /**
     * Only assets of this repository's releases are downloaded. GitHub
     * redirects them to its storage, which is fine: what was asked for is
     * named here, and the file is checked against the digest anyway.
     */
    const val DOWNLOAD_BASE = "https://github.com/$OWNER/$REPO/releases/download/"

    /** A published release: its tag, its page, its notes as written, and its APK if it has one. */
    data class Release(
        val version: String,
        val url: String,
        val notes: String,
        val prerelease: Boolean,
        val apk: Apk?,
    )

    /**
     * The APK attached to a release, with the SHA-256 GitHub publishes for
     * it. [sha256] is null on releases from before GitHub published digests,
     * and such an APK is never installed: see [installable].
     */
    data class Apk(val name: String, val url: String, val size: Long, val sha256: String?)

    /** What asking for a newer version came to. */
    sealed interface Check {
        data class Newer(val release: Release) : Check
        /** [newest] is the newest stable release, and it is not newer than this build. */
        data class UpToDate(val newest: Release) : Check
        /** The repository has no stable release yet. */
        data object NoReleases : Check
        /** The network was not there, or GitHub could not be reached. */
        data object Offline : Check
        /** GitHub refused: this network has used up its hourly requests. */
        data object RateLimited : Check
        /** GitHub answered, and not with releases. [status] is the HTTP status. */
        data class Failed(val status: Int) : Check
    }

    /**
     * The releases in a GitHub answer, newest first as GitHub sends them,
     * without drafts. Throws [JsonException] when [body] is not a list of
     * releases.
     */
    fun parse(body: String): List<Release> {
        val list = Json.parse(body) as? JsonValue.Arr ?: throw JsonException("not a list of releases")
        return list.items.mapNotNull { item ->
            val o = item as? JsonValue.Obj ?: return@mapNotNull null
            if (o.bool("draft") == true) return@mapNotNull null
            val tag = o.string("tag_name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Release(
                version = tag,
                url = o.string("html_url").orEmpty(),
                notes = o.string("body").orEmpty(),
                prerelease = o.bool("prerelease") == true,
                apk = o.array("assets").orEmpty()
                    .mapNotNull { it as? JsonValue.Obj }
                    .map { a ->
                        Apk(
                            name = a.string("name").orEmpty(),
                            url = a.string("browser_download_url").orEmpty(),
                            size = a.long("size") ?: 0,
                            sha256 = sha256Of(a.string("digest")),
                        )
                    }
                    .firstOrNull { isOurApk(it) },
            )
        }
    }

    /**
     * What the releases mean for [installed]: the newest stable release, and
     * whether it is newer. A pre-release is never offered, whether GitHub
     * marks it so or its tag does (`v0.2.0-beta`).
     */
    fun check(releases: List<Release>, installed: String): Check {
        val newest = releases
            .filter { !it.prerelease }
            .mapNotNull { r -> Version.parse(r.version)?.takeIf { !it.preRelease }?.let { r to it } }
            .maxByOrNull { it.second }
            ?: return Check.NoReleases
        return if (isNewer(newest.first.version, installed)) Check.Newer(newest.first) else Check.UpToDate(newest.first)
    }

    /**
     * [release] is a version newer than [installed]. Only the numbers are
     * compared: a debug build named `0.1.0-e11ed0a` (#332) is 0.1.0. A build
     * whose name is not a version at all is never told anything is newer.
     */
    fun isNewer(release: String, installed: String): Boolean {
        val candidate = Version.parse(release) ?: return false
        val current = Version.parse(installed) ?: return false
        return candidate > current
    }

    /** An APK attached to a release of this repository, downloaded over HTTPS. */
    fun isOurApk(apk: Apk): Boolean =
        apk.name.endsWith(".apk", ignoreCase = true) &&
            apk.url.startsWith(DOWNLOAD_BASE) &&
            !apk.url.substring(DOWNLOAD_BASE.length).contains("..")

    /** Whether [apk] may be downloaded and handed to the installer: ours, and with a digest to check. */
    fun installable(apk: Apk?): Boolean = apk != null && isOurApk(apk) && apk.sha256 != null

    /** Whether a downloaded file's SHA-256, in hex, is the one the release published. */
    fun matches(apk: Apk, actualHex: String): Boolean =
        apk.sha256 != null && apk.sha256.equals(actualHex, ignoreCase = true)

    /**
     * Whether a refused request is GitHub's hourly limit rather than any
     * other failure: 403 or 429 with no requests left.
     */
    fun rateLimited(status: Int, remaining: String?): Boolean =
        (status == 403 || status == 429) && remaining?.trim() == "0"

    /** `sha256:<hex>` as GitHub publishes it, reduced to the hex; null for anything else. */
    fun sha256Of(digest: String?): String? {
        val hex = digest?.trim()?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:") ?: return null
        return hex.lowercase().takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    /**
     * A version such as `0.2.26`, `v0.2.26`, `0.2.26-beta` or `0.2.26+build.5`.
     * Only the numbers are compared; a `-` suffix is kept as [preRelease] so a
     * release tagged that way is not offered, and a `+` suffix is ignored.
     */
    class Version private constructor(private val numbers: List<Int>, val preRelease: Boolean) : Comparable<Version> {
        override fun compareTo(other: Version): Int {
            for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
                val diff = numbers.getOrElse(i) { 0 }.compareTo(other.numbers.getOrElse(i) { 0 })
                if (diff != 0) return diff
            }
            return 0
        }

        override fun equals(other: Any?): Boolean = other is Version && compareTo(other) == 0
        override fun hashCode(): Int = numbers.dropLastWhile { it == 0 }.hashCode()
        override fun toString(): String = numbers.joinToString(".")

        companion object {
            private val pattern = Regex("""^[vV]?(\d{1,9}(?:\.\d{1,9}){0,3})(-[0-9A-Za-z.-]+)?(\+[0-9A-Za-z.-]+)?$""")

            /** Null when [text] is not a version. */
            fun parse(text: String): Version? {
                val m = pattern.matchEntire(text.trim()) ?: return null
                return Version(m.groupValues[1].split('.').map { it.toInt() }, m.groupValues[2].isNotEmpty())
            }
        }
    }
}
