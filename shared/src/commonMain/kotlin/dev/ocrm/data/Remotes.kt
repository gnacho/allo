package dev.ocrm.data

import dev.ocrm.core.ChangePage
import dev.ocrm.core.Connection
import dev.ocrm.core.DavCard
import dev.ocrm.core.DavRemote
import dev.ocrm.core.DavSync
import dev.ocrm.core.DavXml
import dev.ocrm.core.Json
import dev.ocrm.core.JsonValue
import dev.ocrm.core.Kind
import dev.ocrm.core.OfflineException
import dev.ocrm.core.PrmRemote
import dev.ocrm.core.ServerException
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

/** The ocapps prm module (`/index.php/apps/prm/api/v1/`). */
class KtorPrmRemote(private val http: Http, private val connection: Connection) : PrmRemote {
    private fun url(path: String, vararg params: Pair<String, String?>): String {
        val b = URLBuilder(connection.prmBase + path)
        for ((k, v) in params) if (v != null) b.parameters.append(k, v)
        return b.buildString()
    }

    override suspend fun changes(book: String, since: Long, limit: Int): ChangePage =
        ChangePage.parse(http.send(HttpMethod.Get, url("changes", "book" to book, "since" to "$since", "limit" to "$limit")).bodyAsText())

    override suspend fun create(kind: Kind, book: String, contact: String?, input: JsonValue.Obj): JsonValue.Obj {
        val u = url(kind.collection, "book" to book, "contact" to if (kind.bookScoped) null else contact)
        return Json.parseObject(http.send(HttpMethod.Post, u, Json.write(input)).bodyAsText())
    }

    override suspend fun update(kind: Kind, id: Long, input: JsonValue.Obj): JsonValue.Obj =
        Json.parseObject(http.send(HttpMethod.Put, url("${kind.collection}/$id"), Json.write(input)).bodyAsText())

    override suspend fun delete(kind: Kind, id: Long) {
        http.send(HttpMethod.Delete, url("${kind.collection}/$id"))
    }

    override suspend fun dismissReminder(id: Long): JsonValue.Obj =
        Json.parseObject(http.send(HttpMethod.Post, url("reminders/$id/dismiss")).bodyAsText())

    /** Whether the server has the module at all (the CRM is optional there). */
    suspend fun available(book: String): Boolean = try {
        http.send(HttpMethod.Get, url("changes/latest", "book" to book))
        true
    } catch (e: ServerException) {
        if (e.status == 404) false else throw e
    }
}

/** CardDAV (Radicale behind OpenCloud). */
class KtorDavRemote(private val http: Http) : DavRemote {
    private val xml = ContentType("application", "xml").withParameter("charset", "utf-8")
    private val vcard = ContentType("text", "vcard").withParameter("charset", "utf-8")
    private val report = HttpMethod("REPORT")

    override suspend fun syncCollection(book: String, token: String?): DavSync {
        val r = http.send(report, http.absolute(book), DavXml.syncCollectionBody(token), xml) { header("Depth", "1") }
        return DavXml.toSync(DavXml.parse(r.bodyAsText()))
    }

    override suspend fun multiget(book: String, hrefs: List<String>): List<DavCard> {
        val r = http.send(report, http.absolute(book), DavXml.multigetBody(hrefs), xml) { header("Depth", "1") }
        return DavXml.parse(r.bodyAsText()).responses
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
