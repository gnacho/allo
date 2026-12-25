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

    /** The weekly digest, which replaces itself rather than stacking up. */
    private const val DIGEST_ID = 2

    const val EXTRA_LOCAL_ID = "club.cloudless.allo.app.LOCAL_ID"
    const val EXTRA_KIND = "club.cloudless.allo.app.KIND"
    const val EXTRA_SCREEN = "club.cloudless.allo.app.SCREEN"
    const val SCREEN_REMINDERS = "reminders"
    const val SCREEN_HOME = "home"

    /** Ids that mean something, and so cannot be handed to a row by accident. */
    private val RESERVED = setOf(SUMMARY_ID, DIGEST_ID, CallWatch.BRIEF_ID, CallWatch.RECORD_ID)

    /** Stable per row, so re-announcing replaces instead of piling up. */
    fun idOf(localId: String): Int = localId.hashCode().let { if (it in RESERVED) it + RESERVED.size else it }

    /** Whether anything posted would actually be seen. */
    fun allowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /**
     * @param urgent for things that are only any use while they are happening:
     *   a briefing about whoever is ringing right now is worth a banner, a
     *   reminder about next Tuesday is not.
     */
    fun channel(context: Context, name: String, description: String, id: String = CHANNEL, urgent: Boolean = false) {
        val importance =
            if (urgent) NotificationManagerCompat.IMPORTANCE_HIGH else NotificationManagerCompat.IMPORTANCE_DEFAULT
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(id, importance)
                .setName(name)
                .setDescription(description)
                .build(),
        )
    }

    /** Something to read, with nothing to do about it. */
    fun plain(context: Context, id: Int, channel: String, title: String, text: String) {
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, id,
                    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    /** Something with one thing to do about it, which [intent] does. */
    fun offer(context: Context, id: Int, channel: String, title: String, text: String, action: String, intent: Intent) {
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .addAction(
                R.drawable.ic_notification, action,
                PendingIntent.getBroadcast(
                    context, id, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    /**
     * @param done the label for the one-tap action, or null for things that
     *   cannot be finished - nobody "completes" a birthday.
     * @param later the label for putting it off until tomorrow, or null when
     *   that is not on offer. Two actions is the most a notification shows
     *   without being collapsed, which is exactly how many there are.
     */
    fun post(
        context: Context,
        localId: String,
        kind: Kind,
        title: String,
        text: String,
        done: String?,
        later: String? = null,
    ) {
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
        if (later != null) {
            val putOff = Intent(context, SnoozeReceiver::class.java)
                .putExtra(EXTRA_LOCAL_ID, localId)
            builder.addAction(
                R.drawable.ic_notification, later,
                PendingIntent.getBroadcast(
                    // The same request code as the action above is safe: a
                    // PendingIntent is told apart by its target as well, and
                    // these two go to different receivers. Adding one to it
                    // would be the risky version - it could land on another
                    // row's id, and then one reminder's button would put off
                    // a different reminder.
                    context, idOf(localId), putOff,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        runCatching { NotificationManagerCompat.from(context).notify(idOf(localId), builder.build()) }
    }

    /**
     * The weekly digest: who has gone quiet, as one notification.
     *
     * Its own id, so a week's digest replaces the last one instead of piling
     * up, and deliberately not part of the reminders group: a reminder is a
     * thing to do today and this is not, and sweeping it away with "mark all
     * done" would be wrong in both directions.
     *
     * No action buttons. There is nothing to tick off - the only thing that
     * clears somebody from this list is having spoken to them - so a button
     * could only ever lie about what it did.
     */
    fun digest(context: Context, title: String, lines: List<String>) {
        val style = NotificationCompat.InboxStyle()
        lines.forEach(style::addLine)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setStyle(style)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, DIGEST_ID,
                    Intent(context, MainActivity::class.java)
                        .setAction(Intent.ACTION_MAIN)
                        .putExtra(EXTRA_SCREEN, SCREEN_HOME),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(DIGEST_ID, notification) }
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
                // Dealt with, so how many times it was put off stops being
                // true of it: a repeating reminder put off three times this
                // month arrives next month able to be put off again.
                Settings(context.applicationContext).let { it.snoozed = it.snoozed.forget(localId) }
                NotificationManagerCompat.from(context).cancel(Notifications.idOf(localId))
                // Done from the shade, with the app closed: the widget would
                // otherwise go on listing it until midnight (#335).
                TodayWidgets.changed(context)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * "Not now." The reminder goes quiet until tomorrow morning and nothing else
 * about it changes: it is not done, its schedule has not moved, and the server
 * is never told, because none of this is a fact about the person it concerns.
 *
 * It writes a preference rather than a row, so there is nothing to sync and
 * nothing to fail - which also means it works with no account at all.
 */
class SnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val localId = intent.getStringExtra(Notifications.EXTRA_LOCAL_ID) ?: return
        val app = context.applicationContext
        // The notification goes at once: a button that stays lit while a
        // database opens looks like it did not work, and gets pressed twice.
        NotificationManagerCompat.from(app).cancel(Notifications.idOf(localId))
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Which day it is comes from the same place the reminder's own
                // dates do, so putting something off near midnight agrees with
                // when the app thinks it is due.
                val today = AndroidPlatform.ocrm(app, BuildConfig.ALLOW_HTTP).today().toEpochDay()
                val settings = Settings(app)
                settings.snoozed = settings.snoozed.putOff(localId, today)
            } finally {
                pending.finish()
            }
        }
    }
}
