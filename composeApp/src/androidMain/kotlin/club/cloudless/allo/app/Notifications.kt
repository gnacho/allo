package club.cloudless.allo.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.jsonObj
import club.cloudless.allo.data.AndroidPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Reminders on the phone itself, which is where a reminder is of any use.
 *
 * One notification per thing, so each can be dealt with on the spot, plus a
 * summary line that Android shows when they stack up. The wording is passed
 * in already translated: this file knows about Android, not about language.
 */
object Notifications {
    const val CHANNEL = "due"
    private const val GROUP = "club.cloudless.allo.app.DUE"
    private const val SUMMARY_ID = 1

    const val EXTRA_LOCAL_ID = "club.cloudless.allo.app.LOCAL_ID"
    const val EXTRA_KIND = "club.cloudless.allo.app.KIND"
    const val EXTRA_SCREEN = "club.cloudless.allo.app.SCREEN"
    const val SCREEN_REMINDERS = "reminders"

    /** Stable per row, so re-announcing replaces instead of piling up. */
    fun idOf(localId: String): Int = localId.hashCode().let { if (it == SUMMARY_ID) it + 1 else it }

    /** Whether anything posted would actually be seen. */
    fun allowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun channel(context: Context, name: String, description: String) {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(name)
                .setDescription(description)
                .build(),
        )
    }

    /**
     * @param done the label for the one-tap action, or null for things that
     *   cannot be finished - nobody "completes" a birthday.
     */
    fun post(context: Context, localId: String, kind: Kind, title: String, text: String, done: String?) {
        val open = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .putExtra(EXTRA_SCREEN, SCREEN_REMINDERS)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setGroup(GROUP)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, idOf(localId), open,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        if (done != null) {
            val finish = Intent(context, DoneReceiver::class.java)
                .putExtra(EXTRA_LOCAL_ID, localId)
                .putExtra(EXTRA_KIND, kind.wire)
            builder.addAction(
                R.drawable.ic_notification, done,
                PendingIntent.getBroadcast(
                    context, idOf(localId), finish,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        runCatching { NotificationManagerCompat.from(context).notify(idOf(localId), builder.build()) }
    }

    /** The line shown when several are collapsed together. */
    fun summary(context: Context, title: String, lines: List<String>) {
        val style = NotificationCompat.InboxStyle().setSummaryText(title)
        lines.forEach(style::addLine)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setStyle(style)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, SUMMARY_ID,
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_MAIN)
                        .putExtra(EXTRA_SCREEN, SCREEN_REMINDERS),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(SUMMARY_ID, notification) }
    }
}

/**
 * The action on the notification. Finishing a reminder from the shade is the
 * difference between being told and being done: making somebody open the app
 * to tick a box they already read is how reminders end up ignored.
 *
 * The write is the same one the screens make, queued for the ordinary sync, so
 * it works with no network and with no account at all.
 */
class DoneReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val localId = intent.getStringExtra(Notifications.EXTRA_LOCAL_ID) ?: return
        val kind = intent.getStringExtra(Notifications.EXTRA_KIND)?.let(Kind::fromWire) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val ocrm = AndroidPlatform.ocrm(context.applicationContext, BuildConfig.ALLOW_HTTP)
                when (kind) {
                    // A repeating reminder moves to its next occurrence rather
                    // than disappearing, which is what `dismiss` already does.
                    Kind.REMINDER -> ocrm.dismiss(localId)
                    Kind.TASK -> ocrm.edit(localId, jsonObj("completed" to true))
                    else -> {}
                }
                NotificationManagerCompat.from(context).cancel(Notifications.idOf(localId))
            } finally {
                pending.finish()
            }
        }
    }
}
