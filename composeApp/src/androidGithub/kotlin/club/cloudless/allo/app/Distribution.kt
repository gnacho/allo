package club.cloudless.allo.app

import android.content.Context

/**
 * The GitHub build updates itself (#333): nothing else tells somebody who
 * installed an APK by hand that a newer one is out. The F-Droid build has its
 * own version of this function, and it answers null (#341).
 */
fun appUpdater(context: Context): Updater? = ApkUpdater(context, BuildConfig.VERSION_NAME)
