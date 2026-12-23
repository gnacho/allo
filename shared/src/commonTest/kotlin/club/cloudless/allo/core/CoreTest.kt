package club.cloudless.allo.core

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonTest {
    @Test
    fun roundTripKeepsUnknownFieldsAndEscapes() {
        val text = """{"id":7,"label":"Café \"Ñ\"\n","year":null,"tags":[1,2.5,true],"x":{"y":"é"}}"""
        val obj = Json.parseObject(text)
        assertEquals(7L, obj.long("id"))
        assertEquals("Café \"Ñ\"\n", obj.string("label"))
        assertEquals(obj, Json.parseObject(Json.write(obj)))
    }

    @Test
    fun rejectsBrokenInput() {
        assertFailsWith<JsonException> { Json.parse("{\"a\":}") }
        assertFailsWith<JsonException> { Json.parse("[1,2") }
        assertFailsWith<JsonException> { Json.parse("{} x") }
    }
}

@OptIn(ExperimentalEncodingApi::class)
class ConnectionCodeTest {
    // Exactly what opencloud-contacts' encodeMobileLink produces: base64url of
    // JSON.stringify, without padding.
    private fun webCode(json: String) =
        "ocrm1:" + Base64.UrlSafe.encode(json.encodeToByteArray()).trimEnd('=')

    @Test
    fun readsTheWebAppsCode() {
        val code = webCode("""{"v":1,"server":"https://cloud.example.org/","user":"ana","token":"abc+/=","books":["/carddav/ana/contacts/"],"expires":"2027-03-19T10:00:00Z"}""")
        val ok = assertIs<CodeResult.Ok>(ConnectionCode.decode("  $code\n"))
        assertEquals("https://cloud.example.org", ok.connection.server)
        assertEquals(listOf("/carddav/ana/contacts/"), ok.connection.books)
        assertEquals("Basic " + Base64.encode("ana:abc+/=".encodeToByteArray()), ok.connection.basicAuth())
        assertEquals("https://cloud.example.org/carddav/ana/contacts/", ok.connection.bookUrl("/carddav/ana/contacts/"))
    }

    @Test
    fun roundTrips() {
        val c = Connection("https://x.org", "u", "t", listOf("/a/"), null)
        assertEquals(CodeResult.Ok(c), ConnectionCode.decode(ConnectionCode.encode(c)))
    }

    @Test
    fun refusesWithAReason() {
        fun reason(s: String, http: Boolean = false) = (ConnectionCode.decode(s, http) as CodeResult.Invalid).reason
        assertEquals(CodeResult.Reason.NOT_A_CODE, reason("hello"))
        assertEquals(CodeResult.Reason.UNREADABLE, reason("ocrm1:%%%"))
        assertEquals(CodeResult.Reason.UNSUPPORTED_VERSION, reason(webCode("""{"v":2,"server":"https://a","user":"u","token":"t","books":[]}""")))
        assertEquals(CodeResult.Reason.INCOMPLETE, reason(webCode("""{"v":1,"server":"https://a","user":"u","books":[]}""")))
        val http = webCode("""{"v":1,"server":"http://192.0.2.5:9200","user":"u","token":"t","books":[]}""")
        assertEquals(CodeResult.Reason.INSECURE_SERVER, reason(http))
        assertIs<CodeResult.Ok>(ConnectionCode.decode(http, allowHttp = true))
    }

    @Test
    fun keepsOnlyCollectionPathsAsBooks() {
        // A book is resolved against the server origin and is the key every
        // table is stored under, so anything that is not a collection path is
        // dropped: a relative name would become a URL nobody meant to build,
        // and a `local:` string would land on the rows that belong to the phone
        // and survive disconnecting. Neither can arrive from outside.
        val code = webCode(
            """{"v":1,"server":"https://a","user":"u","token":"t","books":["/carddav/u/c/","contacts","local:default/","https://evil.example/x/"]}""",
        )
        val ok = assertIs<CodeResult.Ok>(ConnectionCode.decode(code))
        assertEquals(listOf("/carddav/u/c/"), ok.connection.books)
    }
}

class RemindersTest {
    private fun d(y: Int, m: Int, day: Int) = CivilDate(y, m, day)

    @Test
    fun civilDateEpochRoundTrip() {
        assertEquals(0L, d(1970, 1, 1).toEpochDay())
        assertEquals(d(2024, 2, 29), CivilDate.ofEpochDay(d(2024, 2, 29).toEpochDay()))
        assertEquals(d(1899, 12, 31), d(1900, 1, 1).plusDays(-1))
        var day = d(1999, 12, 25)
        repeat(1000) { day = day.plusDays(1).also { n -> assertEquals(day.toEpochDay() + 1, n.toEpochDay()) } }
    }

    @Test
    fun todayIsTheDayWhereThePhoneIs() {
        // 2026-12-20 22:30 UTC. In Spain that is already half past eleven at
        // night on the 20th in winter, and half past midnight on the 21st in
        // summer; in Mexico City it is still half past four on the 20th.
        val instant = CivilDate(2026, 12, 20).toEpochDay() * 86_400L + 22 * 3600 + 1800
        assertEquals(d(2026, 12, 20), CivilDate.ofEpochSecond(instant, 3600))
        assertEquals(d(2026, 12, 21), CivilDate.ofEpochSecond(instant, 2 * 3600))
        assertEquals(d(2026, 12, 20), CivilDate.ofEpochSecond(instant, -6 * 3600))

        // Half past midnight in Madrid on the 21st, which UTC still calls the
        // 20th: the hours this was getting wrong, and the ones somebody writes
        // a journal entry in.
        val lateNight = CivilDate(2026, 12, 20).toEpochDay() * 86_400L + 23 * 3600 + 1800
        assertEquals(d(2026, 12, 20), CivilDate.ofEpochSecond(lateNight))
        assertEquals(d(2026, 12, 21), CivilDate.ofEpochSecond(lateNight, 3600))

        // Seven in the evening in Bogota on the 20th, which UTC calls the 21st.
        val evening = CivilDate(2026, 12, 21).toEpochDay() * 86_400L + 3600
        assertEquals(d(2026, 12, 21), CivilDate.ofEpochSecond(evening))
        assertEquals(d(2026, 12, 20), CivilDate.ofEpochSecond(evening, -5 * 3600))

        // A stored timestamp is midnight UTC of its day, so the zone must not
        // touch it: that is what Zone.UTC is for and why the offset is a
        // parameter rather than something ofEpochSecond always applies.
        val stored = CivilDate(2026, 5, 17).toEpochDay() * 86_400L
        assertEquals(d(2026, 5, 17), CivilDate.ofEpochSecond(stored, Zone.UTC.offsetSeconds(stored)))
    }

    @Test
    fun aTypedDayWithNoYearTakesTheYearFromThePhonesDay() {
        // Half past midnight on the 1st of January in Madrid, which UTC still
        // calls the 31st of December. Typing `25/12` means next Christmas, and
        // taking the year from the UTC day made it last Christmas - a task due
        // eleven months ago, accepted without complaint because a due date in
        // the past is a legitimate thing to type.
        val instant = CivilDate(2026, 12, 31).toEpochDay() * 86_400L + 23 * 3600 + 1800
        val here = CivilDate.ofEpochSecond(instant, 3600)
        val inUtc = CivilDate.ofEpochSecond(instant)
        assertEquals(d(2027, 1, 1), here)
        assertEquals(d(2026, 12, 31), inUtc)

        assertEquals(d(2027, 12, 25), CivilDate.ofEpochSecond(Tasks.dueAt(null, 12, 25, here)))
        assertEquals(d(2026, 12, 25), CivilDate.ofEpochSecond(Tasks.dueAt(null, 12, 25, inUtc)))

        // A typed year is always kept, and the stored value is midnight UTC of
        // the civil day, which is how the form reads it back.
        assertEquals(d(1980, 5, 17), CivilDate.ofEpochSecond(Tasks.dueAt(1980, 5, 17, here)))
        assertEquals(0L, Tasks.dueAt(1970, 1, 1, here))
        assertEquals(d(2027, 1, 1).toEpochDay() * 86_400L, Tasks.dueAt(null, 1, 1, here))
    }

    @Test
    fun aReminderIsCountedFromTheDayWhereThePhoneIs() {
        // The same instant, two phones: 2026-12-20 23:30 UTC. A yearly
        // reminder for the 21st of December is "today" for the phone in
        // Madrid, where it is already the 21st, and still tomorrow in UTC.
        val instant = CivilDate(2026, 12, 20).toEpochDay() * 86_400L + 23 * 3600 + 1800
        val madrid = CivilDate.ofEpochSecond(instant, 3600)
        val utc = CivilDate.ofEpochSecond(instant)
        assertEquals(
            d(2026, 12, 21),
            Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, 1980, 12, 21, madrid),
        )
        assertEquals(
            d(2026, 12, 21),
            Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, 1980, 12, 21, utc),
        )
        // And the day after it: for Madrid the 21st is over, for UTC it is not.
        val nextDay = CivilDate.ofEpochSecond(instant + 86_400L, 3600)
        assertEquals(
            d(2027, 12, 21),
            Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, 1980, 12, 21, nextDay),
        )
    }

    // Same rules as ocapps internal/prm/store/recur.go.
    @Test
    fun yearlyDueTodayStaysToday() {
        assertEquals(d(2026, 5, 17), Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, 1980, 5, 17, d(2026, 5, 17)))
        assertEquals(d(2027, 5, 17), Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, 1980, 5, 17, d(2026, 5, 18)))
    }

    @Test
    fun leapDayClampsInCommonYears() {
        assertEquals(d(2027, 2, 28), Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, 2024, 2, 29, d(2026, 3, 1)))
        assertEquals(d(2028, 2, 29), Reminders.nextOccurrence(Reminders.Frequency.YEARLY, 1, 2024, 2, 29, d(2027, 3, 1)))
    }

    @Test
    fun monthlyOn31st() {
        assertEquals(d(2026, 4, 30), Reminders.nextOccurrence(Reminders.Frequency.MONTHLY, 1, 2026, 1, 31, d(2026, 4, 2)))
        assertEquals(d(2026, 4, 30), Reminders.nextOccurrence(Reminders.Frequency.MONTHLY, 3, 2026, 1, 31, d(2026, 4, 2)))
        assertEquals(d(2026, 7, 31), Reminders.nextOccurrence(Reminders.Frequency.MONTHLY, 3, 2026, 1, 31, d(2026, 5, 1)))
    }

    @Test
    fun weeklyAndDailyAndOnce() {
        assertEquals(d(2026, 12, 21), Reminders.nextOccurrence(Reminders.Frequency.WEEKLY, 2, 2026, 12, 7, d(2026, 12, 19)))
        assertEquals(d(2026, 12, 19), Reminders.nextOccurrence(Reminders.Frequency.DAILY, 1, 1980, 1, 1, d(2026, 12, 19)))
        assertNull(Reminders.nextOccurrence(Reminders.Frequency.ONCE, 1, 2026, 1, 1, d(2026, 12, 19)))
        assertFailsWith<IllegalArgumentException> { Reminders.nextOccurrence(Reminders.Frequency.ONCE, 1, null, 1, 1, d(2026, 1, 1)) }
    }

    @Test
    fun dismissMovesPastToday() {
        val r = jsonObj("frequency" to "yearly", "recur_every" to 1, "year" to null, "month" to 12, "day" to 19)
        assertEquals(d(2027, 12, 19), Reminders.nextAfterDismiss(r, d(2026, 12, 19)))
        assertNull(Reminders.nextAfterDismiss(r.with("frequency", "once").with("year", 2026), d(2026, 12, 19)))
    }

    @Test
    fun bucketsMatchTheWebApp() {
        val today = d(2026, 12, 19)
        assertEquals(Reminders.Bucket.OVERDUE, Reminders.bucket(d(2026, 12, 18), today))
        assertEquals(Reminders.Bucket.THIS_WEEK, Reminders.bucket(today, today))
        assertEquals(Reminders.Bucket.THIS_WEEK, Reminders.bucket(d(2026, 12, 26), today))
        assertEquals(Reminders.Bucket.THIS_MONTH, Reminders.bucket(d(2027, 1, 19), today))
        assertEquals(Reminders.Bucket.LATER, Reminders.bucket(d(2027, 1, 20), today))
        assertEquals(Reminders.Bucket.DONE, Reminders.bucket(null, today))
    }
}

class VCardTest {
    private val sample = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:urn:uuid:42\r\nFN:Ana Pérez\\, PhD\r\nN:Pérez;Ana;;;\r\n" +
        "item1.TEL;TYPE=CELL,PREF:+34 600 000 000\r\nEMAIL;TYPE=\"work\":ana@example.org\r\nBDAY:--0517\r\n" +
        "X-CUSTOM;X-PARAM=\"a:b\":keep me\r\nNOTE:line one\\nline two that is long enough to be folded when it is written back out again\r\nEND:VCARD\r\n"

    @Test
    fun readsTheUsualFields() {
        val c = VCard.parse(sample)
        assertEquals("42", c.uid)
        assertEquals("Ana Pérez, PhD", c.formattedName)
        assertEquals(listOf("+34 600 000 000"), c.phones)
        assertEquals(listOf("cell", "pref"), c.first("TEL")!!.types)
        assertEquals("item1", c.first("TEL")!!.group)
        assertEquals(Triple(null, 5, 17), c.birthday)
        assertEquals("keep me", c.first("X-CUSTOM")!!.value)
        assertTrue(c.note!!.contains("\n"))
    }

    @Test
    fun editKeepsEverythingElseAndFoldsLongLines() {
        val c = VCard.parse(sample).set("EMAIL", "new@example.org")
        val out = c.write()
        assertTrue(out.lines().all { it.encodeToByteArray().size <= 76 }, out)
        val again = VCard.parse(out)
        assertEquals(listOf("new@example.org"), again.emails)
        assertEquals("keep me", again.first("X-CUSTOM")!!.value)
        assertEquals(VCard.parse(sample).note, again.note)
        // EMAIL stayed in its place, after TEL.
        assertEquals(listOf("VERSION", "UID", "FN", "N", "TEL", "EMAIL"), again.properties.take(6).map { it.name })
    }

    @Test
    fun createAndDates() {
        val c = VCard.parse(VCard.create("u1", "José Luis García").write())
        assertEquals("José Luis García", c.formattedName)
        assertEquals(listOf("García", "José Luis", "", "", ""), VCard.splitStructured(c.first("N")!!.value))
        assertEquals(Triple(1980, 5, 17), VCard.parseDate("19800517"))
        assertEquals(Triple(1980, 5, 17), VCard.parseDate("1980-05-17T00:00:00Z"))
        assertNull(VCard.parseDate("--0230"))
    }

    /**
     * The case from issue #47: a contact created here and then renamed went out
     * with FN saying one name and N still saying the old one, which the web
     * client of the same address book shows as the first and last name fields
     * and writes back out as fact.
     */
    @Test
    fun renamingKeepsTheStructuredNameInStep() {
        val c = VCard.parse(VCard.create("u1", "Mary Somerville").write()).rename("Mary Fairfax")
        assertEquals("Mary Fairfax", c.formattedName)
        assertEquals(listOf("Fairfax", "Mary", "", "", ""), VCard.splitStructured(c.first("N")!!.value))
        // One N, where it was, and nothing else disturbed.
        assertEquals(1, c.all("N").size)
        assertEquals(listOf("VERSION", "UID", "FN", "N"), c.properties.map { it.name })
    }

    @Test
    fun renamingKeepsThePartsAOneLineFieldCannotSay() {
        val card = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:u2\r\nFN:Dr. John Q. Public Jr.\r\nN:Public;John;Q.;Dr.;Jr.\r\n" +
            "EMAIL:j@example.org\r\nEND:VCARD\r\n"
        val c = VCard.parse(VCard.parse(card).rename("John Smith").write())
        assertEquals("John Smith", c.formattedName)
        assertEquals(listOf("Smith", "John", "Q.", "Dr.", "Jr."), VCard.splitStructured(c.first("N")!!.value))
        assertEquals(listOf("j@example.org"), c.emails)
    }

    @Test
    fun renamingLeavesACardThatAlreadySaysThisName() {
        // The split would turn a right answer into a wrong one: everything up to
        // the last space is the given name, so "van Gogh" would lose its "van".
        val card = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:u3\r\nFN:V. van Gogh\r\nN:van Gogh;Vincent;;;\r\nEND:VCARD\r\n"
        val c = VCard.parse(card).rename("Vincent van Gogh")
        assertEquals("Vincent van Gogh", c.formattedName)
        assertEquals(listOf("van Gogh", "Vincent", "", "", ""), VCard.splitStructured(c.first("N")!!.value))
    }

    @Test
    fun renamingInventsNoStructuredNameForACardWithout() {
        val c = VCard.parse("BEGIN:VCARD\r\nVERSION:3.0\r\nUID:u4\r\nFN:Prince\r\nEND:VCARD\r\n").rename("Prince Rogers")
        assertEquals("Prince Rogers", c.formattedName)
        assertNull(c.first("N"))
    }
}

class DavXmlTest {
    @Test
    fun readsASyncCollectionAnswer() {
        val xml = """<?xml version="1.0"?>
<multistatus xmlns="DAV:" xmlns:CR="urn:ietf:params:xml:ns:carddav">
 <response><href>/carddav/ana/c/a.vcf</href><propstat><prop><getetag>"e1"</getetag></prop><status>HTTP/1.1 200 OK</status></propstat></response>
 <response><href>https://cloud.example.org/carddav/ana/c/b%20x.vcf</href><propstat><prop><getetag>"e2"</getetag></prop><status>HTTP/1.1 200 OK</status></propstat></response>
 <response><href>/carddav/ana/c/gone.vcf</href><status>HTTP/1.1 404 Not Found</status></response>
 <response><href>/carddav/ana/c/</href><propstat><prop><getetag/></prop><status>HTTP/1.1 200 OK</status></propstat></response>
 <sync-token>http://radicale.org/ns/sync/abc&amp;1</sync-token>
</multistatus>"""
        val sync = DavXml.toSync(DavXml.parse(xml))
        assertEquals(listOf(DavRef("/carddav/ana/c/a.vcf", "\"e1\""), DavRef("/carddav/ana/c/b%20x.vcf", "\"e2\"")), sync.changed)
        assertEquals(listOf("/carddav/ana/c/gone.vcf"), sync.removed)
        assertEquals("http://radicale.org/ns/sync/abc&1", sync.token)
    }

    @Test
    fun readsAMultigetWithEscapedAndCdataCards() {
        val xml = """<d:multistatus xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
<d:response><d:href>/b/a.vcf</d:href><d:propstat><d:prop><d:getetag>"1"</d:getetag><card:address-data>BEGIN:VCARD&#13;
FN:Ana &amp; Bea&#13;
END:VCARD</card:address-data></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
<d:propstat><d:prop><card:x-missing/></d:prop><d:status>HTTP/1.1 404 Not Found</d:status></d:propstat></d:response>
<d:response><d:href>/b/c.vcf</d:href><d:propstat><d:prop><d:getetag>"2"</d:getetag><card:address-data><![CDATA[BEGIN:VCARD
FN:Carla <c>
END:VCARD]]></card:address-data></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
</d:multistatus>"""
        val r = DavXml.parse(xml).responses
        assertEquals(2, r.size)
        assertEquals("\"1\"", r[0].etag)
        assertEquals("Ana & Bea", VCard.parse(r[0].addressData!!).formattedName)
        assertEquals("Carla <c>", VCard.parse(r[1].addressData!!).formattedName)
        assertTrue(DavXml.multigetBody(listOf("/b/a&b.vcf")).contains("<d:href>/b/a&amp;b.vcf</d:href>"))
    }
}

class ImportTest {
    private fun card(vararg lines: String) =
        VCard.parse(("BEGIN:VCARD\r\nVERSION:3.0\r\n" + lines.joinToString("\r\n") + "\r\nEND:VCARD\r\n"))

    private fun person(
        name: String = "Ada Lovelace",
        phones: List<Import.Entry> = emptyList(),
        emails: List<Import.Entry> = emptyList(),
        birthday: Triple<Int?, Int, Int>? = null,
        organization: String? = null,
        note: String? = null,
        addresses: List<Import.Address> = emptyList(),
        websites: List<Import.Entry> = emptyList(),
        nickname: String? = null,
    ) = Import.Person("1", name, phones, emails, birthday, organization, note, addresses, websites, nickname)

    private fun home(street: String, city: String = "", postcode: String = "", country: String = "") =
        Import.Address(listOf("", "", street, city, "", postcode, country), "home")

    @Test
    fun theSameNumberWrittenTwoWaysIsOneNumber() {
        assertTrue(Import.sameNumber("+34 600 123 456", "600123456"))
        assertTrue(Import.sameNumber("0034600123456", "600 12 34 56"))
        assertTrue(Import.sameNumber("600-123-456", "+34600123456"))
        assertFalse(Import.sameNumber("600123456", "700123456"))
        // Short numbers are compared whole: 112 ending 900112 is a coincidence.
        assertFalse(Import.sameNumber("112", "900112"))
        assertTrue(Import.sameNumber("112", "112"))
        assertFalse(Import.sameNumber("", "600123456"))
    }

    @Test
    fun somebodyIsMatchedByNumberOrAddressAndNeverByName() {
        val known = listOf(Import.Known("uid-ada", card("FN:Ada Lovelace", "TEL:+34600123456")))

        val byPhone = Import.plan(person(name = "Ada L.", phones = listOf(Import.Entry("600 123 456", "cell"))), known)
        assertEquals("uid-ada", byPhone.match)

        val byEmail = Import.plan(
            person(name = "Whoever", emails = listOf(Import.Entry("ADA@example.org"))),
            listOf(Import.Known("uid-ada", card("FN:Ada", "EMAIL:ada@example.org"))),
        )
        assertEquals("uid-ada", byEmail.match)

        // The one that must not match: same name, nothing in common. A father
        // and a son share a name; merging them is the mistake with no undo.
        val sameName = Import.plan(person(name = "Ada Lovelace", phones = listOf(Import.Entry("700999888"))), known)
        assertNull(sameName.match)
        assertTrue(sameName.isNew)
    }

    @Test
    fun anExistingCardIsOnlyOfferedWhatItLacks() {
        val known = listOf(
            Import.Known(
                "uid-ada",
                card("FN:Ada Lovelace", "TEL;TYPE=CELL:+34600123456", "BDAY:1815-12-10", "NOTE:Written here on purpose"),
            ),
        )
        val plan = Import.plan(
            person(
                phones = listOf(Import.Entry("600123456", "cell"), Import.Entry("911223344", "work")),
                emails = listOf(Import.Entry("ada@example.org")),
                birthday = Triple(1900, 1, 1),
                organization = "Analytical Engines",
                note = "Whatever the phone says",
            ),
            known,
        )
        assertEquals("uid-ada", plan.match)
        // The number it already has is not offered again; the new one is.
        assertEquals(listOf("911223344"), plan.phones.map { it.value })
        assertEquals(listOf("ada@example.org"), plan.emails.map { it.value })
        // Filled fields are left alone, whatever the phone holds.
        assertNull(plan.birthday)
        assertNull(plan.note)
        assertEquals("Analytical Engines", plan.organization)
        assertEquals(3, plan.additions)
        assertFalse(plan.isNoop)
    }

    @Test
    fun whatThePhoneKnowsIncludesTheStreetTheWebsiteAndTheNickname() {
        // The bug this came from: the screen said "already has everything the
        // phone knows" under somebody whose street, site and nickname were
        // sitting in the phone unread (#202).
        val known = listOf(Import.Known("uid-byron", card("FN:Lord Byron", "TEL:+34600777888")))
        val plan = Import.plan(
            person(
                phones = listOf(Import.Entry("600777888")),
                addresses = listOf(home("Plaza del Torico 7", "Teruel")),
                websites = listOf(Import.Entry("https://byron.example")),
                nickname = "El Poeta",
            ),
            known,
        )
        assertEquals("uid-byron", plan.match)
        assertEquals(3, plan.additions)
        assertFalse(plan.isNoop)
    }

    @Test
    fun anAddressIsWrittenInTheFieldsEveryOtherClientReads() {
        val c = card("FN:Lord Byron")
        val plan = Import.plan(person(name = "Lord Byron", addresses = listOf(home("Plaza del Torico 7", "Teruel", "44001", "Spain"))), listOf(Import.Known("uid-byron", c)))
        // Matched on the name alone, which is allowed here: the card holds no
        // number and no address to contradict it.
        assertEquals("uid-byron", plan.match)
        val out = Import.apply(c, plan).write()
        // Not the one line the phone also offers: a street in the locality
        // field is a card that reads right here and wrong everywhere else.
        assertTrue(out.contains("ADR;TYPE=HOME:;;Plaza del Torico 7;Teruel;;44001;Spain"), out)
        assertEquals(listOf("Plaza del Torico 7, Teruel, 44001, Spain"), VCard.parse(out).addresses)
    }

    @Test
    fun theSameAddressWrittenTwoWaysIsNotOfferedAgain() {
        // The phone has one line, the card has fields, and it is the same door.
        val known = listOf(Import.Known("uid-byron", card("FN:Lord Byron", "TEL:600777888", "ADR;TYPE=HOME:;;Plaza del Torico 7;Teruel;;44001;Spain")))
        val plan = Import.plan(
            person(phones = listOf(Import.Entry("600777888")), addresses = listOf(Import.Address(listOf("", "", "Plaza del Torico, 7 - Teruel", "", "", "", "")))),
            known,
        )
        assertTrue(plan.addresses.isEmpty())
        assertTrue(plan.isNoop)
    }

    @Test
    fun aSecondAddressDoesNotReplaceTheFirst() {
        // `setStructured` would: somebody has a home and a work address, and an
        // import of the second must not drop where they live.
        val c = card("FN:Lord Byron", "TEL:600777888", "ADR;TYPE=HOME:;;Plaza del Torico 7;Teruel;;;")
        val plan = Import.plan(
            person(phones = listOf(Import.Entry("600777888")), addresses = listOf(Import.Address(listOf("", "", "Calle del Trabajo 1", "Madrid", "", "", ""), "work"))),
            listOf(Import.Known("uid-byron", c)),
        )
        val out = Import.apply(c, plan).write()
        assertEquals(2, VCard.parse(out).addresses.size, out)
        assertTrue(out.contains("ADR;TYPE=HOME:;;Plaza del Torico 7;Teruel;;;"), out)
        assertTrue(out.contains("ADR;TYPE=WORK:;;Calle del Trabajo 1;Madrid;;;"), out)
    }

    @Test
    fun aSiteIsTheSameSiteWithoutItsSchemeOrItsTrailingSlash() {
        assertTrue(Import.sameWebsite("https://byron.example", "byron.example/"))
        assertTrue(Import.sameWebsite("http://Byron.Example/", "https://byron.example"))
        assertFalse(Import.sameWebsite("https://byron.example", "https://byron.example/poems"))
        assertFalse(Import.sameWebsite("", ""))
    }

    @Test
    fun aNicknameTheCardAlreadyHasIsLeftAlone() {
        // The card is the copy somebody has been looking at, and may have
        // corrected by hand.
        val c = card("FN:Lord Byron", "TEL:600777888", "NICKNAME:The Poet")
        val plan = Import.plan(person(phones = listOf(Import.Entry("600777888")), nickname = "El Poeta"), listOf(Import.Known("uid-byron", c)))
        assertNull(plan.nickname)
        assertTrue(plan.isNoop)
        assertEquals("The Poet", VCard.parse(Import.apply(c, plan).write()).nickname)
    }

    @Test
    fun somebodyAlreadyHereWithNothingToAddIsANoop() {
        val known = listOf(Import.Known("uid-ada", card("FN:Ada", "TEL:600123456", "EMAIL:ada@example.org")))
        val plan = Import.plan(
            person(phones = listOf(Import.Entry("+34 600 123 456")), emails = listOf(Import.Entry("Ada@Example.org"))),
            known,
        )
        assertTrue(plan.isNoop)
        assertEquals(0, plan.additions)
    }

    @Test
    fun applyAddsToACardWithoutDisturbingIt() {
        val c = card("FN:Ada Lovelace", "TEL;TYPE=CELL:600123456", "NOTE:Keep me")
        val plan = Import.plan(
            person(
                phones = listOf(Import.Entry("+34 600 123 456", "cell"), Import.Entry("911223344", "work")),
                birthday = Triple(null, 12, 10),
                note = "Replace me",
            ),
            listOf(Import.Known("uid-ada", c)),
        )
        assertEquals("uid-ada", plan.match)
        val out = Import.apply(c, plan).write()
        assertTrue(out.contains("TEL;TYPE=WORK:911223344"), out)
        assertTrue(out.contains("TEL;TYPE=CELL:600123456"), out)
        assertTrue(out.contains("BDAY:--12-10"), out)
        assertTrue(out.contains("NOTE:Keep me"), out)
        assertFalse(out.contains("Replace me"), out)
        // One BDAY, not two: no client reads a card with the day said twice.
        assertEquals(1, VCard.parse(out).all("BDAY").size)
    }

    @Test
    fun aCardWithNothingButANameIsProposedRatherThanDuplicated() {
        // Measured on the emulator before this existed: a card typed into the
        // app when it could not yet write phone numbers has nothing to match
        // on, so an import made a second Mary Greig.
        val known = listOf(Import.Known("uid-mary", card("FN:Mary Greig", "N:Greig;Mary;;;")))
        val plan = Import.plan(person(name = "Mary Greig", phones = listOf(Import.Entry("611222333", "cell"))), known)
        assertEquals("uid-mary", plan.match)
        assertTrue(plan.uncertain)
        assertFalse(plan.isNew)
        assertEquals(listOf("611222333"), plan.phones.map { it.value })
    }

    @Test
    fun aNameGuessIsOnlyMadeWhereThereIsNothingToContradictIt() {
        // A card that holds a number is not guessed at by name: the number is
        // evidence, and it says this is somebody else.
        val hasPhone = listOf(Import.Known("uid-ada", card("FN:Ada Lovelace", "TEL:700999888")))
        val other = Import.plan(person(name = "Ada Lovelace", phones = listOf(Import.Entry("600123456"))), hasPhone)
        assertNull(other.match)

        // Two empty cards with the same name: the ambiguity is not resolved
        // quietly, so the person comes through as new.
        val twice = listOf(
            Import.Known("uid-1", card("FN:Mary Greig")),
            Import.Known("uid-2", card("FN:Mary Greig")),
        )
        assertNull(Import.plan(person(name = "Mary Greig", phones = listOf(Import.Entry("611222333"))), twice).match)

        // A different name is still a different person.
        val empty = listOf(Import.Known("uid-mary", card("FN:Mary Greig")))
        assertNull(Import.plan(person(name = "Mary Somerville", phones = listOf(Import.Entry("611222333"))), empty).match)
    }

    @Test
    fun applyRefusesToOverwriteEvenWhenToldTo() {
        // A plan built against another card, or reused after an edit, must not
        // be able to blank what somebody typed. Found by a test of mine that
        // passed the wrong card and quietly replaced a note.
        val c = card("FN:Ada", "TEL:600123456", "BDAY:1815-12-10", "ORG:Here first", "NOTE:Keep me")
        val wrong = Import.Plan(
            person(phones = listOf(Import.Entry("600 123 456"))),
            match = null,
            phones = listOf(Import.Entry("600123456")),
            birthday = Triple(1900, 1, 1),
            organization = "Should not win",
            note = "Should not win",
        )
        val back = VCard.parse(Import.apply(c, wrong).write())
        assertEquals(Triple(1815, 12, 10), back.birthday)
        assertEquals("Here first", back.organization)
        assertEquals("Keep me", back.note)
        // And the number it already had is not written a second time.
        assertEquals(listOf("600123456"), back.phones)
    }

    @Test
    fun aNewCardCarriesEverythingThePhoneHad() {
        val out = Import.card(
            "uid-new",
            person(
                name = "Mary Somerville",
                phones = listOf(Import.Entry("600111222", "cell"), Import.Entry("911000111", "home")),
                emails = listOf(Import.Entry("mary@example.org", "work")),
                birthday = Triple(1780, 12, 26),
                organization = "Royal Astronomical Society",
                note = "Translated Laplace",
                addresses = listOf(home("Burntisland 1", "Fife", "KY3", "Scotland")),
                websites = listOf(Import.Entry("https://mary.example.org")),
                nickname = "The Queen of Science",
            ),
        ).write()
        val back = VCard.parse(out)
        assertEquals("Mary Somerville", back.formattedName)
        assertEquals(listOf("600111222", "911000111"), back.phones)
        assertEquals(listOf("mary@example.org"), back.emails)
        assertEquals(Triple(1780, 12, 26), back.birthday)
        assertEquals("Royal Astronomical Society", back.organization)
        assertEquals("Translated Laplace", back.note)
        // The three this test was named after and did not check (#214): they
        // took their defaults because the plan was built positionally, so
        // somebody new arrived without them.
        assertEquals(listOf("Burntisland 1, Fife, KY3, Scotland"), back.addresses)
        assertEquals(listOf("https://mary.example.org"), back.websites)
        assertEquals("The Queen of Science", back.nickname)
        // The structured name too, or the web app would show the card as half
        // named - the same defect fixed for renames.
        assertEquals("Somerville;Mary;;;", back.first("N")?.value)
    }

    @Test
    fun importingSomebodyLeavesNothingLeftToImport() {
        // How the hole showed itself on screen: the person was copied, and the
        // importer put her straight back under "Already here, missing
        // something", offering the three fields the import had just dropped.
        // Importing twice was how you got a complete card (#214).
        val her = person(
            phones = listOf(Import.Entry("600111222", "cell")),
            addresses = listOf(home("Calle Mayor 1", "Madrid")),
            websites = listOf(Import.Entry("https://ada.example.com")),
            nickname = "La Condesa",
        )
        val made = Import.card("uid-1", her)
        val again = Import.plan(her, listOf(Import.Known("uid-1", made)))
        assertEquals("uid-1", again.match, "she is recognised as herself")
        assertEquals(0, again.additions, "and there is nothing left to add: ${again.addresses.map { it.readable }}")
        assertTrue(again.isNoop)
    }

    @Test
    fun aPersonWithNoNameIsCalledSomethingRatherThanNothing() {
        val out = Import.card("uid-x", person(name = "  ", phones = listOf(Import.Entry("600123456"))))
        assertEquals("600123456", out.formattedName)
    }

    @Test
    fun aCardNamedAfterItsOwnNumberIsOfferedTheNameThePhoneLearnt() {
        // Measured on a device: a contact saved with a number and no name,
        // imported, and then given the name `Olga Tardia` in the phone's own
        // address book. The row came back under "Already here, nothing to
        // add", saying the card already had everything the phone knows, while
        // Contacts went on calling her `+34600999888` (#292).
        val made = Import.card("uid-x", person(name = "", phones = listOf(Import.Entry("+34600999888"))))
        assertEquals("+34600999888", made.formattedName, "the placeholder this is about")

        val named = person(name = "Olga Tardia", phones = listOf(Import.Entry("+34600999888")))
        val plan = Import.plan(named, listOf(Import.Known("uid-x", made)))
        assertEquals("uid-x", plan.match, "her own number recognises her")
        assertEquals("Olga Tardia", plan.name, "and the name is what is missing")
        assertEquals(1, plan.additions)
        assertFalse(plan.isNoop, "which is the sentence that was false")

        val after = VCard.parse(Import.apply(made, plan).write())
        assertEquals("Olga Tardia", after.formattedName)
        assertEquals("Tardia;Olga;;;", after.first("N")?.value, "N follows FN rather than keeping the number (#47)")
        assertTrue(Import.plan(named, listOf(Import.Known("uid-x", after))).isNoop, "and then there is nothing left")
    }

    @Test
    fun aNameSomebodyWroteHereIsNotTakenFromThem() {
        // The narrow case is the placeholder this app wrote itself. A name
        // typed into the app is theirs, and the phone spelling it otherwise -
        // or holding the same person under a nickname, a maiden name, two
        // words instead of three - is not a reason to take it.
        val c = card("FN:Olga", "TEL:+34600999888")
        val plan = Import.plan(
            person(name = "Olga Tardia", phones = listOf(Import.Entry("+34600999888"))),
            listOf(Import.Known("uid-x", c)),
        )
        assertEquals("uid-x", plan.match)
        assertNull(plan.name, "nothing here was named by the importer")
        assertTrue(plan.isNoop)
        assertEquals("Olga", VCard.parse(Import.apply(c, plan).write()).formattedName)
    }

    @Test
    fun aCardNamedAfterItsOwnEmailIsTheSameCase() {
        val made = Import.card("uid-y", person(name = "", emails = listOf(Import.Entry("ada@example.org"))))
        assertEquals("ada@example.org", made.formattedName)
        val plan = Import.plan(
            person(name = "Ada Lovelace", emails = listOf(Import.Entry("ADA@example.org"))),
            listOf(Import.Known("uid-y", made)),
        )
        assertEquals("Ada Lovelace", plan.name, "the same address, written as somebody shouts it")
        assertEquals("Ada Lovelace", VCard.parse(Import.apply(made, plan).write()).formattedName)
    }
}

class OrphansTest {
    private var n = 0
    private fun item(contact: String?) = Item("L${++n}", "$n", Kind.REMINDER, "/b/", contact, jsonObj("label" to "x"), 0)

    @Test
    fun aRowWhoseContactIsGoneBelongsToNobody() {
        val mine = item("uid-ada")
        val orphan = item("uid-deleted")
        val bookwide = item(null)
        val alive = setOf("uid-ada")

        assertTrue(Orphans.isOrphan(orphan, alive, alive))
        assertFalse(Orphans.isOrphan(mine, alive, alive))
        // No contact at all is not an orphan: a task can be about the day.
        assertFalse(Orphans.isOrphan(bookwide, alive, alive))

        val all = listOf(mine, orphan, bookwide)
        assertEquals(listOf(mine, bookwide), Orphans.owned(all, alive, alive))
        assertEquals(listOf(orphan), Orphans.of(all, alive, alive))
    }

    @Test
    fun theTwoHalvesNeverOverlapOrLoseARow() {
        val alive = setOf("a", "b")
        val all = listOf(item("a"), item("gone"), item(null), item("b"), item(""), item("also-gone"))
        val owned = Orphans.owned(all, alive, alive)
        val orphans = Orphans.of(all, alive, alive)
        assertEquals(all.size, owned.size + orphans.size)
        assertTrue(owned.none { it in orphans })
    }

    /** A relationship filed under [owner] pointing at [other] (#146). */
    private fun rel(owner: String, other: String?, name: String? = null) = Item(
        "L${++n}", "$n", Kind.RELATIONSHIP, "/b/", owner,
        jsonObj(
            *buildList<Pair<String, Any?>> {
                add("type" to "father")
                if (other != null) add("other" to other)
                if (name != null) add("other_name" to name)
            }.toTypedArray(),
        ),
        0,
    )

    @Test
    fun aRelationshipIsLeftOverWhenEitherEndGoes() {
        val alive = setOf("uid-byron")
        // Her card is gone; the row is still filed under him.
        val gone = rel("uid-byron", "uid-ada")
        assertTrue(Orphans.isOrphan(gone, alive, alive), "the end it points at counts too")

        val both = rel("uid-byron", "uid-cole")
        assertFalse(
            Orphans.isOrphan(both, setOf("uid-byron", "uid-cole"), setOf("uid-byron", "uid-cole")),
            "two people who are both here",
        )
    }

    @Test
    fun theFarEndIsJudgedAcrossBooksEvenWhenTheQuestionIsAboutOne() {
        // #133's shape: him in the account, her in the phone's own book, the
        // row filed under him. Asked about his book alone she is not in it,
        // and calling that an orphan would offer to delete a relationship
        // whose two people are both right here.
        val crossed = rel("uid-byron", "uid-bea")
        assertFalse(
            Orphans.isOrphan(crossed, setOf("uid-byron"), setOf("uid-byron", "uid-bea")),
            "the other book is still this phone's",
        )
        assertTrue(
            Orphans.isOrphan(crossed, setOf("uid-byron"), setOf("uid-byron")),
            "and when she is in no book at all, it is left over",
        )
    }

    @Test
    fun aRelationshipWithNothingToResolveIsNotLeftOver() {
        val alive = setOf("uid-byron")
        // Typed as a name rather than picked from the address book: there is
        // no UID to stop resolving, and the row reads the same for ever.
        assertFalse(Orphans.isOrphan(rel("uid-byron", null, "Ada Lovelace"), alive, alive), "name only")
        assertFalse(Orphans.isOrphan(rel("uid-byron", ""), alive, alive), "an empty other is no other")
        // The module refuses to store both, but a row that arrived with both
        // still has something to show, and showing it is the point.
        assertFalse(
            Orphans.isOrphan(rel("uid-byron", "uid-ada", "Ada Lovelace"), alive, alive),
            "a name to fall back to",
        )
    }

    @Test
    fun onlyARelationshipHasAFarEnd() {
        // `other` means something else in another kind's data, or nothing at
        // all; this rule is about the one row that is about two people.
        val alive = setOf("uid-byron")
        val note = Item("LX", "x", Kind.NOTE, "/b/", "uid-byron", jsonObj("other" to "uid-ada"), 0)
        assertFalse(Orphans.isOrphan(note, alive, alive))
    }

    @Test
    fun noContactsMeansNoAnswerRatherThanEverything() {
        // This list feeds a dialog that offers to delete, so the one input that
        // must never be read as "all of them" is an address book that came back
        // empty. Same refusal the module makes: orphans/scan rejects an empty
        // list of contacts outright.
        val all = listOf(item("a"), item("b"), item(null))
        assertEquals(emptyList(), Orphans.of(all, emptySet(), emptySet()))
        assertEquals(all, Orphans.owned(all, emptySet(), emptySet()))

        // The same refusal for the far end, asked separately because it is
        // asked against a different set: everywhere rather than one book. The
        // two always arrive together today, the smaller inside the larger, and
        // the refusal does not depend on that staying true.
        val rel = listOf(rel("uid-byron", "uid-ada"))
        assertEquals(emptyList(), Orphans.of(rel, setOf("uid-byron"), emptySet()))

        // And the mend, which rewrites rather than deletes but is the same
        // cascade the other way round: every guest list emptied down to the
        // one name that is written in rather than picked.
        assertEquals(null, Orphans.mend(wedding("uid-ada", "uid-byron"), emptySet()))
        // The entry is the one that would really go through with it: a guest
        // list emptied down to nothing is the orphan's case and is refused
        // there anyway, while an entry with no mentions left is a row this
        // would happily write.
        assertEquals(null, Orphans.mend(entry("uid-ada"), emptySet()))
    }

    /** A life event with [who] at it, each a UID unless it starts with a capital. */
    private fun wedding(vararg who: String) = Item(
        "L${++n}", "$n", Kind.LIFE_EVENT, "/b/", null,
        LifeEvents.input(
            "married", 1835, 7, 8, "La boda", "", "",
            who.map { if (it.startsWith("uid-")) LifeEvents.Participant(it, null, null) else LifeEvents.Participant(null, it, null) },
        ),
        0,
    )

    private fun entry(vararg mentions: String) = Item(
        "L${++n}", "$n", Kind.JOURNAL_ENTRY, "/b/", null,
        Journal.input(2026, 12, 22, "Un dia", "", null, mentions.toList()),
        0,
    )

    @Test
    fun aLifeEventWithNobodyLeftAtItBelongsToNobody() {
        // An event has no sheet of its own: who was there is the only way to
        // reach it, so the last of them going makes it unreachable.
        assertTrue(Orphans.isOrphan(wedding("uid-ada"), setOf("uid-byron"), setOf("uid-byron")))
        assertFalse(
            Orphans.isOrphan(wedding("uid-ada", "uid-byron"), setOf("uid-byron"), setOf("uid-byron")),
            "somebody is still at it, so the wedding still happened",
        )
        assertFalse(
            Orphans.isOrphan(wedding("Alex"), setOf("uid-byron"), setOf("uid-byron")),
            "written in by name: not a reference, so there is nothing to go stale",
        )
        // Judged across books, as the far end of a relationship is: the row is
        // about people and the book it sits in is nobody's choice.
        assertFalse(
            Orphans.isOrphan(wedding("uid-bea"), setOf("uid-byron"), setOf("uid-byron", "uid-bea")),
            "the other book is still this phone's",
        )
        // A journal entry needs nobody at all, so it is never left over.
        assertFalse(Orphans.isOrphan(entry("uid-ada"), setOf("uid-byron"), setOf("uid-byron")))
    }

    @Test
    fun theGoneNamesComeOutOfTheRowsThatHoldThem() {
        val alive = setOf("uid-byron")

        val mended = Orphans.mend(wedding("uid-ada", "uid-byron"), alive)
        assertEquals(
            listOf("uid-byron"),
            LifeEvents.participantsOf(mended!!).map { it.contact },
            "the wedding happened and the guest list is shorter",
        )
        assertEquals(
            listOf("uid-byron"),
            Journal.mentionsOf(Orphans.mend(entry("uid-ada", "uid-byron"), alive)!!),
            "and the diary keeps its day",
        )
        assertEquals(
            emptyList(),
            Journal.mentionsOf(Orphans.mend(entry("uid-ada"), alive)!!),
            "down to none, because an entry needs nobody",
        )

        assertEquals(null, Orphans.mend(wedding("uid-byron"), alive), "nothing to take out")
        assertEquals(null, Orphans.mend(entry("uid-byron"), alive), "nor here")
        assertEquals(
            null,
            Orphans.mend(wedding("uid-ada"), alive),
            "nobody left is the orphan's case: not mended into a row the module would refuse",
        )
        assertEquals(
            null,
            Orphans.mend(Item("LZ", "z", Kind.NOTE, "/b/", "uid-ada", jsonObj("body" to "x"), 0), alive),
            "and a row that belongs to a sheet is already answered by isOrphan",
        )
    }

    @Test
    fun aMendedGuestKeepsWhatWasWrittenAboutThem() {
        // Rewritten through the same builder the form uses, so a role or a
        // written-in name is not quietly dropped by the repair.
        val mixed = Item(
            "LM", "m", Kind.LIFE_EVENT, "/b/", null,
            LifeEvents.input(
                "married", 1835, 7, 8, "La boda", "", "",
                listOf(
                    LifeEvents.Participant("uid-ada", null, "bride"),
                    LifeEvents.Participant("uid-byron", null, "father"),
                    LifeEvents.Participant(null, "Alex", "witness"),
                ),
            ),
            0,
        )

        val left = LifeEvents.participantsOf(Orphans.mend(mixed, setOf("uid-byron"))!!)

        assertEquals(listOf("uid-byron" to "father", null to "witness"), left.map { it.contact to it.role })
        assertEquals(listOf(null, "Alex"), left.map { it.name })
    }
}

class FeedTest {
    private val today = CivilDate(2026, 12, 19)
    private val now = today.toEpochDay() * 86_400 + 3600
    private var n = 0
    private fun item(kind: Kind, contact: String?, vararg f: Pair<String, Any?>) =
        Item("L${++n}", "$n", kind, "/b/", contact, jsonObj(*f), 0)
    private fun day(d: CivilDate) = d.toEpochDay() * 86_400

    @Test
    fun attentionOrdersRemindersTasksThenTheLongestSilences() {
        val items = listOf(
            item(Kind.REMINDER, "a", "next_at" to day(today.plusDays(3))),
            item(Kind.REMINDER, "a", "next_at" to day(today.plusDays(-2))),
            item(Kind.REMINDER, "a", "next_at" to day(today.plusDays(20))),
            item(Kind.TASK, "b", "due_at" to day(today.plusDays(1))),
            item(Kind.TASK, "b", "due_at" to day(today), "completed_at" to 1),
            item(Kind.ACTIVITY, "c", "happened_at" to now - 200 * 86_400),
            item(Kind.ACTIVITY, "d", "happened_at" to now - 40 * 86_400),
            item(Kind.ACTIVITY, "d", "happened_at" to now - 5 * 86_400),
            item(Kind.ACTIVITY, "e", "happened_at" to now - 90 * 86_400),
            item(Kind.NOTE, "f", "created_at" to 0),
        )
        // Fran has no cadence, so the note logged for them is not a reason to
        // chase anybody: the list is the people who were put in it.
        val people = listOf(
            Feed.Person("c", "Carla", Cadence.QUARTERLY),
            Feed.Person("e", "Eva", Cadence.MONTHLY),
            Feed.Person("f", "Fran"),
        )
        val a = Feed.attention(items, people, today, now)
        assertEquals(listOf<Long?>(-2L, 1L, 3L, 200L, 90L), a.map {
            when (it) {
                is Feed.Attention.Reminder -> it.days
                is Feed.Attention.Task -> it.days
                is Feed.Attention.Stale -> it.days
                is Feed.Attention.Birthday -> it.days
            }
        })
        assertEquals("Carla", (a[3] as Feed.Attention.Stale).person.name)
    }

    @Test
    fun aBirthdayInThreeDaysIsSomethingComingUp() {
        // The bug this pins: Ada's birthday on the 22nd, three days away, and
        // the home screen said "all caught up" because only reminders counted.
        // The daily notification knew about it all along, so the app disagreed
        // with itself about what was coming.
        val birthday = item(Kind.DATE, "a", "label" to "Cumple Ada", "kind" to "birthday", "year" to 1990, "month" to 12, "day" to 22)
        val note = item(Kind.NOTE, "a", "created_at" to day(today))

        assertEquals(CivilDate(2026, 12, 22), Feed.upcomingAt(birthday, today))
        assertNull(Feed.upcomingAt(note, today))

        val a = Feed.attention(listOf(birthday, note), emptyList(), today, now)
        assertEquals(1, a.size)
        assertEquals(3L, (a[0] as Feed.Attention.Reminder).days)

        assertEquals(listOf(Reminders.Bucket.THIS_WEEK), Feed.reminders(listOf(birthday), emptyList(), today).map { it.first })

        // A date with no day is not a date yet, and the yearly recurrence is
        // the server's, so 29 February falls on the 28th in a common year
        // rather than disappearing for three years out of four.
        assertNull(Feed.upcomingAt(item(Kind.DATE, "a", "month" to 12), today))
        assertEquals(
            CivilDate(2027, 2, 28),
            Feed.upcomingAt(item(Kind.DATE, "a", "month" to 2, "day" to 29), today),
        )
    }

    @Test
    fun remindersAreBucketedAndTimelineGroupedByYear() {
        val items = listOf(
            item(Kind.REMINDER, "a", "next_at" to day(today.plusDays(40))),
            item(Kind.REMINDER, "a", "next_at" to day(today)),
            item(Kind.REMINDER, "a", "next_at" to null),
            item(Kind.ACTIVITY, "a", "happened_at" to day(CivilDate(2025, 3, 1))),
            item(Kind.NOTE, "a", "created_at" to day(CivilDate(2026, 1, 1))),
        )
        assertEquals(listOf(Reminders.Bucket.THIS_WEEK, Reminders.Bucket.LATER), Feed.reminders(items, emptyList(), today).map { it.first })
        assertEquals(listOf(2026, 2025), Feed.timeline(items).map { it.first })
    }

    @Test
    fun aLifeEventIsFiledUnderTheYearItHappened() {
        // Typed today, happened in 1998. Filing it by `created_at` put a
        // wedding under this year, between two phone calls, which is the one
        // thing a timeline is for.
        val wedding = item(Kind.LIFE_EVENT, null, "created_at" to day(CivilDate(2026, 5, 2))).let {
            it.copy(data = LifeEvents.input("married", 1998, 6, 5, "", "", "", listOf(LifeEvents.Participant("a", null, null))))
        }
        val entry = item(Kind.JOURNAL_ENTRY, null, "created_at" to day(CivilDate(2026, 5, 2))).let {
            it.copy(data = Journal.input(2011, 3, 14, "A walk", "", null, listOf("a")))
        }
        assertEquals(listOf(2011, 1998), Feed.timeline(listOf(wedding, entry)).map { it.first })

        // A row whose date the phone cannot read is still shown, under the day
        // it was written: hiding somebody's wedding is worse than misfiling it.
        val undated = item(Kind.LIFE_EVENT, null, "created_at" to day(CivilDate(2026, 5, 2)))
        assertEquals(listOf(2026), Feed.timeline(listOf(undated)).map { it.first })

        // And a tab orders by the same date the timeline files it under, so
        // the two do not disagree about the order of the same rows.
        assertEquals(listOf(entry.localId, wedding.localId), Feed.inOrder(listOf(wedding, entry)).map { it.localId })
    }

    @Test
    fun aBookScopedRowIsAboutThePeopleNamedInIt() {
        val wedding = item(Kind.LIFE_EVENT, null).copy(data = LifeEvents.input(
            "married", 2010, null, null, "", "", "",
            listOf(LifeEvents.Participant("a", null, null), LifeEvents.Participant(null, "Alex", null), LifeEvents.Participant("b", null, null)),
        ))
        // The guest with no sheet is left out: there is nothing to open.
        assertEquals(listOf("a", "b"), Feed.peopleIn(wedding))
        val entry = item(Kind.JOURNAL_ENTRY, null).copy(data = Journal.input(2026, 1, 2, "t", "", null, listOf("c")))
        assertEquals(listOf("c"), Feed.peopleIn(entry))
        // Everything else is about the sheet it is filed under.
        assertEquals(listOf("a"), Feed.peopleIn(item(Kind.NOTE, "a", "body" to "x")))
    }
}

/**
 * Which books a screen offers a choice between. The rule used to live inside
 * one screen, and the other screen had its own, older answer.
 */
class BookChoiceTest {
    private val mine = LocalBook.ID
    private val work = "/carddav/u/work/"
    private val home = "/carddav/u/home/"

    @Test
    fun `with no account there is nothing to choose`() {
        // One option is not a choice, and the screens hide the picker at one.
        assertEquals(listOf(mine), LocalBook.listed(listOf(mine), mine, localHasRows = true))
    }

    @Test
    fun `an account owner who never used the phone's own book does not see it`() {
        assertEquals(
            listOf(work, home),
            LocalBook.listed(listOf(mine, work, home), work, localHasRows = false),
        )
    }

    @Test
    fun `the phone's own book is listed once it holds something`() {
        assertEquals(
            listOf(mine, work, home),
            LocalBook.listed(listOf(mine, work, home), work, localHasRows = true),
        )
    }

    @Test
    fun `the book being read is always listed, empty or not`() {
        // Otherwise reading it would mean reading a book the picker says is not
        // there, and there would be no way back to it.
        assertEquals(
            listOf(mine, work),
            LocalBook.listed(listOf(mine, work), mine, localHasRows = false),
        )
    }
}

/**
 * Where a connection code goes, which depends on what the app is already
 * doing. The middle case is the one that used to go nowhere: a phone in use
 * without an account read the link and then dropped it on the floor.
 */
class IncomingCodeTest {
    private val code = "ocrm1:eyJ2IjoxfQ"

    @Test
    fun `a code on a phone with no way in yet opens pairing`() {
        assertEquals(CodeAction.PAIR, ConnectionCode.action(code, connected = false, standalone = false))
    }

    @Test
    fun `a code on a phone used without an account opens pairing from inside`() {
        // This is the case the link exists for: somebody who has been using
        // the app alone and now has an account.
        assertEquals(CodeAction.PAIR_FROM_INSIDE, ConnectionCode.action(code, connected = false, standalone = true))
    }

    @Test
    fun `a code cannot swap the account of a connected phone`() {
        // A link is something anyone can send. Disconnecting is a decision
        // taken in the app, by hand.
        assertEquals(CodeAction.IGNORE, ConnectionCode.action(code, connected = true, standalone = false))
        assertEquals(CodeAction.IGNORE, ConnectionCode.action(code, connected = true, standalone = true))
    }

    @Test
    fun `no code is nothing to do`() {
        assertEquals(CodeAction.IGNORE, ConnectionCode.action(null, connected = false, standalone = true))
        assertEquals(CodeAction.IGNORE, ConnectionCode.action("  ", connected = false, standalone = true))
    }
}
