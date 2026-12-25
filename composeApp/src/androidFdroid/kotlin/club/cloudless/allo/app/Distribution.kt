package club.cloudless.allo.app

import android.content.Context

/**
 * No updater in the F-Droid build (#341). F-Droid is the updater there, it
 * signs what it ships with its own key, so an APK from GitHub would be refused
 * over it anyway, and its inclusion policy does not want an app fetching
 * executables behind its back. Null hides the "Check for updates" row, as it
 * does on the desktop.
 */
fun appUpdater(context: Context): Updater? = null
