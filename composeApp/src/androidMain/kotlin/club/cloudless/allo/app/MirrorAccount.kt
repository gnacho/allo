package club.cloudless.allo.app

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountManager
import android.app.Service
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.provider.ContactsContract

/**
 * The account the mirrored contacts hang from, and the authenticator Android
 * requires before it will let an app own one.
 *
 * There is nothing to log into. The app's own connection to OpenCloud is kept
 * elsewhere and is a different thing entirely; this account exists so that the
 * rows written into the phone's address book belong to somebody. Rows have to.
 * Written without an account they would be the phone's own local contacts,
 * which would mean this app editing cards it does not own, and removing them
 * again would be this app deleting somebody's contacts.
 *
 * Owning them instead means the whole mirror can be undone by removing the
 * account, which the system does itself, correctly, without this app being
 * involved or even installed.
 */
object MirrorAccount {
    const val TYPE = "club.cloudless.allo.account"

    /** One account, named for the app rather than for a server, because the
     *  cards it holds are the app's whether or not a server is connected. */
    const val NAME = "Allo"

    val account = Account(NAME, TYPE)

    /**
     * Makes sure the account exists and is set to sync contacts.
     *
     * Safe to call again: `addAccountExplicitly` returns false when it is
     * already there, which is the ordinary case on every launch.
     */
    fun enable(context: Context): Boolean {
        val am = AccountManager.get(context)
        val added = runCatching { am.addAccountExplicitly(account, null, null) }.getOrDefault(false)
        ContentResolver.setIsSyncable(account, ContactsContract.AUTHORITY, 1)
        ContentResolver.setSyncAutomatically(account, ContactsContract.AUTHORITY, true)
        return added
    }

    /**
     * Takes the account away, and its contacts with it.
     *
     * The deleting is the system's, not this app's: every row written under
     * the account goes when the account goes. That is the reason for having
     * an account at all, and it is why switching the mirror off does not need
     * a pile of code to undo what it wrote.
     */
    fun disable(context: Context) {
        val am = AccountManager.get(context)
        for (a in runCatching { am.getAccountsByType(TYPE) }.getOrDefault(emptyArray())) {
            runCatching { am.removeAccountExplicitly(a) }
        }
    }

    fun exists(context: Context): Boolean =
        runCatching { AccountManager.get(context).getAccountsByType(TYPE).isNotEmpty() }.getOrDefault(false)

    /** Asks for a sync now rather than whenever the system feels like it. */
    fun syncNow(context: Context) {
        if (!exists(context)) return
        ContentResolver.requestSync(
            account,
            ContactsContract.AUTHORITY,
            Bundle().apply {
                putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
            },
        )
    }
}

/**
 * The authenticator Android insists on. It answers "no" to everything.
 *
 * An account type needs an authenticator before the system will create
 * accounts of it, even when, as here, there are no credentials involved: the
 * account is a label on rows, not a login. Every method that would lead to a
 * password screen returns null or an empty bundle, which is what the system
 * does with an account it cannot be asked to authenticate - exactly right for
 * one it never needs to.
 */
class MirrorAuthenticator(context: Context) : AbstractAccountAuthenticator(context) {
    override fun addAccount(
        response: android.accounts.AccountAuthenticatorResponse?,
        accountType: String?,
        authTokenType: String?,
        requiredFeatures: Array<out String>?,
        options: Bundle?,
    ): Bundle? = null

    override fun confirmCredentials(
        response: android.accounts.AccountAuthenticatorResponse?,
        account: Account?,
        options: Bundle?,
    ): Bundle? = null

    override fun getAuthToken(
        response: android.accounts.AccountAuthenticatorResponse?,
        account: Account?,
        authTokenType: String?,
        options: Bundle?,
    ): Bundle = Bundle()

    override fun getAuthTokenLabel(authTokenType: String?): String? = null

    override fun updateCredentials(
        response: android.accounts.AccountAuthenticatorResponse?,
        account: Account?,
        authTokenType: String?,
        options: Bundle?,
    ): Bundle? = null

    override fun hasFeatures(
        response: android.accounts.AccountAuthenticatorResponse?,
        account: Account?,
        features: Array<out String>?,
    ): Bundle = Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, false) }

    override fun editProperties(
        response: android.accounts.AccountAuthenticatorResponse?,
        accountType: String?,
    ): Bundle? = null
}

/** The service the system binds to in order to reach the authenticator. */
class MirrorAuthenticatorService : Service() {
    override fun onBind(intent: Intent?): IBinder? = MirrorAuthenticator(this).iBinder
}
