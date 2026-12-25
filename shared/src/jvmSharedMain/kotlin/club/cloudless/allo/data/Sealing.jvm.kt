package club.cloudless.allo.data

import club.cloudless.allo.core.SealedBackup
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * javax.crypto, which Android has carried PBKDF2WithHmacSHA256 in since API 26
 * - the app's minSdk - so neither target needs a library for it.
 */
actual fun sealingPrimitives(): SealedBackup.Primitives = JvmSealing

private object JvmSealing : SealedBackup.Primitives {
    private val random = SecureRandom()

    override fun random(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    override fun derive(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, SealedBackup.KEY_BYTES * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    override fun seal(key: ByteArray, iv: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray =
        cipher(Cipher.ENCRYPT_MODE, key, iv, aad).doFinal(plain)

    override fun open(key: ByteArray, iv: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? =
        try {
            cipher(Cipher.DECRYPT_MODE, key, iv, aad).doFinal(sealed)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            // How the JVM's provider reports a ciphertext it cannot even
            // start on. [SealedBackup.open] already turns away one too short
            // for a tag; this is so no other shape gets out as a crash.
            null
        }

    private fun cipher(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(aad)
        }
}
