package club.cloudless.allo.core

/**
 * A WebDAV server that only does files, close enough to the ones measured on
 * #61 to test [FileSync] against.
 *
 * The behaviour that matters, and that was checked against a real
 * ownCloud-family server rather than assumed:
 *
 * - **Etags propagate upwards.** Writing a file changes the etag of its
 *   directory, and of that directory's parents, all the way up. The whole
 *   descent in [FileSync] rests on this, so the fake has to do it or the tests
 *   would pass against a server that does not exist.
 * - **Every etag is opaque and changes on every write**, including rewriting
 *   the same bytes. A fake that hashed the content would quietly make
 *   "unchanged" mean "same content", which is not what a server promises.
 * - **PROPFIND Depth 1 lists the collection itself first**, then its children,
 *   one level only.
 * - **A missing collection is 404**, and MKCOL on one that exists is 405.
 */
class FakeFiles : FileRemote {
    private val files = linkedMapOf<String, String>()
    private val dirs = linkedSetOf<String>("/")
    private val etags = mutableMapOf<String, String>()
    private var tick = 0

    /** Every request made, so a test can show that a sync did *not* ask. */
    val calls = mutableListOf<String>()
    var offline = false

    /**
     * Drops the connection on the first request whose entry in [calls] this
     * matches, rather than on all of them.
     *
     * Needed to break a sync *halfway*, which is the only interesting way to
     * break one: a server that is unreachable from the first request never
     * gets as far as the bookkeeping that a half-finished descent is about.
     * The test that was supposed to cover it used plain [offline] and so could
     * not tell the right order of writes from the wrong one.
     */
    var offlineOn: ((String) -> Boolean)? = null

    /**
     * Called after each successful write, which is a test's way of being
     * somebody typing while a sync is running.
     */
    var onWrite: ((String) -> Unit)? = null

    /** Fails the next write of this href with 412, as a lost race does. */
    var conflictOn: String? = null

    /**
     * Answers 404 to every write and MKCOL, as a server does when the path
     * above is not there.
     */
    var noPathYet = false

    /** A server that sends no etag back on PUT, which some do not. */
    var quietPut = false

    /**
     * How this server spells an href back in a listing, which need not be how
     * it was asked for: `%3a` for `%3A`, or a colon left alone.
     */
    var spell: ((String) -> String)? = null

    /** Records the request, and refuses it if the test said to. */
    private fun check(call: String) {
        calls += call
        if (offline || offlineOn?.invoke(call) == true) throw OfflineException("no network")
    }

    private fun norm(href: String) = "/" + href.trim('/')

    private fun stamp(path: String) {
        // Up to the root, so a change anywhere shows at the top.
        var p = path
        while (true) {
            etags[p] = "e${++tick}"
            if (p == "/") break
            p = "/" + p.trim('/').substringBeforeLast('/', "").trim('/')
            if (p == "/") { etags["/"] = "e${++tick}"; break }
        }
    }

    // --- The server, as a test writes it -------------------------------------

    fun seedDir(href: String) {
        val p = norm(href)
        dirs += p
        var parent = p
        while (parent != "/") {
            parent = "/" + parent.trim('/').substringBeforeLast('/', "").trim('/')
            dirs += parent
        }
        stamp(p)
    }

    fun seedFile(href: String, body: String) {
        val p = norm(href)
        seedDir("/" + p.trim('/').substringBeforeLast('/'))
        files[p] = body
        stamp(p)
    }

    fun body(href: String): String? = files[norm(href)]
    fun etag(href: String): String? = etags[norm(href)]
    fun exists(href: String): Boolean = norm(href) in files || norm(href) in dirs
    fun fileNames(): Set<String> = files.keys.toSet()

    /** A change made on the server between syncs, by another phone. */
    fun touch(href: String, body: String) = seedFile(href, body)

    /**
     * A new etag on a collection without anything under it having changed, so
     * the cheap Depth 0 check does not short-circuit the next sync. Needed by
     * tests whose change is in how the server *answers* rather than in what it
     * holds - [refuse], [hideChildren] - since those leave no etag behind.
     */
    fun bump(href: String) = stamp(norm(href))

    /**
     * A server that lists a collection but nothing inside it, while the
     * contents are still there. A proxy with an opinion, a server mid-upgrade,
     * an index not yet rebuilt. Indistinguishable from an emptied book by
     * looking at the answer, which is why #93 deleted one for the other.
     */
    var hideChildren = false

    /**
     * The same, for one collection rather than all of them.
     *
     * The shape a bad answer actually arrives in: a server lists the book's
     * root perfectly well and then has nothing to say about one person's
     * folder. [hideChildren] cannot show that, because hiding the root's
     * children trips the guard at the top of `pull` and the descent never runs.
     */
    var hideChildrenOf: ((String) -> Boolean)? = null

    /**
     * Runs just before a listing is answered, which is a test's way of being
     * somebody clearing a folder while the sync is between requests.
     */
    var onList: ((String) -> Unit)? = null

    /**
     * A status answered to a collection's own PROPFIND, rather than inside a
     * parent's listing: an expired token, a share pulled, a server in trouble.
     * [refuse] cannot say this - it refuses a child *within* an answer, which
     * is a different thing and reaches the app as a count, not an exception.
     */
    var refuseListing: ((String) -> Int?)? = null

    fun remove(href: String) {
        val p = norm(href)
        files.remove(p)
        files.keys.filter { it.startsWith("$p/") }.forEach { files.remove(it) }
        dirs.removeAll { it == p || it.startsWith("$p/") }
        stamp("/" + p.trim('/').substringBeforeLast('/', "").trim('/'))
    }

    // --- FileRemote ----------------------------------------------------------

    /**
     * Responses this server answers with a status of its own instead of a
     * listing: a path to the number to put on it. A 403 on one folder is the
     * ordinary shape of a share being pulled while a sync runs, and until #93
     * it was indistinguishable from the folder not existing.
     */
    var refuse: ((String) -> Int?)? = null

    override suspend fun list(href: String, children: Boolean): Listing {
        val p = norm(href)
        check("propfind ${if (children) 1 else 0} $p")
        onList?.invoke(p)
        refuseListing?.invoke(p)?.let { throw ServerException(it, "refused") }
        if (p !in dirs) throw ServerException(404, "not found")
        val said = spell ?: { it }
        val self = FileRef(said("$p/".replace("//", "/")), etags[p], collection = true)
        if (!children || hideChildren || hideChildrenOf?.invoke(p) == true) return Listing(listOf(self))
        val kids = (dirs + files.keys)
            .filter { it != p && it.startsWith(if (p == "/") "/" else "$p/") }
            .filter { it.removePrefix(if (p == "/") "/" else "$p/").none { c -> c == '/' } }
        val refused = kids.count { refuse?.invoke(it) != null }
        val listedKids = kids.filter { refuse?.invoke(it) == null }
            .map { FileRef(said(if (it in dirs) "$it/" else it), etags[it], it in dirs) }
        // Every child refused and nothing readable is what the real transport
        // turns into an [UnreadableException]; the fake stops short of that so
        // a test can still look at the count.
        return Listing(listOf(self) + listedKids, refused)
    }

    override suspend fun read(href: String): String? {
        check("get ${norm(href)}")
        return files[norm(href)]
    }

    override suspend fun write(href: String, body: String, ifMatch: String?, create: Boolean): String? {
        val p = norm(href)
        check("put $p")
        if (noPathYet) throw ServerException(404, "not found")
        if (conflictOn == p) { conflictOn = null; throw ServerException(412, "precondition failed") }
        if (create && p in files) throw ServerException(412, "exists")
        if (ifMatch != null && etags[p] != ifMatch) throw ServerException(412, "changed")
        if ("/" + p.trim('/').substringBeforeLast('/') !in dirs) throw ServerException(409, "no collection")
        files[p] = body
        stamp(p)
        onWrite?.invoke(p)
        return if (quietPut) null else etags[p]
    }

    override suspend fun remove(href: String, ifMatch: String?) {
        val p = norm(href)
        check("delete $p")
        if (p !in files && p !in dirs) throw ServerException(404, "not found")
        if (ifMatch != null && etags[p] != ifMatch) throw ServerException(412, "changed")
        remove(p)
    }

    override suspend fun makeCollection(href: String) {
        check("mkcol ${norm(href)}")
        if (noPathYet) throw ServerException(404, "not found")
        seedDir(href)
    }
}
