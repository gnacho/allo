package club.cloudless.allo.core

/**
 * A [Backup] locked with a passphrase (#339).
 *
 * The backup holds every note, journal entry, debt and reminder, and it is
 * meant to be kept wherever somebody keeps files - a cloud folder, a USB
 * stick. The token is kept out of it ([Backup] says why); the private content
 * was not protected at all. This wraps the same JSON in an envelope that
 * nobody can read without the passphrase, and is optional: an unlocked file
 * stays the default, because a forgotten passphrase loses the backup, and a
 * backup that can be lost that way has to be chosen, not imposed.
 *
 * The decisions, each the reason the envelope looks the way it does:
 *
 * - **Still one JSON file.** The platforms save and read text, and a file
 *   that `jq` can open still says what it is - which KDF, how many rounds -
 *   even to somebody who cannot open what is inside.
 * - **No `allo` key.** That key is what [Backup.read] takes as "this is a
 *   backup", so an older app handed a locked file says it is not one, rather
 *   than restoring an empty file and reporting success.
 * - **PBKDF2-HMAC-SHA256 and AES-256-GCM**, because both are in every JVM
 *   and in Android from API 26 without a library, and a dependency in the one
 *   place a mistake loses everything is a dependency to avoid. The rounds are
 *   in the file, so a later version can raise them and still open this one.
 * - **Everything in the header is authenticated.** The salt, the IV, the
 *   rounds and the names of the algorithms go into GCM as associated data, so
 *   editing any of them is the same as editing the ciphertext: it does not
 *   open. A wrong passphrase and a changed file are therefore one answer, and
 *   both leave the phone untouched.
 *
 * The primitives are handed in ([Primitives]) because the core is stdlib-only
 * and has no cipher; the platforms supply the JVM's.
 */
object SealedBackup {
    /** Bumped only for a change this version could not otherwise read. */
    const val VERSION = 1L
    const val KDF = "PBKDF2-HMAC-SHA256"
    const val CIPHER = "AES-256-GCM"

    /** OWASP's figure for PBKDF2-HMAC-SHA256. About a second on a mid-range
     *  phone, which is paid once per backup and once per restore. */
    const val ITERATIONS = 600_000

    /**
     * The rounds a file may ask for. Below the floor a file is not protected
     * the way this feature promises; above the ceiling it is a file that
     * freezes the phone when picked. Both are refused before any work.
     */
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 10_000_000

    /** Long enough that a passphrase is not a PIN, which the rounds alone
     *  cannot make up for. */
    const val MIN_PASSPHRASE = 8

    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val KEY_BYTES = 32
    const val TAG_BYTES = 16

    /** What only a platform has. */
    interface Primitives {
        fun random(size: Int): ByteArray

        /** [KEY_BYTES] of key from [passphrase]. */
        fun derive(passphrase: String, salt: ByteArray, iterations: Int): ByteArray

        /** Ciphertext with the tag appended. */
        fun seal(key: ByteArray, iv: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray

        /** The plaintext, or null when the tag does not match. */
        fun open(key: ByteArray, iv: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray?
    }

    /** What [open] found. */
    sealed interface Opened {
        /** The backup inside, for [Backup.read]. */
        data class Text(val text: String) : Opened

        /**
         * The passphrase does not open it, or the file was changed since it
         * was written. GCM cannot tell the two apart, and neither needs to be
         * told apart: in both cases nothing is restored.
         */
        data object WrongPassphrase : Opened

        /** Not a locked backup, or one from a version newer than this. */
        data object Unreadable : Opened
    }

    /** Whether [text] is a locked backup, as opposed to a plain one or anything else. */
    fun isSealed(text: String): Boolean = envelope(text)?.long(MARKER) != null

    /** Whether [passphrase] is one this screen should accept to lock a file with. */
    fun acceptable(passphrase: String): Boolean = passphrase.length >= MIN_PASSPHRASE

    /** `allo-backup-2026-12-20-locked.json`: still sorts by date, and says
     *  which files will ask for a passphrase before anybody picks one. */
    fun fileName(today: CivilDate): String = Backup.fileName(today).removeSuffix(".json") + "-locked.json"

    /** [text] locked with [passphrase]. */
    fun seal(text: String, passphrase: String, primitives: Primitives, iterations: Int = ITERATIONS): String {
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "rounds out of range" }
        val salt = primitives.random(SALT_BYTES)
        val iv = primitives.random(IV_BYTES)
        val header = Header(VERSION, KDF, iterations, Base64.encode(salt), CIPHER, Base64.encode(iv))
        val key = primitives.derive(passphrase, salt, iterations)
        val sealed = try {
            primitives.seal(key, iv, header.aad(), text.encodeToByteArray())
        } finally {
            key.fill(0)
        }
        return Json.write(
            jsonObj(
                MARKER to header.version,
                "kdf" to header.kdf,
                "iterations" to header.iterations.toLong(),
                "salt" to header.salt,
                "cipher" to header.cipher,
                "iv" to header.iv,
                "data" to Base64.encode(sealed),
            )
        )
    }

    /** What is inside [text], if [passphrase] opens it. */
    fun open(text: String, passphrase: String, primitives: Primitives): Opened {
        val o = envelope(text) ?: return Opened.Unreadable
        val version = o.long(MARKER) ?: return Opened.Unreadable
        // Refused rather than tried: a newer envelope may mean something else
        // by the same fields, and a guess here is a guess about somebody's
        // only copy.
        if (version > VERSION) return Opened.Unreadable
        val kdf = o.string("kdf")?.takeIf { it == KDF } ?: return Opened.Unreadable
        val cipher = o.string("cipher")?.takeIf { it == CIPHER } ?: return Opened.Unreadable
        val iterations = o.long("iterations")?.takeIf { it in MIN_ITERATIONS..MAX_ITERATIONS }?.toInt()
            ?: return Opened.Unreadable
        val saltText = o.string("salt") ?: return Opened.Unreadable
        val ivText = o.string("iv") ?: return Opened.Unreadable
        val salt = Base64.decode(saltText)?.takeIf { it.size == SALT_BYTES } ?: return Opened.Unreadable
        val iv = Base64.decode(ivText)?.takeIf { it.size == IV_BYTES } ?: return Opened.Unreadable
        val data = o.string("data")?.let(Base64::decode) ?: return Opened.Unreadable
        // Too short to hold a tag is a file cut or edited, and answered as
        // one here rather than left to how each provider fails on it - the
        // JVM's throws an unchecked exception for exactly this.
        if (data.size < TAG_BYTES) return Opened.WrongPassphrase
        // The header as written, not as re-encoded: a salt spelled differently
        // that decodes to the same bytes is still an edited file.
        val header = Header(version, kdf, iterations, saltText, cipher, ivText)
        val key = primitives.derive(passphrase, salt, iterations)
        val plain = try {
            primitives.open(key, iv, header.aad(), data)
        } finally {
            key.fill(0)
        } ?: return Opened.WrongPassphrase
        return Opened.Text(plain.decodeToString())
    }

    private const val MARKER = "allo_sealed"

    private fun envelope(text: String): JsonValue.Obj? =
        runCatching { Json.parse(text) as? JsonValue.Obj }.getOrNull()?.takeIf { it.long(MARKER) != null }

    private class Header(
        val version: Long,
        val kdf: String,
        val iterations: Int,
        val salt: String,
        val cipher: String,
        val iv: String,
    ) {
        /** One fixed spelling of every field, so that what is authenticated
         *  does not depend on how a JSON writer happens to order keys. */
        fun aad(): ByteArray =
            "$MARKER=$version;kdf=$kdf;iterations=$iterations;salt=$salt;cipher=$cipher;iv=$iv".encodeToByteArray()
    }

    /**
     * RFC 4648 Base64 with padding. Written out rather than taken from the
     * stdlib, whose encoder has spent most of its life behind an opt-in: the
     * core is also compiled on its own with `-Werror`
     * (tools/test-core-standalone.sh), by whatever compiler is to hand.
     */
    internal object Base64 {
        private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        fun encode(bytes: ByteArray): String {
            val out = StringBuilder((bytes.size + 2) / 3 * 4)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xff
                val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xff else 0
                val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xff else 0
                out.append(ALPHABET[b0 shr 2])
                out.append(ALPHABET[((b0 and 0x03) shl 4) or (b1 shr 4)])
                out.append(if (i + 1 < bytes.size) ALPHABET[((b1 and 0x0f) shl 2) or (b2 shr 6)] else '=')
                out.append(if (i + 2 < bytes.size) ALPHABET[b2 and 0x3f] else '=')
                i += 3
            }
            return out.toString()
        }

        /** The bytes, or null for anything that is not canonical Base64. */
        fun decode(text: String): ByteArray? {
            if (text.length % 4 != 0) return null
            val pad = text.takeLastWhile { it == '=' }.length
            if (pad > 2) return null
            val out = ByteArray(text.length / 4 * 3 - pad)
            var o = 0
            var i = 0
            while (i < text.length) {
                val last = i + 4 == text.length
                val v = IntArray(4)
                for (j in 0 until 4) {
                    val c = text[i + j]
                    v[j] = if (c == '=' && last && j >= 4 - pad) 0 else ALPHABET.indexOf(c).takeIf { it >= 0 } ?: return null
                }
                val n = (v[0] shl 18) or (v[1] shl 12) or (v[2] shl 6) or v[3]
                if (o < out.size) out[o++] = (n shr 16).toByte()
                if (o < out.size) out[o++] = (n shr 8).toByte()
                if (o < out.size) out[o++] = n.toByte()
                i += 4
            }
            // Bits left over in a padded group must be zero, or two spellings
            // decode to the same bytes - which the header check relies on not
            // happening, since it authenticates the text as written.
            return out.takeIf { encode(it) == text }
        }
    }
}
