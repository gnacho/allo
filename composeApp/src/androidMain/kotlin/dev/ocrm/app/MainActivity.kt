package dev.ocrm.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import dev.ocrm.app.resources.*
import dev.ocrm.data.AndroidPlatform
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

class MainActivity : FragmentActivity() {
    private val nav = Navigator()
    private var unlocked by mutableStateOf(false)
    private var incomingCode by mutableStateOf<String?>(null)
    private var onScanned: ((String) -> Unit)? = null

    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringExtra(ScanActivity.EXTRA_CODE)?.let { code -> onScanned?.invoke(code) }
        onScanned = null
    }

    private val actions = object : PlatformActions {
        override val canScan = true
        override fun scan(onCode: (String) -> Unit) {
            onScanned = onCode
            scanLauncher.launch(Intent(this@MainActivity, ScanActivity::class.java))
        }
        override fun dial(number: String) = open(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
        override fun message(number: String) = open(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))))
        override fun email(address: String) = open(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(address))))
        override val canLock: Boolean
            get() = BiometricManager.from(this@MainActivity).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
        override var lockEnabled: Boolean
            get() = prefs().getBoolean("lock", false)
            set(v) { prefs().edit().putBoolean("lock", v).apply() }
    }

    private fun prefs() = getSharedPreferences("ocrm.settings", Context.MODE_PRIVATE)

    private fun open(i: Intent) {
        runCatching { startActivity(i) } // no app for it: nothing to do
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ocrm = AndroidPlatform.ocrm(this, BuildConfig.ALLOW_HTTP)
        SyncWorker.schedule(this)
        incomingCode = codeFrom(intent)
        unlocked = !actions.lockEnabled

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!nav.back()) finish()
            }
        })

        setContent {
            if (unlocked) {
                App(ocrm, actions, nav, incomingCode)
            } else {
                OcrmTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Button(onClick = ::unlock) { Text(stringResource(Res.string.action_unlock)) }
                    }
                }
            }
        }
        if (!unlocked) unlock()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        codeFrom(intent)?.let { incomingCode = it }
    }

    /** An `ocrm1:` code opened from a link. Only honoured when not connected:
     *  a link must not be able to swap the account of a configured app. */
    private fun codeFrom(i: Intent?): String? {
        val data = i?.data?.toString() ?: return null
        if (!data.startsWith("ocrm1:")) return null
        val ocrm = AndroidPlatform.ocrm(this, BuildConfig.ALLOW_HTTP)
        return if (ocrm.connection.value == null) data else null
    }

    private fun unlock() {
        lifecycleScope.launch {
            val title = getString(Res.string.unlock_title)
            val prompt = BiometricPrompt(this@MainActivity, ContextCompat.getMainExecutor(this@MainActivity), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    unlocked = true
                }
            })
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(title)
                    .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
                    .build(),
            )
        }
    }
}
