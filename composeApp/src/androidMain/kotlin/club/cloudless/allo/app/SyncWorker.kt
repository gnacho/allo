package club.cloudless.allo.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import club.cloudless.allo.data.AndroidPlatform
import java.util.concurrent.TimeUnit

/**
 * Background sync every hour or so, only with a network. Android decides the
 * exact moment; opening the app or "Sincronizar ahora" does it at once.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ocrm = AndroidPlatform.ocrm(applicationContext, BuildConfig.ALLOW_HTTP)
        if (ocrm.connection.value == null) return Result.success()
        val before = ocrm.version.value
        val r = ocrm.syncNow()
        // Rows may have arrived from another device, and nobody may be in the
        // app to see them: the widget is the screen that is on (#335).
        if (ocrm.version.value != before) TodayWidgets.changed(applicationContext)
        // Cards may have arrived, so the address book may be out of date.
        // Asked for rather than done here: the mirror is the sync adapter's
        // job, and the system is better than this worker at deciding when.
        if (r.error == null && !r.offline) MirrorAccount.syncNow(applicationContext)
        return when {
            r.error == "unauthorized" -> Result.failure() // needs the person: no point retrying
            r.offline || r.error != null -> Result.retry()
            else -> Result.success()
        }
    }

    companion object {
        /**
         * One sync, held by the system until there is a network (#310).
         *
         * What the sync screen has been promising: "Changes are saved here
         * and sent once you're back online". Measured before this, with a
         * contact made in airplane mode and the network then turned back on:
         * eleven minutes, zero requests, still unsent. The periodic worker's
         * job was waiting on `TIMING_DELAY` with `CONNECTIVITY` already
         * satisfied, so what it was waiting for was its hourly turn.
         *
         * `KEEP`, so a dozen edits made on a train enqueue one request and
         * not a dozen: the sync sends everything that is waiting anyway.
         */
        fun whenOnline(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("allo-sync-online", ExistingWorkPolicy.KEEP, request)
        }

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("allo-sync", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
