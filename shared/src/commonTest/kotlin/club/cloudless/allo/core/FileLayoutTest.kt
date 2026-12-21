package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileLayoutTest {

    /**
     * A row that has been sent at least once, which is what most of this is
     * about: `remoteId` is how a row says it has a file up there at all.
     */
    private fun item(
        kind: Kind = Kind.NOTE,
        contact: String? = "ada",
        localId: String = "L1",
        etag: String? = null,
    ) = Item(localId, "$contact/${FileLayout.name(kind, localId)}", kind, "/b/", contact, jsonObj("body" to "x"), 0, etag)

    @Test
    fun `a row lives in its contact's own directory`() {
        assertEquals("ada/note-L1$SUFFIX", FileLayout.path(item()))
        // The reason for one directory per contact rather than one per kind:
        // writing Ada's note must not change the etag of anything Bruno has.
        assertNotEquals(
            FileLayout.dir(Kind.NOTE, "ada"),
            FileLayout.dir(Kind.NOTE, "bruno"),
        )
        // And everything of one person's is in the same place, whatever it is.
        assertEquals(
            FileLayout.dir(Kind.NOTE, "ada"),
            FileLayout.dir(Kind.GIFT, "ada"),
        )
    }

    @Test
    fun `rows that belong to nobody go in the book's own directory`() {
        // Life events and journal entries are the book's, not a person's.
        assertEquals("_book/life_event-L1$SUFFIX", FileLayout.path(item(Kind.LIFE_EVENT, contact = null)))
        assertEquals("_book", FileLayout.dir(Kind.JOURNAL_ENTRY, "ada"))
        // A row of a personal kind that somehow has no contact still needs
        // somewhere to be, rather than a path starting with a slash.
        assertEquals("_book", FileLayout.dir(Kind.NOTE, null))
        assertEquals("_book", FileLayout.dir(Kind.NOTE, ""))
    }

    @Test
    fun `a uid is turned into one path segment and never into a slash`() {
        // The ordinary case stays readable, because somebody will open this
        // folder in their own file browser.
        assertEquals("ada-1", FileLayout.safe("ada-1"))
        assertEquals("urn%3Auuid%3A4fbe8971", FileLayout.safe("urn:uuid:4fbe8971"))
        // The dangerous ones: a UID is free text in a vCard, so it can hold
        // anything, and nothing it holds may become a path.
        assertEquals("%2Fetc%2Fpasswd", FileLayout.safe("/etc/passwd"))
        assertEquals("..%2F..%2Froot", FileLayout.safe("../../root"))
        for (uid in listOf("a/b", "../x", "a\\b", "a?b", "a#b", "a b", "ñ", "日本")) {
            val safe = FileLayout.safe(uid)
            assertTrue('/' !in safe && '\\' !in safe, "$uid became $safe")
            assertTrue(safe.isNotEmpty(), uid)
        }
        // Accented text survives as its UTF-8 bytes, which is what the server
        // would store anyway.
        assertEquals("%C3%B1", FileLayout.safe("ñ"))
    }

    @Test
    fun `however the server spells a folder back, it is the same folder`() {
        // A PROPFIND answer is not obliged to encode an href the way the
        // request did. All of these are the directory this app wrote, and
        // comparing them as text would make the phone see no directory where
        // its rows live - and conclude that somebody had deleted them.
        val written = FileLayout.safe("urn:uuid:ada")
        for (spelling in listOf("urn%3Auuid%3Aada", "urn%3auuid%3aada", "urn:uuid:ada")) {
            assertEquals(written, FileLayout.canonical(spelling), spelling)
        }
        // Putting a name through the mill twice changes nothing, which is what
        // lets the same function be used on both sides of the comparison.
        assertEquals(written, FileLayout.canonical(written))
        for (uid in listOf("ada-1", "a b", "ñ", "日本", "a/b", "100%", "%", "%zz", "%4")) {
            val once = FileLayout.canonical(FileLayout.safe(uid))
            assertEquals(once, FileLayout.canonical(once), uid)
        }
        // And accented names survive the round trip rather than coming back as
        // mojibake, which is what a byte-by-byte decoder would do.
        assertEquals("ñ", FileLayout.decode(FileLayout.safe("ñ")))
        assertEquals("日本", FileLayout.decode(FileLayout.safe("日本")))
        assertEquals("añob", FileLayout.decode(FileLayout.safe("añob")))
        // A stray percent that is not an escape is left as it stands rather
        // than throwing, because it is somebody else's file name.
        assertEquals("100%", FileLayout.decode("100%"))
        assertEquals("%zz", FileLayout.decode("%zz"))
    }

    @Test
    fun `a file name says which kind and which row it holds`() {
        val ref = FileLayout.parse("note-L1$SUFFIX")
        assertEquals(Kind.NOTE, ref?.kind)
        assertEquals("L1", ref?.localId)
        // The kinds whose wire name has an underscore in it, which is where a
        // sloppier split would come apart.
        assertEquals(Kind.LIFE_EVENT, FileLayout.parse("life_event-L2$SUFFIX")?.kind)
        assertEquals("L2", FileLayout.parse("life_event-L2$SUFFIX")?.localId)
        assertEquals(Kind.JOURNAL_ENTRY, FileLayout.parse("journal_entry-L3$SUFFIX")?.kind)
        // A real local id is a UUID, which is full of the separator.
        val uuid = "0b1f4c2e-5a6d-4f8b-9c0d-1e2f3a4b5c6d"
        assertEquals(uuid, FileLayout.parse("note-$uuid$SUFFIX")?.localId)
        // Every kind round-trips, so adding one cannot quietly become
        // unreadable.
        for (k in Kind.entries) {
            assertEquals(FileLayout.Ref(k, uuid), FileLayout.parse(FileLayout.name(k, uuid)))
        }
    }

    @Test
    fun `anything that is not one of ours is not one of ours`() {
        // Somebody else's files in the same folder, and our own folder listing
        // itself. None of these may be read as a row.
        for (name in listOf(
            "note-L1.txt", "notes.json", "note.json", "note-$SUFFIX",
            "README.md", ".keep", "", "L1-note$SUFFIX", "x-note-L1$SUFFIX",
        )) {
            assertNull(FileLayout.parse(name), name)
        }
    }

    @Test
    fun `two books of one account never share a directory`() {
        // The case this exists for: an account holding its own contacts and a
        // book shared by somebody else, both of which end in `contacts`. If
        // they shared a directory each sync would read the other's rows as
        // missing and delete them.
        val mine = FileLayout.bookDir("/addressbooks/users/me/contacts/")
        val theirs = FileLayout.bookDir("/addressbooks/users/other/contacts/")
        assertNotEquals(mine, theirs)
        // Stable: the same book is the same directory on every phone and after
        // every reinstall, with nothing stored anywhere to agree on.
        assertEquals(mine, FileLayout.bookDir("/addressbooks/users/me/contacts/"))
        // The recognisable part is kept, because somebody will look at this.
        assertTrue(mine.startsWith("contacts-"), mine)
        // A trailing slash is not a different book.
        assertEquals(mine, FileLayout.bookDir("/addressbooks/users/me/contacts"))
        // And it is one segment whatever the href holds.
        assertTrue('/' !in FileLayout.bookDir("local:default/"), FileLayout.bookDir("local:default/"))
    }

    // --- What a listing means ------------------------------------------------

    private fun file(name: String, etag: String?) = FileRef("/b/ada/$name", etag, collection = false)

    @Test
    fun `a file the phone has never seen is read`() {
        val plan = FileLayout.plan(listOf(file("note-L1$SUFFIX", "e1")), emptyList())
        assertEquals(listOf("note-L1$SUFFIX"), plan.fetch)
        assertEquals(emptyList(), plan.remove)
    }

    @Test
    fun `a file at the version the phone holds is left alone`() {
        val held = listOf(item(localId = "L1", etag = "e1"))
        assertTrue(FileLayout.plan(listOf(file("note-L1$SUFFIX", "e1")), held).isEmpty)
        // Moved: read again.
        assertEquals(
            listOf("note-L1$SUFFIX"),
            FileLayout.plan(listOf(file("note-L1$SUFFIX", "e2")), held).fetch,
        )
    }

    @Test
    fun `without an etag from the server the file is read every time`() {
        // Wasteful and correct. The alternative is deciding a file is
        // unchanged on no evidence at all, which loses somebody's edit.
        val held = listOf(item(localId = "L1", etag = "e1"))
        assertEquals(
            listOf("note-L1$SUFFIX"),
            FileLayout.plan(listOf(file("note-L1$SUFFIX", null)), held).fetch,
        )
        // Same when it is the phone that has no etag for a row it holds: that
        // is a row written by the module transport, or restored from a backup.
        assertEquals(
            listOf("note-L1$SUFFIX"),
            FileLayout.plan(listOf(file("note-L1$SUFFIX", "e1")), listOf(item(localId = "L1", etag = null))).fetch,
        )
    }

    @Test
    fun `a row whose file is gone from the listing is gone`() {
        val plan = FileLayout.plan(listOf(file("note-L1$SUFFIX", "e1")), listOf(item(localId = "L1"), item(localId = "L2")))
        assertEquals(listOf("L2"), plan.remove)
    }

    @Test
    fun `a file this version cannot read is left exactly where it is`() {
        // A row written by a newer version of the app - a kind this one has
        // never heard of. The old version must not read it, must not count it,
        // and above all must not treat it as rubbish to tidy away: these two
        // versions are the same person's phone and laptop.
        val plan = FileLayout.plan(
            listOf(FileRef("/b/ada/wishlist-L9$SUFFIX", "e1", collection = false)),
            listOf(item(localId = "L1", etag = "e1")),
        )
        assertEquals(emptyList(), plan.fetch, "not ours to read")
        // L1's own file is genuinely not in the listing, so that row is gone -
        // but the unreadable one had no part in deciding it.
        assertEquals(listOf("L1"), plan.remove)
        assertTrue(FileLayout.plan(listOf(FileRef("/b/ada/wishlist-L9$SUFFIX", "e1", collection = false)), emptyList()).isEmpty)
    }

    @Test
    fun `a file answers for a row only if it is that row's file`() {
        // The id inside a file name is not enough on its own: the kind is the
        // other half of what the name says. A gift named L1 must not pass for
        // a note named L1 - which would leave the note looking present while
        // its own file had gone.
        val plan = FileLayout.plan(
            listOf(FileRef("/b/ada/gift-L1$SUFFIX", "e1", collection = false)),
            listOf(item(Kind.NOTE, localId = "L1", etag = "e1")),
        )
        assertEquals(listOf("gift-L1$SUFFIX"), plan.fetch)
        assertEquals(listOf("L1"), plan.remove)
    }

    @Test
    fun `a row that has never been sent is not missing from anywhere`() {
        // Written with no signal and still queued. There is nothing of it on
        // the server to be absent, and reading its absence as a deletion would
        // mean the sync eating what somebody wrote while they were offline.
        val unsent = item(localId = "L2").copy(remoteId = null, etag = null)
        val plan = FileLayout.plan(listOf(file("note-L1$SUFFIX", "e1")), listOf(item(localId = "L1", etag = "e1"), unsent))
        assertTrue(plan.isEmpty, "$plan")
    }

    @Test
    fun `the listing's own collections are not files`() {
        // Depth 1 includes the collection itself, and may include
        // sub-collections. Neither is a row, and neither says that a row is
        // missing.
        val plan = FileLayout.plan(
            listOf(
                FileRef("/b/ada/", "e1", collection = true),
                FileRef("/b/ada/note-L1$SUFFIX", "e2", collection = false),
                FileRef("/b/ada/sub/", "e3", collection = true),
            ),
            listOf(item(localId = "L1", etag = "e2")),
        )
        assertTrue(plan.isEmpty, "$plan")
    }

    private companion object {
        const val SUFFIX = FileLayout.SUFFIX
    }
}
