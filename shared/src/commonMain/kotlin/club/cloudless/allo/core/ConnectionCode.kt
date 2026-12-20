package club.cloudless.allo.core

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * The connection the web app hands to the phone, as a QR or pasted text:
 * `ocrm1:` followed by base64url JSON with the server origin, the login, an
 * app token and the address books' collection paths.
 *
 * The format is defined by opencloud-contacts (`src/utils/mobile-link.ts`);
 * this is its reader. Anything that is not a complete code of version 1 is
 * refused with a reason the screen can show, rather than half accepted.
 */
data class Connection(
    val server: String,
    val user: String,
    val token: String,
    val books: List<String>,
    /** ISO-8601 instant the token expires, when the server said. */
    val expires: String? = null,
) {
    /** `Basic base64(user:token)`, the header CardDAV and the prm module take. */
    @OptIn(ExperimentalEncodingApi::class)
    fun basicAuth(): String = "Basic " + Base64.encode("$user:$token".encodeToByteArray())

    /** A book is a collection path (`/remote.php/dav/addressbooks/…/`); it is
     *  both the CardDAV collection and the prm module's book key. */
    fun bookUrl(book: String): String = server + book
    val prmBase: String get() = server.trimEnd('/') + "/index.php/apps/prm/api/v1/"
}

sealed interface CodeResult {
    data class Ok(val connection: Connection) : CodeResult
    data class Invalid(val reason: Reason) : CodeResult

    enum class Reason { NOT_A_CODE, UNREADABLE, UNSUPPORTED_VERSION, INCOMPLETE, INSECURE_SERVER }
}

/**
 * What to do with a code that arrives from outside - a link, a scan - given
 * what the app is already doing.
 *
 * Three states, three answers, and the interesting one is the middle: a phone
 * that chose to carry on without an account is the case the link is most
 * useful in, and it used to be the case where nothing happened at all.
 */
enum class CodeAction {
    /** There is no way in yet: the pairing screen is already the whole app. */
    PAIR,

    /** The app is in use without an account: open pairing on top of it. */
    PAIR_FROM_INSIDE,

    /** Already connected. A link must not be able to swap the account. */
    IGNORE,
}

object ConnectionCode {
    const val PREFIX = "ocrm1:"

    /**
     * Where a code should land. [connected] is whether there is an account
     * already; [standalone] whether the person chose to do without one.
     *
     * Refusing a code on a connected phone is deliberate, not an oversight: a
     * link is something anyone can send, and swapping the server and token of
     * a configured app from a link is how an address book ends up somewhere
     * else. Disconnecting first is a decision taken in the app, by hand.
     */
    fun action(code: String?, connected: Boolean, standalone: Boolean): CodeAction = when {
        code.isNullOrBlank() -> CodeAction.IGNORE
        connected -> CodeAction.IGNORE
        standalone -> CodeAction.PAIR_FROM_INSIDE
        else -> CodeAction.PAIR
    }

    @OptIn(ExperimentalEncodingApi::class)
    private val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

    @OptIn(ExperimentalEncodingApi::class)
    fun decode(code: String, allowHttp: Boolean = false): CodeResult {
        val trimmed = code.trim()
        if (!trimmed.startsWith(PREFIX)) return CodeResult.Invalid(CodeResult.Reason.NOT_A_CODE)
        val obj = try {
            Json.parseObject(base64Url.decode(trimmed.removePrefix(PREFIX)).decodeToString())
        } catch (e: IllegalArgumentException) {
            return CodeResult.Invalid(CodeResult.Reason.UNREADABLE)
        }
        if (obj.long("v") != 1L) return CodeResult.Invalid(CodeResult.Reason.UNSUPPORTED_VERSION)
        val server = obj.string("server")?.trimEnd('/')
        val user = obj.string("user")
        val token = obj.string("token")
        // Only collection paths are books. Anything else is either a mistake
        // that would become a request to a URL nobody meant to build, or a
        // string shaped like this phone's own local book, which must never
        // arrive from outside: local rows are the ones disconnecting keeps.
        // Unusable entries are dropped instead of failing the whole code, and a
        // code left with none is reported by `connect` as carrying no address
        // book, which is a truer sentence than "incomplete" for a code that is
        // otherwise complete. A missing `books` field is still incomplete: that
        // is a code built wrong rather than a code pointing at nothing.
        val books = obj.array("books")
            ?.mapNotNull { (it as? JsonValue.Str)?.value }
            ?.filter { LocalBook.isServerCollection(it) }
        if (server.isNullOrBlank() || user.isNullOrBlank() || token.isNullOrBlank() || books == null) {
            return CodeResult.Invalid(CodeResult.Reason.INCOMPLETE)
        }
        val secure = server.startsWith("https://")
        val plain = server.startsWith("http://")
        // The code carries an account-wide credential; sending it in clear text
        // is only allowed when the app was built for a local test server.
        if (!secure && !(plain && allowHttp)) return CodeResult.Invalid(CodeResult.Reason.INSECURE_SERVER)
        return CodeResult.Ok(Connection(server, user, token, books, obj.string("expires")))
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun encode(c: Connection): String {
        val body = jsonObj(
            "v" to 1,
            "server" to c.server,
            "user" to c.user,
            "token" to c.token,
            "books" to c.books,
            "expires" to c.expires,
        )
        return PREFIX + base64Url.encode(Json.write(body).encodeToByteArray())
    }
}
