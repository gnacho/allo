package club.cloudless.allo.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The envelope around a locked backup, without a real cipher (#339).
 *
 * What is decided before any key is derived: which files are locked at all,
 * which ones are refused without trying, and the Base64 the header is
 * authenticated as. The cipher itself is tested on the JVM, in
 * `SealedBackupTest`; here a stand-in that only checks the key and the header
 * keeps these in the core, which has no cipher of its own.
 */
class SealedEnvelopeTest {
    /** XOR with the key, and the AAD appended as a stand-in tag. Not a
     *  cipher - just enough to see that the right key and header are used. */
    private val fake = object : SealedBackup.Primitives {
        var n = 0
        override fun random(size: Int) = ByteArray(size) { (it + n++).toByte() }
        override fun derive(passphrase: String, salt: ByteArray, iterations: Int) =
            ByteArray(SealedBackup.KEY_BYTES) { (passphrase.hashCode() + salt[it % salt.size] + iterations + it).toByte() }
        override fun seal(key: ByteArray, iv: ByteArray, aad: ByteArray, plain: ByteArray) =
            ByteArray(plain.size) { (plain[it].toInt() xor key[it % key.size].toInt()).toByte() } + key + aad
        override fun open(key: ByteArray, iv: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? {
            val body = sealed.size - key.size - aad.size
            if (body < 0) return null
            if (!sealed.copyOfRange(body, body + key.size).contentEquals(key)) return null
            if (!sealed.copyOfRange(body + key.size, sealed.size).contentEquals(aad)) return null
            return ByteArray(body) { (sealed[it].toInt() xor key[it % key.size].toInt()).toByte() }
        }
    }

    private val plain = """{"allo":1,"exported_at":1,"contacts":[],"items":[],"pending":[]}"""

    private fun envelope(text: String) = Json.parse(text) as JsonValue.Obj

    @Test
    fun `the envelope carries what is needed to open it, and opens`() {
        val sealed = SealedBackup.seal(plain, "a long passphrase", fake, SealedBackup.MIN_ITERATIONS)
        val o = envelope(sealed)

        assertEquals(SealedBackup.VERSION, o.long("allo_sealed"))
        assertEquals(SealedBackup.KDF, o.string("kdf"))
        assertEquals(SealedBackup.CIPHER, o.string("cipher"))
        assertEquals(SealedBackup.MIN_ITERATIONS.toLong(), o.long("iterations"))
        assertEquals(SealedBackup.Opened.Text(plain), SealedBackup.open(sealed, "a long passphrase", fake))
        assertEquals(SealedBackup.Opened.WrongPassphrase, SealedBackup.open(sealed, "another one", fake))
    }

    @Test
    fun `only a locked envelope is locked`() {
        assertFalse(SealedBackup.isSealed(plain))
        assertFalse(SealedBackup.isSealed("not json"))
        assertFalse(SealedBackup.isSealed("""{"allo_sealed":"yes"}"""))
        assertTrue(SealedBackup.isSealed(SealedBackup.seal(plain, "a long passphrase", fake, SealedBackup.MIN_ITERATIONS)))
        assertEquals(SealedBackup.Opened.Unreadable, SealedBackup.open(plain, "a long passphrase", fake))
    }

    @Test
    fun `what this version cannot honour is refused before any work`() {
        val o = envelope(SealedBackup.seal(plain, "a long passphrase", fake, SealedBackup.MIN_ITERATIONS))
        val refused = listOf(
            "a newer envelope" to o.with("allo_sealed", SealedBackup.VERSION + 1),
            "another KDF" to o.with("kdf", "scrypt"),
            "another cipher" to o.with("cipher", "AES-128-CBC"),
            "too few rounds" to o.with("iterations", SealedBackup.MIN_ITERATIONS - 1),
            // A file that would freeze the phone when picked.
            "too many rounds" to o.with("iterations", SealedBackup.MAX_ITERATIONS + 1L),
            "a short salt" to o.with("salt", "AAAA"),
            "an IV that is not Base64" to o.with("iv", "not base64!"),
            "no data" to o.without("data"),
        )
        for ((what, edited) in refused) {
            assertEquals(SealedBackup.Opened.Unreadable, SealedBackup.open(Json.write(edited), "a long passphrase", fake), what)
        }
    }

    @Test
    fun `a file is never locked with rounds it would refuse to open`() {
        assertFailsWith<IllegalArgumentException> { SealedBackup.seal(plain, "a long passphrase", fake, 1000) }
    }

    @Test
    fun `a passphrase is long enough or it is not`() {
        assertFalse(SealedBackup.acceptable("1234567"))
        assertTrue(SealedBackup.acceptable("12345678"))
    }

    @Test
    fun `the locked file is named apart, and still sorts by date`() {
        assertEquals("allo-backup-2026-12-20-locked.json", SealedBackup.fileName(CivilDate(2026, 12, 20)))
    }

    @Test
    fun `Base64 round-trips every length and refuses what it did not write`() {
        for (n in 0..40) {
            val bytes = ByteArray(n) { (it * 37 - 128).toByte() }
            assertContentEquals(bytes, SealedBackup.Base64.decode(SealedBackup.Base64.encode(bytes)), "length $n")
        }
        assertEquals("TWFu", SealedBackup.Base64.encode("Man".encodeToByteArray()))
        assertEquals("TWE=", SealedBackup.Base64.encode("Ma".encodeToByteArray()))
        assertEquals("TQ==", SealedBackup.Base64.encode("M".encodeToByteArray()))
        assertNull(SealedBackup.Base64.decode("TQ="), "not a multiple of four")
        assertNull(SealedBackup.Base64.decode("T==="), "three of padding")
        assertNull(SealedBackup.Base64.decode("TR=="), "leftover bits set: a second spelling of the same byte")
        assertNull(SealedBackup.Base64.decode("T=Q="), "padding in the middle")
        assertNull(SealedBackup.Base64.decode("TW-u"), "outside the alphabet")
    }
}
