package club.cloudless.allo.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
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
        val r = ocrm.syncNow()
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
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("allo-sync", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
