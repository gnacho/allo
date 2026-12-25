package club.cloudless.allo.data

import club.cloudless.allo.core.Backup
import club.cloudless.allo.core.Item
import club.cloudless.allo.core.JsonValue
import club.cloudless.allo.core.Json
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.SealedBackup
import club.cloudless.allo.core.StoredContact
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.core.with
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A locked backup, on the JVM cipher both platforms use (#339).
 *
 * The file is somebody's only copy and it is opened on the worst day, so the
 * cases that matter are the ones where it must *not* open: a wrong
 * passphrase, and a file changed in any byte, header included. In both the
 * answer has to be one a screen can say without touching the phone.
 *
 * The rounds are the floor rather than the default, to keep the suite fast;
 * one test runs the default, so the figure that ships is exercised too.
 */
class SealedBackupTest {
    private val crypto = sealingPrimitives()
    private val fast = SealedBackup.MIN_ITERATIONS

    private val content = Backup.Content(
        exportedAt = 1_700_000_000,
        contacts = listOf(
            StoredContact(
                href = "local:default/ana.vcf",
                book = "local:default/",
                etag = null,
                vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:ana\r\nFN:Ana Ruiz\r\nEND:VCARD\r\n",
            ),
        ),
        items = listOf(
            Item("n1", null, Kind.NOTE, "local:default/", "ana", jsonObj("body" to "Lo que me contó en privado"), 1_700_000_000),
        ),
        pending = emptyList(),
        settings = Backup.Settings(notify = true, hideScreen = true),
    )

    private val plain = Backup.write(content)

    private fun envelope(text: String) = Json.parse(text) as JsonValue.Obj

    @Test
    fun `what was locked comes back as it was`() {
        val sealed = SealedBackup.seal(plain, "correct horse battery", crypto, fast)

        val opened = SealedBackup.open(sealed, "correct horse battery", crypto)

        assertIs<SealedBackup.Opened.Text>(opened)
        assertEquals(content, Backup.read(opened.text), "every person, row and switch, after the round trip")
    }

    @Test
    fun `the default rounds open what they locked`() {
        val sealed = SealedBackup.seal(plain, "correct horse battery", crypto)

        assertEquals(SealedBackup.ITERATIONS.toLong(), envelope(sealed).long("iterations"))
        assertIs<SealedBackup.Opened.Text>(SealedBackup.open(sealed, "correct horse battery", crypto))
    }

    @Test
    fun `a locked file says what it is and nothing of what it holds`() {
        val sealed = SealedBackup.seal(plain, "correct horse battery", crypto, fast)

        assertTrue(SealedBackup.isSealed(sealed))
        assertFalse(SealedBackup.isSealed(plain), "a plain backup is not mistaken for a locked one")
        assertFalse("Ana Ruiz" in sealed, "no name in the clear")
        assertFalse("en privado" in sealed, "no note in the clear")
        assertFalse("correct horse battery" in sealed, "and never the passphrase")
        // An app from before this, handed the locked file, has to say it is
        // not a backup - not restore an empty one and report success.
        assertNull(Backup.read(sealed))
    }

    @Test
    fun `a wrong passphrase opens nothing`() {
        val sealed = SealedBackup.seal(plain, "correct horse battery", crypto, fast)

        assertEquals(SealedBackup.Opened.WrongPassphrase, SealedBackup.open(sealed, "correct horse batterY", crypto))
        assertEquals(SealedBackup.Opened.WrongPassphrase, SealedBackup.open(sealed, "", crypto))
    }

    @Test
    fun `a changed byte in what is locked opens nothing`() {
        val sealed = SealedBackup.seal(plain, "correct horse battery", crypto, fast)
        val o = envelope(sealed)
        val data = o.string("data")!!
        // Flipping one character of the Base64 changes a byte and keeps the
        // text valid Base64, so what is tested is the tag and not the parser.
        val i = data.length / 2
        val flipped = data.substring(0, i) + (if (data[i] == 'A') 'B' else 'A') + data.substring(i + 1)

        val opened = SealedBackup.open(Json.write(o.with("data", flipped)), "correct horse battery", crypto)

        assertEquals(SealedBackup.Opened.WrongPassphrase, opened)
    }

    @Test
    fun `a changed header opens nothing either`() {
        // The salt, the IV and the rounds are authenticated with the data, so
        // editing them is editing the file. Each changed to something still
        // well-formed, so the refusal is the tag's.
        val sealed = SealedBackup.seal(plain, "correct horse battery", crypto, fast)
        val o = envelope(sealed)
        val otherSalt = SealedBackup.seal(plain, "x".repeat(8), crypto, fast).let { envelope(it).string("salt")!! }
        val otherIv = SealedBackup.seal(plain, "x".repeat(8), crypto, fast).let { envelope(it).string("iv")!! }

        for ((what, edited) in listOf(
            "salt" to o.with("salt", otherSalt),
            "iv" to o.with("iv", otherIv),
            "iterations" to o.with("iterations", fast + 1),
        )) {
            assertEquals(
                SealedBackup.Opened.WrongPassphrase,
                SealedBackup.open(Json.write(edited), "correct horse battery", crypto),
                "an edited $what",
            )
        }
    }

    @Test
    fun `a truncated file opens nothing and does not throw`() {
        val sealed = SealedBackup.seal(plain, "correct horse battery", crypto, fast)
        val o = envelope(sealed)

        assertEquals(
            SealedBackup.Opened.WrongPassphrase,
            SealedBackup.open(Json.write(o.with("data", "AAAA")), "correct horse battery", crypto),
            "shorter than a tag",
        )
        assertEquals(SealedBackup.Opened.Unreadable, SealedBackup.open(sealed.take(sealed.length / 2), "correct horse battery", crypto))
    }

    @Test
    fun `the same file locked twice is two different files`() {
        val a = envelope(SealedBackup.seal(plain, "correct horse battery", crypto, fast))
        val b = envelope(SealedBackup.seal(plain, "correct horse battery", crypto, fast))

        assertNotEquals(a.string("salt"), b.string("salt"), "a fresh salt each time")
        assertNotEquals(a.string("iv"), b.string("iv"), "and a fresh IV, which GCM cannot do without")
        assertNotEquals(a.string("data"), b.string("data"))
    }

    @Test
    fun `a plain backup from before this still restores`() {
        // The default, and every file anybody has today.
        val old = """{"allo":1,"exported_at":1,"contacts":[],"items":[],"pending":[]}"""

        assertFalse(SealedBackup.isSealed(old))
        assertEquals(1, Backup.read(old)?.exportedAt)
        assertFalse(SealedBackup.isSealed(plain))
        assertEquals(content, Backup.read(plain))
    }
}
