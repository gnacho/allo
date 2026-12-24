package club.cloudless.allo.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import club.cloudless.allo.db.OcrmDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The connection secret, encrypted with an AES key that never leaves the
 * Android Keystore. The prefs file only ever holds ciphertext, and it is
 * excluded from backups in the manifest.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val prefs = context.getSharedPreferences("allo.secret", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun load(): String? {
        val iv = prefs.getString("iv", null) ?: return null
        val data = prefs.getString("data", null) ?: return null
        return try {
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            c.doFinal(Base64.decode(data, Base64.NO_WRAP)).decodeToString()
        } catch (e: Exception) {
            null // key lost (device reset, restored backup): connect again
        }
    }

    override fun save(value: String) {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        prefs.edit()
            .putString("iv", Base64.encodeToString(c.iv, Base64.NO_WRAP))
            .putString("data", Base64.encodeToString(c.doFinal(value.encodeToByteArray()), Base64.NO_WRAP))
            .apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val ALIAS = "allo-connection"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}

object AndroidPlatform {
    @Volatile private var instance: Ocrm? = null

    /** One instance per process, shared by the activity and the sync worker. */
    fun ocrm(context: Context, allowHttp: Boolean): Ocrm = instance ?: synchronized(this) {
        instance ?: Ocrm(
            OcrmDatabase(AndroidSqliteDriver(OcrmDatabase.Schema, context.applicationContext, "allo.db")),
            KeystoreSecretStore(context.applicationContext),
            HttpClient(OkHttp),
            allowHttp,
        ).also { instance = it }
    }

    /** The app's releases on GitHub, for the build named [installed] (#333). */
    fun releases(installed: String): ReleaseFeed = ReleaseFeed(HttpClient(OkHttp), installed)
}
