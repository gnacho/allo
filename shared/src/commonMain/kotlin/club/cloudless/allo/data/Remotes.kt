package club.cloudless.allo.data

import club.cloudless.allo.core.ChangePage
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.DavCard
import club.cloudless.allo.core.DavRemote
import club.cloudless.allo.core.DavSync
import club.cloudless.allo.core.DavXml
import club.cloudless.allo.core.FileRef
import club.cloudless.allo.core.Listing
import club.cloudless.allo.core.FileRemote
import club.cloudless.allo.core.Json
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.OfflineException
import club.cloudless.allo.core.PrmRemote
import club.cloudless.allo.core.ServerException
import club.cloudless.allo.core.UnreadableException
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException

/**
 * One HTTP client for both servers, authenticated with the app token.
 *
 * @param current whether the phone is still paired with [connection]. Asked
 *   after every answer: one that arrives once the account is gone must not
 *   write the account's rows back onto the phone.
 */
class Http(
    private val client: HttpClient,
    private val connection: Connection,
    private val current: () -> Boolean = { true },
) {
    private val auth = connection.basicAuth()

    /**
     * @param extra anything else the request needs: `Depth`, `If-Match`.
     *
     * Not called `build`. It was, and the bug that came of it is worth the
     * note: inside `client.request { }` the receiver is an
     * `HttpRequestBuilder`, which has a `build()` method of its own, so
     * `build()` resolved to that method and the parameter was never called.
     * It compiled, every caller looked right, and for over a year no request
     * carried a single one of the headers written at the call sites - no
     * `Depth`, no `If-Match`, no `If-None-Match`. Caught by the first test
     * that asserted on a header rather than on a result.
     */
    suspend fun send(method: HttpMethod, target: String, body: String? = null, type: ContentType? = null, extra: HttpRequestBuilder.() -> Unit = {}): HttpResponse {
        val response = try {
            client.request {
                this.method = method
                url(target)
                header("Authorization", auth)
                if (body != null) setBody(TextContent(body, type ?: ContentType.Application.Json))
                extra()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // DNS, TLS, timeouts, no route: the phone is offline as far as sync goes.
            throw OfflineException(e.message ?: "network error", e)
        }
        if (!current()) throw OfflineException("disconnected")
        if (response.status.value >= 400) {
            throw ServerException(response.status.value, response.bodyAsText().take(300))
        }
        return response
    }

    fun absolute(path: String) = connection.server + path

    companion object {
        fun client(engine: HttpClient): HttpClient = engine.config {
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                requestTimeoutMillis = 60_000
            }
            expectSuccess = false
            followRedirects = false // never replay the Authorization header to another host
        }
    }
}

/**
 * Reads a response body, turning "this is not what I asked for" into a server
 * problem rather than letting a parser throw from the middle of sync.
 *
 * The first part of the body goes into the message, because when this happens
 * the first line is usually the whole diagnosis: `<!DOCTYPE html>` from a proxy
 * or a login page, `<?xml` from a server that routed the request somewhere
 * else entirely.
 */
private inline fun <T> read(what: String, body: String, parse: (String) -> T): T = try {
    parse(body)
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw UnreadableException("$what: ${body.trim().take(120).ifEmpty { "empty body" }}", e)
}

/** The ocapps prm module (`/index.php/apps/prm/api/v1/`). */
class KtorPrmRemote(private val http: Http, private val connection: Connection) : PrmRemote {
    private fun url(path: String, vararg params: Pair<String, String?>): String {
        val b = URLBuilder(connection.prmBase + path)
        for ((k, v) in params) if (v != null) b.parameters.append(k, v)
        return b.buildString()
    }

    override suspend fun changes(book: String, since: Long, limit: Int): ChangePage =
        read("changes", http.send(HttpMethod.Get, url("changes", "book" to book, "since" to "$since", "limit" to "$limit")).bodyAsText(), ChangePage::parse)

    override suspend fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj): JsonValue.Obj {
        val u = url(kind.collection, "book" to book, "contact" to if (kind.bookScoped) null else contact)
        return read("create ${kind.collection}", http.send(HttpMethod.Post, u, Json.write(input)).bodyAsText(), Json::parseObject)
    }

    override suspend fun update(kind: Kind, id: String, input: JsonValue.Obj): JsonValue.Obj =
        read("update ${kind.collection}", http.send(HttpMethod.Put, url("${kind.collection}/$id"), Json.write(input)).bodyAsText(), Json::parseObject)

    override suspend fun delete(kind: Kind, id: String) {
        http.send(HttpMethod.Delete, url("${kind.collection}/$id"))
    }

    override suspend fun dismissReminder(id: String): JsonValue.Obj =
        read("dismiss reminder", http.send(HttpMethod.Post, url("reminders/$id/dismiss")).bodyAsText(), Json::parseObject)

    /**
     * Whether the server has the module at all (the CRM is optional there).
     *
     * A 404 is the polite no. The other no is a page of HTML with a 200, which
     * is what a reverse proxy or a web route serves when nothing is listening
     * on the API, so the body has to be read rather than only counted: taking
     * that for a yes is what used to send the next request into the parser.
     */
    suspend fun available(book: String): Boolean = try {
        read("changes/latest", http.send(HttpMethod.Get, url("changes/latest", "book" to book)).bodyAsText(), Json::parseObject)
        true
    } catch (e: ServerException) {
        if (e.status == 404) false else throw e
    } catch (e: UnreadableException) {
        false
    }
}

/** CardDAV (Radicale behind OpenCloud). */
class KtorDavRemote(private val http: Http) : DavRemote {
    private val xml = ContentType("application", "xml").withParameter("charset", "utf-8")
    private val vcard = ContentType("text", "vcard").withParameter("charset", "utf-8")
    private val report = HttpMethod("REPORT")

    override suspend fun syncCollection(book: String, token: String?): DavSync {
        val r = http.send(report, http.absolute(book), DavXml.syncCollectionBody(token), xml) { header("Depth", "1") }
        return DavXml.toSync(read("sync-collection", r.bodyAsText(), DavXml::parse))
    }

    override suspend fun multiget(book: String, hrefs: List<String>): List<DavCard> {
        val r = http.send(report, http.absolute(book), DavXml.multigetBody(hrefs), xml) { header("Depth", "1") }
        return read("addressbook-multiget", r.bodyAsText(), DavXml::parse).responses
            .filter { it.addressData != null && (it.status == null || it.status in 200..299) }
            .map { DavCard(it.href, it.etag, it.addressData!!) }
    }

    override suspend fun put(href: String, vcard: String, ifMatch: String?, create: Boolean): String? {
        val r = http.send(HttpMethod.Put, http.absolute(href), vcard, this.vcard) {
            if (create) header("If-None-Match", "*")
            if (ifMatch != null) header("If-Match", ifMatch)
        }
        return r.headers["ETag"]
    }

    override suspend fun delete(href: String, ifMatch: String?) {
        http.send(HttpMethod.Delete, http.absolute(href)) {
            if (ifMatch != null) header("If-Match", ifMatch)
        }
    }

    /** Checks the code works before anything is stored: one cheap PROPFIND. */
    suspend fun check(book: String) {
        http.send(HttpMethod("PROPFIND"), http.absolute(book), PROPFIND_EMPTY, xml) { header("Depth", "0") }
    }

    private companion object {
        const val PROPFIND_EMPTY = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:displayname/></d:prop></d:propfind>"""
    }
}

/**
 * Plain WebDAV over Ktor: the fallback for servers without the `prm` module.
 *
 * Nothing here is CardDAV. The requests are the five a file store understands,
 * which is the point - this has to work on a stock ownCloud, Nextcloud or
 * anything else that speaks WebDAV, with nothing installed and nothing enabled.
 */
class KtorFileRemote(private val http: Http) : FileRemote {
    private val xml = ContentType("application", "xml").withParameter("charset", "utf-8")
    private val propfind = HttpMethod("PROPFIND")
    private val mkcol = HttpMethod("MKCOL")

    override suspend fun list(href: String, children: Boolean): Listing {
        val r = http.send(propfind, http.absolute(href), DavXml.PROPFIND_ETAGS, xml) {
            header("Depth", if (children) "1" else "0")
        }
        val all = read("propfind $href", r.bodyAsText(), DavXml::parse).responses
        val (ok, refused) = all.partition { it.status == null || it.status in 200..299 }
        // Every response refused is not a listing at all, it is a rejection
        // wearing a 207. Saying so is the difference between "this collection
        // is empty" and "this collection would not tell me", and only the
        // first of those is grounds for deleting anything.
        if (ok.isEmpty() && refused.isNotEmpty()) {
            throw UnreadableException("propfind $href: ${refused.size} responses, none readable")
        }
        return Listing(ok.map { FileRef(it.href, it.etag, it.collection) }, refused.size)
    }

    override suspend fun read(href: String): String? = try {
        http.send(HttpMethod.Get, http.absolute(href)).bodyAsText()
    } catch (e: ServerException) {
        // Deleted between the listing and the read, which is a race a sync
        // runs into rather than a failure: the next one will not list it.
        if (e.status == 404) null else throw e
    }

    /**
     * @param create asks the server to refuse if something is already there.
     *   Measured on an ownCloud-family server and **not honoured**: a PUT with
     *   `If-None-Match: *` over an existing file answered 204 and overwrote it,
     *   where `If-Match` on the same server answered 412 as it should.
     *
     *   Sent anyway, because a server that does honour it is right to, and
     *   nothing here depends on it: [FileSync] writes with `create = false`
     *   throughout, and the one place a file must not be clobbered - an edit
     *   racing another phone - is guarded by `If-Match`, which does work.
     */
    override suspend fun write(href: String, body: String, ifMatch: String?, create: Boolean): String? {
        val r = http.send(HttpMethod.Put, http.absolute(href), body, ContentType.Application.Json) {
            if (create) header("If-None-Match", "*")
            if (ifMatch != null) header("If-Match", ifMatch)
        }
        // Quoted, and some servers send the weak form. Stored as it arrives
        // and only ever compared with what the same server sends later, so the
        // only thing that matters is not inventing a difference here.
        return r.headers["ETag"] ?: r.headers["OC-ETag"]
    }

    override suspend fun remove(href: String, ifMatch: String?) {
        http.send(HttpMethod.Delete, http.absolute(href)) {
            if (ifMatch != null) header("If-Match", ifMatch)
        }
    }

    /**
     * MKCOL, making whatever is missing above it.
     *
     * Upwards from the collection wanted, not downwards from the server root.
     * The first attempt was the other way - split the path and MKCOL each
     * segment in turn - and the live test found it immediately: the first
     * thing it tried to create was `/remote.php/`, which is not a directory
     * anybody can make, and the answer to that stopped the sync and cost the
     * rows it was meant to be writing.
     *
     * So it asks for what it wants, and only if the answer is "there is
     * nothing above this" does it ask for the parent, recursively. An existing
     * collection answers 405, which ends the climb straight away - so the
     * usual case, where only the last directory is missing, is two requests.
     */
    override suspend fun makeCollection(href: String) = make(href, 0)

    private suspend fun make(href: String, climbed: Int) {
        try {
            http.send(mkcol, http.absolute(href))
            return
        } catch (e: ServerException) {
            // Already there: nothing to do, and nothing above it to check.
            if (e.status == 405) return
            // 409 is WebDAV's "the parent is not there" (measured on a real
            // server). 404 is what some answer instead for the same thing.
            if (e.status != 409 && e.status != 404) throw e
            val parent = href.trimEnd('/').substringBeforeLast('/', "").ifEmpty { throw e } + "/"
            // A guard against climbing for ever if a server answers 409 to
            // everything, including things it will never let anybody create.
            if (climbed >= MAX_CLIMB) throw e
            make(parent, climbed + 1)
            http.send(mkcol, http.absolute(href))
        }
    }

    private companion object {
        const val MAX_CLIMB = 8
    }
}
