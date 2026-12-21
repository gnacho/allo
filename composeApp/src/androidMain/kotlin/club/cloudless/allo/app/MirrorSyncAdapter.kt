package club.cloudless.allo.app

import android.accounts.Account
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.os.Bundle
import android.os.IBinder
import club.cloudless.allo.core.Mirror
import club.cloudless.allo.data.AndroidPlatform

/**
 * The job Android runs to keep the address book in step with the app.
 *
 * A sync adapter rather than a background worker of this app's own, because
 * the account and its rows are the system's business: it decides when to run
 * this, it shows it in the settings next to everybody else's accounts, and it
 * is what makes "remove the account" mean "and take its contacts away".
 *
 * Reads the app's own database and writes the address book. Nothing goes the
 * other way, which is declared in `contacts_sync.xml` and is not an oversight
 * - see #58 for the write path, which needs a conflict rule before it can
 * exist.
 */
class MirrorSyncAdapter(context: Context) : AbstractThreadedSyncAdapter(context, true) {

    override fun onPerformSync(
        account: Account,
        extras: Bundle,
        authority: String,
        provider: ContentProviderClient,
        result: SyncResult,
    ) {
        val settings = Settings(context)
        // Switched off while a sync was already queued: the account may still
        // be around for a moment, and writing into it then would put rows
        // back that somebody just asked to be rid of.
        if (!settings.mirrorEnabled) return
        runCatching {
            val ocrm = AndroidPlatform.ocrm(context, BuildConfig.ALLOW_HTTP)
            val wanted = ocrm.allVCards().mapNotNull(Mirror::card)
            val plan = Mirror.plan(wanted, ContactsMirror.state(context.contentResolver))
            val written = ContactsMirror.apply(context, plan)
            result.stats.numInserts += plan.add.size.toLong()
            result.stats.numUpdates += plan.update.size.toLong()
            result.stats.numDeletes += plan.remove.size.toLong()
            if (written == 0 && !plan.isEmpty) result.stats.numIoExceptions++
        }.onFailure {
            // Counted as a soft error so Android tries again later rather
            // than giving up on the account.
            result.stats.numIoExceptions++
        }
    }
}

/** The service the system binds to in order to reach the sync adapter. */
class MirrorSyncService : Service() {
    override fun onBind(intent: Intent?): IBinder? = adapter(this).syncAdapterBinder

    private companion object {
        private var instance: MirrorSyncAdapter? = null

        /** One adapter for the process: the system may bind more than once,
         *  and two adapters writing the same rows is the one thing worth
         *  being careful about here. */
        @Synchronized
        fun adapter(context: Context): MirrorSyncAdapter =
            instance ?: MirrorSyncAdapter(context.applicationContext).also { instance = it }
    }
}
