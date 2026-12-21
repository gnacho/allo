package club.cloudless.allo.data

import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.ServerException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The requests the file transport actually puts on the wire, and what it makes
 * of the answers.
 *
 * [FileSyncTest] has the rules; this has the HTTP. The shapes here were taken
 * from a real ownCloud-family server rather than from the RFC, because the
 * differences that bite are the ones servers add: `OC-ETag` next to `ETag`,
 * lower-case escapes in hrefs, a 405 for a collection that already exists.
 */
class FileRemoteTest {
    private val connection = Connection(
        server = "https://cloud.example",
        user = "me",
        token = "t",
        books = listOf("/remote.php/dav/addressbooks/users/me/contacts/"),
    )

    private val seen = mutableListOf<HttpRequestData>()

    private fun remote(answer: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): KtorFileRemote {
        val engine = MockEngine { request ->
            seen += request
            answer(request)
        }
        return KtorFileRemote(Http(Http.client(HttpClient(engine)), connection))
    }

    private fun HttpRequestData.text(): String =
        (body as? io.ktor.http.content.TextContent)?.text ?: ""

    @Test
    fun `a listing asks for the two properties it needs and nothing else`() = runTest {
        val r = remote { respond(LISTING, HttpStatusCode.MultiStatus, headersOf("Content-Type", "application/xml")) }
        r.list("/dav/.allo/book/", children = true)

        val req = seen.single()
        assertEquals("PROPFIND", req.method.value)
        assertEquals("1", req.headers["Depth"])
        assertEquals("https://cloud.example/dav/.allo/book/", req.url.toString())
        val body = req.text()
        assertTrue("getetag" in body && "resourcetype" in body, body)
        // Not allprop, which on a real server answers with quota, permissions,
        // share state and preview URLs for every entry - and a listing is the
        // request this design makes most often.
        assertTrue("allprop" !in body, body)
    }

    @Test
    fun `the cheap question is Depth 0`() = runTest {
        val r = remote { respond(ROOT_ONLY, HttpStatusCode.MultiStatus, headersOf("Content-Type", "application/xml")) }
        val refs = r.list("/dav/.allo/book/", children = false).refs
        assertEquals("0", seen.single().headers["Depth"])
        assertEquals(1, refs.size)
        assertEquals("\"5f2a\"", refs.single().etag)
        assertTrue(refs.single().collection)
    }

    @Test
    fun `a listing says which entries are folders and which are files`() = runTest {
        val r = remote { respond(LISTING, HttpStatusCode.MultiStatus, headersOf("Content-Type", "application/xml")) }
        val refs = r.list("/dav/.allo/book/", children = true).refs

        assertEquals(3, refs.size)
        // The collection itself comes first in a Depth 1 answer and is not one
        // of its own children.
        assertTrue(refs[0].collection)
        assertEquals("/dav/.allo/book/", refs[0].href)
        // A sub-collection, which is a contact's folder.
        assertTrue(refs[1].collection, "resourcetype said collection")
        assertEquals("/dav/.allo/book/ada/", refs[1].href)
        assertEquals("\"aaa\"", refs[1].etag)
        // And a file, which has a resourcetype element with nothing in it.
        assertEquals(false, refs[2].collection)
        assertEquals("/dav/.allo/book/ada/note-L1.json", refs[2].href)
        assertEquals("\"bbb\"", refs[2].etag)
    }

    @Test
    fun `a property the server could not answer is not read as a value`() = runTest {
        // Servers answer a PROPFIND in two parts: the properties they have,
        // 200, and the ones they do not, 404. Reading the second part as
        // values is how an entry ends up looking like a file with no etag.
        val r = remote { respond(SPLIT_PROPSTAT, HttpStatusCode.MultiStatus, headersOf("Content-Type", "application/xml")) }
        val refs = r.list("/dav/.allo/book/", children = true).refs
        assertEquals(1, refs.size)
        assertTrue(refs[0].collection)
        assertEquals("\"ccc\"", refs[0].etag)
    }

    @Test
    fun `a write sends the etag the server gave, in either header`() = runTest {
        // ownCloud sends both; some proxies strip `ETag` and leave `OC-ETag`.
        val withEtag = remote { respond("", HttpStatusCode.Created, headersOf("ETag", "\"111\"")) }
        assertEquals("\"111\"", withEtag.write("/dav/x.json", "{}", null, create = false))

        seen.clear()
        val ocOnly = remote { respond("", HttpStatusCode.Created, headersOf("OC-ETag", "\"222\"")) }
        assertEquals("\"222\"", ocOnly.write("/dav/x.json", "{}", null, create = false))

        seen.clear()
        val none = remote { respond("", HttpStatusCode.Created) }
        assertNull(none.write("/dav/x.json", "{}", null, create = false), "and no etag is a real answer too")
    }

    @Test
    fun `the conditions on a write are the headers a server understands`() = runTest {
        val r = remote { respond("", HttpStatusCode.NoContent) }
        r.write("/dav/x.json", "{}", ifMatch = "\"9\"", create = false)
        assertEquals("\"9\"", seen.last().headers["If-Match"])
        assertNull(seen.last().headers["If-None-Match"])

        r.write("/dav/y.json", "{}", ifMatch = null, create = true)
        assertEquals("*", seen.last().headers["If-None-Match"])
        assertNull(seen.last().headers["If-Match"])

        r.write("/dav/z.json", "{}", ifMatch = null, create = false)
        assertNull(seen.last().headers["If-Match"])
        assertNull(seen.last().headers["If-None-Match"])
    }

    @Test
    fun `reading something that has just been deleted is not a failure`() = runTest {
        // A sync lists a folder and then reads its files; anything can happen
        // in between, and another phone deleting one of them is not an error
        // worth stopping a sync for.
        val r = remote { respond("not found", HttpStatusCode.NotFound) }
        assertNull(r.read("/dav/gone.json"))

        seen.clear()
        val broken = remote { respond("boom", HttpStatusCode.InternalServerError) }
        assertFailsWith<ServerException> { broken.read("/dav/x.json") }
    }

    @Test
    fun `a folder that already exists counts as made`() = runTest {
        // MKCOL on an existing collection is 405, and the app asks for the
        // folder before every write rather than remembering whether it is
        // there - one request against a second piece of state that can be
        // wrong.
        val r = remote { respond("exists", HttpStatusCode.MethodNotAllowed) }
        r.makeCollection("/dav/.allo/book/ada/")
        assertEquals(1, seen.size, "and it does not then try to build the parents")
    }

    @Test
    fun `a folder with no parent yet climbs only as far as it has to`() = runTest {
        // The first write of all, on a server where the app has never stored
        // anything: `.allo` is not there, so MKCOL of the book inside it is a
        // 409 - WebDAV has no request that makes parents.
        //
        // It climbs from what it wants rather than descending from the server
        // root, and the difference is not academic. Descending meant the first
        // thing it ever asked for was `/remote.php/`, which nobody can create;
        // the live test found that on its first run, and the answer to it
        // stopped the sync and lost the rows it was meant to be writing.
        val r = remote { request ->
            val path = request.url.encodedPath
            val asked = seen.count { it.url.encodedPath == path && it.method.value == "MKCOL" }
            when {
                request.method.value != "MKCOL" -> respond("", HttpStatusCode.OK)
                // This one is already there, which ends the climb.
                path == "/dav/" -> respond("exists", HttpStatusCode.MethodNotAllowed)
                // These two have no parent yet, the first time they are asked.
                path in setOf("/dav/.allo/book/", "/dav/.allo/") && asked == 1 ->
                    respond("conflict", HttpStatusCode.Conflict)
                else -> respond("", HttpStatusCode.Created)
            }
        }
        r.makeCollection("/dav/.allo/book/")

        assertEquals(
            listOf("/dav/.allo/book/", "/dav/.allo/", "/dav/", "/dav/.allo/", "/dav/.allo/book/"),
            seen.filter { it.method.value == "MKCOL" }.map { it.url.encodedPath },
            "asked, climbed to something that exists, then built back down",
        )
        // Never the server's own root, which is what descending did.
        assertTrue(seen.none { it.url.encodedPath == "/" }, "${seen.map { it.url.encodedPath }}")
    }

    @Test
    fun `a server that refuses everything is not climbed for ever`() = runTest {
        // A 409 to every request, including to things nobody may create. The
        // climb has to stop and report rather than walk to the root and back.
        val r = remote { respond("conflict", HttpStatusCode.Conflict) }
        assertFailsWith<ServerException> { r.makeCollection("/a/b/c/d/e/f/g/h/i/j/k/") }
        assertTrue(seen.size < 30, "stopped climbing: ${seen.size} requests")
    }

    @Test
    fun `a server that answers a listing with a login page says so plainly`() = runTest {
        // The failure that matters more than it looks: a sync reads "the
        // server listed nothing" as "everything here was deleted", so HTML
        // read as an empty answer would delete somebody's history.
        val r = remote { respond("<!DOCTYPE html><html>Log in", HttpStatusCode.OK, headersOf("Content-Type", "text/html")) }
        val e = assertFailsWith<club.cloudless.allo.core.UnreadableException> { r.list("/dav/.allo/book/", children = true) }
        assertTrue("DOCTYPE" in (e.message ?: ""), e.message ?: "")
    }

    @Test
    fun `a listing of nothing but refusals is not a listing`() = runTest {
        // A 207 is a success, and every response inside it is a 403. The parse
        // works, the status line is fine, and what comes out of filtering the
        // refusals away is an empty list - the same value as "this collection
        // is empty". Sync subtracts a listing from what the phone holds, so
        // that one value meant deleting the book. Issue #93.
        val r = remote {
            respond(
                """<?xml version="1.0"?>
                <d:multistatus xmlns:d="DAV:">
                  <d:response>
                    <d:href>/dav/.allo/book/one/</d:href>
                    <d:status>HTTP/1.1 403 Forbidden</d:status>
                  </d:response>
                  <d:response>
                    <d:href>/dav/.allo/book/two/</d:href>
                    <d:status>HTTP/1.1 403 Forbidden</d:status>
                  </d:response>
                </d:multistatus>""",
                HttpStatusCode.MultiStatus,
                headersOf("Content-Type", "application/xml"),
            )
        }
        val e = assertFailsWith<club.cloudless.allo.core.UnreadableException> {
            r.list("/dav/.allo/book/", children = true)
        }
        assertTrue("none readable" in (e.message ?: ""), e.message ?: "")
    }

    @Test
    fun `a listing that refused only part of itself says how much`() = runTest {
        // One folder readable, one refused. This one is a listing - it just is
        // not a complete one, and sync needs to be told so it does not read the
        // gap as a deletion.
        val r = remote {
            respond(
                """<?xml version="1.0"?>
                <d:multistatus xmlns:d="DAV:">
                  <d:response>
                    <d:href>/dav/.allo/book/</d:href>
                    <d:propstat>
                      <d:prop><d:getetag>"root"</d:getetag>
                        <d:resourcetype><d:collection/></d:resourcetype></d:prop>
                      <d:status>HTTP/1.1 200 OK</d:status>
                    </d:propstat>
                  </d:response>
                  <d:response>
                    <d:href>/dav/.allo/book/gone/</d:href>
                    <d:status>HTTP/1.1 403 Forbidden</d:status>
                  </d:response>
                </d:multistatus>""",
                HttpStatusCode.MultiStatus,
                headersOf("Content-Type", "application/xml"),
            )
        }
        val listing = r.list("/dav/.allo/book/", children = true)
        assertEquals(1, listing.refs.size)
        assertEquals(1, listing.refused)
    }

    // --- The address book, which had the same bug ----------------------------

    @Test
    fun `the address book's own conditions reach the wire too`() {
        // Not about files at all. The headers written at every call site were
        // being dropped by `Http.send`, and CardDAV is where that mattered
        // most: a create without `If-None-Match: *` can overwrite a contact
        // that is already there, and an edit without `If-Match` overwrites
        // whatever somebody else changed meanwhile instead of being refused.
        //
        // This is the test that would have caught it, which is why it is here
        // rather than only the ones for the new transport.
        val dav = KtorDavRemote(Http(Http.client(HttpClient(MockEngine { request ->
            seen += request
            respond("", HttpStatusCode.Created, headersOf("ETag", "\"1\""))
        })), connection))

        runTest {
            dav.put("/dav/ab/new.vcf", "BEGIN:VCARD", ifMatch = null, create = true)
            assertEquals("*", seen.last().headers["If-None-Match"])

            dav.put("/dav/ab/old.vcf", "BEGIN:VCARD", ifMatch = "\"7\"", create = false)
            assertEquals("\"7\"", seen.last().headers["If-Match"])

            dav.delete("/dav/ab/old.vcf", ifMatch = "\"7\"")
            assertEquals("\"7\"", seen.last().headers["If-Match"])

            // And the login check, which without a Depth is a request for the
            // whole collection: RFC 4918 says an absent Depth on PROPFIND
            // means infinity.
            dav.check("/dav/ab/")
            assertEquals("0", seen.last().headers["Depth"])
        }
    }

    private companion object {
        /** Trimmed from a real answer, keeping the shapes that caused trouble. */
        const val LISTING = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
  <d:response>
    <d:href>/dav/.allo/book/</d:href>
    <d:propstat><d:prop>
      <d:getetag>&quot;5f2a&quot;</d:getetag>
      <d:resourcetype><d:collection/></d:resourcetype>
    </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/.allo/book/ada/</d:href>
    <d:propstat><d:prop>
      <d:getetag>&quot;aaa&quot;</d:getetag>
      <d:resourcetype><d:collection/></d:resourcetype>
    </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
  </d:response>
  <d:response>
    <d:href>/dav/.allo/book/ada/note-L1.json</d:href>
    <d:propstat><d:prop>
      <d:getetag>&quot;bbb&quot;</d:getetag>
      <d:resourcetype/>
    </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
  </d:response>
</d:multistatus>"""

        const val ROOT_ONLY = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/dav/.allo/book/</d:href>
    <d:propstat><d:prop>
      <d:getetag>&quot;5f2a&quot;</d:getetag>
      <d:resourcetype><d:collection/></d:resourcetype>
    </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
  </d:response>
</d:multistatus>"""

        const val SPLIT_PROPSTAT = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/dav/.allo/book/</d:href>
    <d:propstat><d:prop>
      <d:getetag>&quot;ccc&quot;</d:getetag>
      <d:resourcetype><d:collection/></d:resourcetype>
    </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
    <d:propstat><d:prop>
      <d:quota-used-bytes/>
    </d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat>
  </d:response>
</d:multistatus>"""
    }
}
