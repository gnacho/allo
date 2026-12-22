package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The reason a refusal shows is words, or nothing (#236).
 *
 * The screens used to print `ServerException.message`, which is the response
 * body as it arrived. Measured on a device against a server answering 400 to
 * the PUT of an edit:
 *
 * ```
 * con el modulo    Error 400 · {"message":"body: too long for this server"}
 * con un proxy     Error 400 · <!DOCTYPE html>
 *                  <html lang="en">
 *                  <head>
 *                    <meta charset="utf-8">
 *                  ...
 * ```
 *
 * Both under somebody's note, on a card three lines tall. The first has the
 * reason in it; the second has none in it at all, and saying the server gave
 * no reason it could show is the true thing to say about it.
 */
class RefusalReasonTest {
    /** Exactly what the module answered, measured. */
    @Test
    fun `the words inside a JSON body are the reason`() {
        assertEquals(
            "body: too long for this server",
            Refusals.readable("""{"message":"body: too long for this server"}"""),
        )
    }

    /** Exactly what the proxy answered, measured, cut at 300 the way it is stored. */
    @Test
    fun `an HTML error page is not a reason`() {
        val page = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <title>400 Bad Request</title>
            </head>
            <body>
              <h1>400 Bad Request</h1>
              <p>The request could not be understood by the gateway. Your session may have expired.</p>
        """.trimIndent()
        assertNull(
            Refusals.readable(page),
            "the sentence in it is the gateway talking to a browser, and the card has to say so by saying nothing",
        )
    }

    @Test
    fun `an XML fault is not a reason either`() {
        // A DAV server answers errors in XML, and it is valid XML, so this is
        // not about whether it parses.
        assertNull(Refusals.readable("""<?xml version="1.0"?><d:error xmlns:d="DAV:"><d:valid-sync-token/></d:error>"""))
        assertNull(Refusals.readable("<html><body>502 Bad Gateway</body></html>"))
    }

    @Test
    fun `nothing at all is nothing`() {
        assertNull(Refusals.readable(null))
        assertNull(Refusals.readable(""))
        assertNull(Refusals.readable("   \n  "))
    }

    @Test
    fun `plain words are the reason, as they are`() {
        assertEquals("Contact not found", Refusals.readable("Contact not found"))
    }

    @Test
    fun `a body formatted over several lines becomes one line`() {
        // The card is one line and grows no taller: a body that arrived with
        // newlines in it used to push the row apart.
        assertEquals(
            "the body is too long for this server",
            Refusals.readable("the body is too long\n  for   this\tserver\n"),
        )
    }

    @Test
    fun `a long reason is cut at a word`() {
        val said = "x".repeat(60) + " " + "y".repeat(60) + " " + "z".repeat(120)
        val shown = Refusals.readable("""{"message":"$said"}""")!!
        assertEquals(true, shown.endsWith("…"), "and says it was cut: $shown")
        assertEquals(true, shown.length <= 201, "one card's worth, not three hundred characters: ${shown.length}")
        assertEquals(true, shown.startsWith("x".repeat(60)), "beginning first, which is where a reason says what it is")
        assertEquals(false, shown.contains("z"), "a word is not split down the middle")
    }

    @Test
    fun `a code with no sentence in it says nothing`() {
        // `{"status":"error"}` and friends: the card already carries the
        // status, so repeating it in another spelling is noise.
        assertNull(Refusals.readable("""{"status":"error","code":42}"""))
        assertNull(Refusals.readable("""{"message":""}"""))
        assertNull(Refusals.readable("""{"message":"  "}"""))
        assertNull(Refusals.readable("[]"))
        assertNull(Refusals.readable("""{"message":42}"""), "a number is not a sentence")
    }

    @Test
    fun `the other names a server gives the same field`() {
        assertEquals("token expired", Refusals.readable("""{"error_description":"token expired"}"""))
        assertEquals("no such book", Refusals.readable("""{"detail":"no such book"}"""))
        assertEquals("invalid_grant is not it", Refusals.readable("""{"error":"invalid_grant is not it"}"""))
        assertEquals("it is a Sunday", Refusals.readable("""{"reason":"it is a Sunday"}"""))
    }

    @Test
    fun `message wins over the other names`() {
        // A server answering both is answering `error` with a code and
        // `message` with the sentence about it, in that order of use to
        // somebody reading a card.
        assertEquals(
            "the body is too long",
            Refusals.readable("""{"error":"bad_request","message":"the body is too long"}"""),
        )
    }

    @Test
    fun `an OCS envelope carries it two deep`() {
        // What a server without the module answers, or another app on the same
        // host answering for a path that is not there.
        assertEquals(
            "Current user is not logged in",
            Refusals.readable("""{"ocs":{"meta":{"status":"failure","statuscode":401,"message":"Current user is not logged in"}}}"""),
        )
    }

    @Test
    fun `a body cut off mid-sentence still says what is legible`() {
        // The stored body is capped at 300 characters, so a long JSON answer
        // arrives here unparseable through no fault of the server's. Giving up
        // on it would throw away a reason that is sitting in plain sight.
        val shown = Refusals.readable("""{"message":"the server will not take a body this long because""")
        assertEquals(true, shown != null && shown.contains("will not take a body this long"), "got: $shown")
    }

    @Test
    fun `the row reads it the same way every screen does`() {
        // The point of hanging it off the row: two screens showed this line
        // and both of them had their own copy of reading it.
        val row = Item(
            localId = "L1",
            remoteId = "R1",
            kind = Kind.NOTE,
            book = "/prm/u/mine/",
            contact = "uid",
            data = jsonObj("body" to "x"),
            updatedAt = 1L,
            rejectedAt = 2L,
            rejectedStatus = 400,
            rejectedReason = """{"message":"body: too long for this server"}""",
        )
        assertEquals("body: too long for this server", row.refusalReason)
        assertEquals(
            """{"message":"body: too long for this server"}""",
            row.rejectedReason,
            "and the body itself is still kept, so a better reading of it can be applied to rows already stored",
        )
        assertNull(row.copy(rejectedReason = "<html><body>400</body></html>").refusalReason)
    }
}
