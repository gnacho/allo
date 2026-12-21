package club.cloudless.allo.core

/**
 * Reads the WebDAV `multistatus` answers of CardDAV (PROPFIND, REPORT
 * sync-collection and addressbook-multiget) and writes the request bodies.
 *
 * Only what sync needs is read: each response's href, status, ETag and
 * address data, and the sync token. Elements are matched by local name, so
 * whatever prefix a server picks for `DAV:` or the CardDAV namespace works.
 */
object DavXml {
    data class Response(
        val href: String,
        val status: Int?,
        val etag: String?,
        val addressData: String?,
        /** `<d:resourcetype><d:collection/>`: a directory rather than a file. */
        val collection: Boolean = false,
    )
    data class Multistatus(val responses: List<Response>, val syncToken: String?)

    fun syncCollectionBody(token: String?): String =
        """<?xml version="1.0" encoding="utf-8"?>
<d:sync-collection xmlns:d="DAV:"><d:sync-token>${token?.let(::escape) ?: ""}</d:sync-token><d:sync-level>1</d:sync-level><d:prop><d:getetag/></d:prop></d:sync-collection>"""

    /**
     * PROPFIND for the file transport: what each entry is, and which version
     * of it the server has.
     *
     * Named properties rather than `<d:allprop/>`, which on a real server
     * answers with everything it knows about every entry - quota, permissions,
     * share state, preview URLs. Measured at 308 bytes an entry this way, and
     * a listing is the request this design makes most often.
     */
    const val PROPFIND_ETAGS: String =
        """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:getetag/><d:resourcetype/></d:prop></d:propfind>"""

    fun multigetBody(hrefs: List<String>): String =
        """<?xml version="1.0" encoding="utf-8"?>
<c:addressbook-multiget xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav"><d:prop><d:getetag/><c:address-data/></d:prop>""" +
            hrefs.joinToString("") { "<d:href>${escape(it)}</d:href>" } + "</c:addressbook-multiget>"

    fun parse(xml: String): Multistatus {
        val responses = mutableListOf<Response>()
        var token: String? = null
        // State for the response being read.
        var href: String? = null
        var status: Int? = null
        var propStatus: Int? = null
        var etag: String? = null
        var data: String? = null
        var propEtag: String? = null
        var propData: String? = null
        var collection = false
        var propCollection = false
        var inResponse = false
        var multistatus = false
        val path = ArrayDeque<String>()
        val text = StringBuilder()

        for (ev in tokenize(xml)) {
            when (ev) {
                is Ev.Open -> {
                    path.addLast(ev.name)
                    text.clear()
                    if (ev.name == "multistatus") multistatus = true
                    if (ev.name == "response") {
                        inResponse = true
                        href = null; status = null; propStatus = null; etag = null; data = null
                        collection = false
                    }
                    if (ev.name == "collection" && path.elementAtOrNull(path.size - 2) == "resourcetype") {
                        propCollection = true
                    }
                    if (ev.selfClosing) {
                        path.removeLast()
                    }
                }
                is Ev.Text -> text.append(ev.text)
                is Ev.Close -> {
                    val value = text.toString()
                    val parent = path.elementAtOrNull(path.size - 2)
                    when (ev.name) {
                        "href" -> if (inResponse && parent == "response") href = pathOf(value.trim())
                        "status" -> {
                            val code = Regex("HTTP/\\d(?:\\.\\d)?\\s+(\\d{3})").find(value)?.groupValues?.get(1)?.toInt()
                            if (parent == "propstat") propStatus = code else if (parent == "response") status = code
                        }
                        "getetag" -> if (inResponse) propEtag = value.trim().ifEmpty { null }
                        "address-data" -> if (inResponse) propData = value.ifEmpty { null }
                        "propstat" -> {
                            // A propstat that failed (404 for a property the
                            // server does not have) carries no values.
                            if (propStatus == null || propStatus in 200..299) {
                                etag = propEtag ?: etag
                                data = propData ?: data
                                collection = collection || propCollection
                            }
                            propStatus = null; propEtag = null; propData = null; propCollection = false
                        }
                        "response" -> {
                            href?.let { responses += Response(it, status, etag, data, collection) }
                            inResponse = false
                        }
                        "sync-token" -> if (!inResponse) token = value.trim().ifEmpty { null }
                    }
                    if (path.isNotEmpty()) path.removeLast()
                    text.clear()
                }
            }
        }
        // A document with no `multistatus` in it is not an empty address book,
        // it is a different document: a login page, a proxy's error page. The
        // difference matters more than it looks, because a first sync treats
        // "the server listed nothing" as "everything here was deleted there",
        // so reading HTML as an empty answer would delete the contacts.
        if (!multistatus) throw IllegalArgumentException("not a multistatus: " + xml.trim().take(80))
        return Multistatus(responses, token)
    }

    private sealed interface Ev {
        data class Open(val name: String, val selfClosing: Boolean) : Ev
        data class Close(val name: String) : Ev
        data class Text(val text: String) : Ev
    }

    /** Servers may answer with full URLs; the core works with paths. */
    private fun pathOf(href: String): String {
        if (!href.startsWith("http://") && !href.startsWith("https://")) return href
        val slash = href.indexOf('/', href.indexOf("//") + 2)
        return if (slash < 0) "/" else href.substring(slash)
    }

    private fun localName(qname: String) = qname.substringAfter(':').lowercase()

    private fun tokenize(xml: String): Sequence<Ev> = sequence {
        var i = 0
        while (i < xml.length) {
            val lt = xml.indexOf('<', i)
            if (lt < 0) {
                yield(Ev.Text(unescape(xml.substring(i))))
                break
            }
            if (lt > i) yield(Ev.Text(unescape(xml.substring(i, lt))))
            when {
                xml.startsWith("<![CDATA[", lt) -> {
                    val end = xml.indexOf("]]>", lt).let { if (it < 0) xml.length else it }
                    yield(Ev.Text(xml.substring(lt + 9, end)))
                    i = end + 3
                }
                xml.startsWith("<!--", lt) -> i = xml.indexOf("-->", lt).let { if (it < 0) xml.length else it + 3 }
                xml.startsWith("<?", lt) || xml.startsWith("<!", lt) -> i = xml.indexOf('>', lt).let { if (it < 0) xml.length else it + 1 }
                xml.startsWith("</", lt) -> {
                    val gt = xml.indexOf('>', lt)
                    yield(Ev.Close(localName(xml.substring(lt + 2, gt).trim())))
                    i = gt + 1
                }
                else -> {
                    val gt = tagEnd(xml, lt)
                    val inner = xml.substring(lt + 1, gt)
                    val self = inner.endsWith("/")
                    val name = inner.trimEnd('/').trim().split(Regex("\\s+"), limit = 2)[0]
                    yield(Ev.Open(localName(name), self))
                    if (self) yield(Ev.Close(localName(name)))
                    i = gt + 1
                }
            }
        }
    }

    /** The `>` closing a start tag, skipping any inside quoted attributes. */
    private fun tagEnd(xml: String, from: Int): Int {
        var quote: Char? = null
        for (i in from + 1 until xml.length) {
            val c = xml[i]
            if (quote != null) {
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == '>') {
                return i
            }
        }
        throw IllegalArgumentException("unterminated tag")
    }

    fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun unescape(s: String): String {
        if ('&' !in s) return s
        return Regex("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos);").replace(s) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> {
                    val code = if (e.startsWith("#x")) e.substring(2).toInt(16) else e.substring(1).toInt()
                    if (code > 0xFFFF) {
                        val v = code - 0x10000
                        charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
                    } else {
                        code.toChar().toString()
                    }
                }
            }
        }
    }

    /** Splits a sync-collection answer: 404 responses are removals. */
    fun toSync(ms: Multistatus): DavSync = DavSync(
        changed = ms.responses.filter { it.status == null || it.status in 200..299 }
            .filter { it.href.endsWith(".vcf") || it.etag != null }
            .filterNot { it.href.endsWith("/") }
            .map { DavRef(it.href, it.etag) },
        removed = ms.responses.filter { it.status == 404 }.map { it.href },
        token = ms.syncToken,
        // 404 is not in here: in a sync-collection that is the server saying a
        // card was deleted, which is the whole point of asking. Anything else
        // with a status of its own is a response that could not be read, and a
        // listing missing part of itself is not evidence that the rest was
        // deleted. Issue #93.
        refused = ms.responses.count { it.status != null && it.status !in 200..299 && it.status != 404 },
    )
}
