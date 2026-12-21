package club.cloudless.allo.data

import club.cloudless.allo.core.ChangePage
import club.cloudless.allo.core.Connection
import club.cloudless.allo.core.DavCard
import club.cloudless.allo.core.DavRemote
import club.cloudless.allo.core.DavSync
import club.cloudless.allo.core.DavXml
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

/** One HTTP client for both servers, authenticated with the app token. */
class Http(private val client: HttpClient, private val connection: Connection) {
    private val auth = connection.basicAuth()

    suspend fun send(method: HttpMethod, target: String, body: String? = null, type: ContentType? = null, build: HttpRequestBuilder.() -> Unit = {}): HttpResponse {
        val response = try {
            client.request {
                this.method = method
                url(target)
                header("Authorization", auth)
                if (body != null) setBody(TextContent(body, type ?: ContentType.Application.Json))
                build()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // DNS, TLS, timeouts, no route: the phone is offline as far as sync goes.
            throw OfflineException(e.message ?: "network error", e)
        }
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
