package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Which transport a book uses, and why it is asked once rather than every time.
 */
class TransportTest {

    @Test
    fun `a new book goes wherever the server can keep it`() {
        assertEquals(
            Transport.MODULE,
            Transports.pick(saved = null, syncedBefore = false, moduleAvailable = true),
        )
        // And a server without the module is not a server this app cannot use.
        // It used to be: every screen that needed the module was hidden, so
        // somebody with an ordinary account got a list of names and nothing
        // else.
        assertEquals(
            Transport.FILES,
            Transports.pick(saved = null, syncedBefore = false, moduleAvailable = false),
        )
    }

    @Test
    fun `a book keeps what it started with`() {
        // The module appearing later does not move anybody's rows into it.
        assertEquals(
            Transport.FILES,
            Transports.pick(saved = "files", syncedBefore = true, moduleAvailable = true),
        )
        // And the module going away does not move them out. The rows are in
        // its database either way; an endpoint that stopped answering is a
        // server to fix, not a reason to start again somewhere else.
        assertEquals(
            Transport.MODULE,
            Transports.pick(saved = "module", syncedBefore = true, moduleAvailable = false),
        )
    }

    @Test
    fun `a book from before this existed is on the module`() {
        // Upgrades. Every version until now could only use the module, so a
        // book with syncs behind it and no record has its rows numbered in
        // there. Reading it as undecided would offer it the file transport,
        // whose remote ids are paths - and then every row's name on the server
        // would be wrong.
        assertEquals(
            Transport.MODULE,
            Transports.pick(saved = null, syncedBefore = true, moduleAvailable = true),
        )
        assertEquals(
            Transport.MODULE,
            Transports.pick(saved = null, syncedBefore = true, moduleAvailable = false),
            "even if the module is not answering today",
        )
    }

    @Test
    fun `the wire names survive a round trip`() {
        // They are written into the database, so they are not free to change.
        for (t in Transport.entries) assertEquals(t, Transport.of(t.wire))
        assertEquals(null, Transport.of(null), "a book that has not decided")
        assertEquals(null, Transport.of("something else"), "and anything unknown is undecided too")
        assertEquals(listOf("module", "files"), Transport.entries.map { it.wire })
    }

    @Test
    fun `the file roots are tried user-first`() {
        val roots = FileBase.candidates("ada@example.com")

        // The account's own files come first: that is where a person's own
        // things belong. `/remote.php/webdav/` is the old compatibility root
        // and may be mapped anywhere, so it is the last resort rather than the
        // first guess, even though it is the shortest.
        assertEquals("/remote.php/dav/files/ada@example.com/", roots.first())
        assertEquals("/remote.php/webdav/", roots.last())
        assertTrue(roots.all { it.endsWith("/") }, "$roots")
        // Measured on a real server: all three answered 207 on one, and a
        // different server need not answer on all of them.
        assertEquals(3, roots.size)
    }

    @Test
    fun `the app's folder is hidden and has one slash`() {
        // A dot so that it does not show up in the web interface or in a
        // desktop client's folder listing. Somebody's files are theirs, and an
        // app that drops a visible folder of JSON into them has misunderstood
        // whose disk it is.
        assertTrue(FileBase.FOLDER.startsWith("."), FileBase.FOLDER)
        assertEquals("/remote.php/webdav/.allo/", FileBase.under("/remote.php/webdav/"))
        assertEquals(
            "/remote.php/webdav/.allo/",
            FileBase.under("/remote.php/webdav"),
            "a root given without its slash is the same root",
        )
    }
}
