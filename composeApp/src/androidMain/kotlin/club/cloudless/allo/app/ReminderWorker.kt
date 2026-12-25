package club.cloudless.allo.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Kind
import club.cloudless.allo.core.Notify
import club.cloudless.allo.core.Snooze
import club.cloudless.allo.data.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Says once a day what is due, and then books tomorrow's run.
 *
 * A one-off that re-enqueues itself rather than a periodic job, because a
 * periodic job cannot be aimed at a time of day: WorkManager would fire it
 * whenever its 24-hour window came round, which for a morning reminder is the
 * wrong thing. Android still decides the exact minute, which is fine for a
 * reminder and is why nothing here is sold as an alarm.
 *
 * No network constraint: what is due is worked out from local rows, so this
 * is exactly as useful on a phone that has never seen a server.
 */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val settings = Settings(applicationContext)
        // Switched off: the switch itself cancels the chain, so this run is a
        // leftover and must not book another one.
        if (!settings.notifyEnabled) return Result.success()
        if (!Notifications.allowed(applicationContext)) {
            // Wanted, but silenced from outside. Tomorrow is still booked: the
            // permission may be granted by then, and dropping the chain would
            // mean never looking again.
            schedule(applicationContext, settings)
            return Result.success()
        }

        val ocrm = AndroidPlatform.ocrm(applicationContext, BuildConfig.ALLOW_HTTP)
        val today = ocrm.today().toEpochDay()
        val all = withContext(Dispatchers.IO) { ocrm.dueToday() }

        // Things put off yesterday are not announced again until the morning
        // they were promised for. The filter is here rather than in `dueToday`
        // on purpose: the lists inside the app go on showing everything that
        // is due, because somebody who opened the app is already looking.
        val snoozed = settings.snoozed
        val due = all.filter { !snoozed.hidden(it.localId, today) }
        settings.snoozed = snoozed.pruned(today, all.map { it.localId }.toSet())

        // One announcement per thing per day. Without this, every run after the
        // first would buzz the phone again for the same overdue reminder.
        val already = if (settings.notifiedDay == today) settings.notifiedIds else emptySet()
        val fresh = due.filter { it.localId !in already }

        if (fresh.isNotEmpty()) {
            Notifications.channel(
                applicationContext,
                getString(Res.string.notify_channel_name),
                getString(Res.string.notify_channel_desc),
            )
            val lines = mutableListOf<String>()
            for (d in fresh) {
                val who = withContext(Dispatchers.IO) { ocrm.nameAnywhere(d.contact) }
                val title = title(d, who)
                Notifications.post(
                    applicationContext, d.localId, d.kind, title, detail(d, who),
                    done = if (d.kind == Kind.DATE) null else getString(Res.string.notify_action_done),
                    // A date cannot be put off - tomorrow it is not their
                    // birthday any more - and neither can something that has
                    // already been put off as often as the app will take.
                    later = if (d.kind == Kind.DATE || !snoozed.canPutOff(d.localId)) {
                        null
                    } else {
                        getString(Res.string.notify_action_later)
                    },
                )
                lines += title
            }
            if (due.size > 1) {
                Notifications.summary(
                    applicationContext,
                    getPluralString(Res.plurals.notify_summary, due.size, due.size),
                    lines,
                )
            }
        }

        settings.notifiedDay = today
        settings.notifiedIds = already + fresh.map { it.localId }
        digest(ocrm, settings)
        schedule(applicationContext, settings)
        return Result.success()
    }

    /**
     * Once a week: who has gone quiet for longer than the rhythm they were
     * given.
     *
     * Separate from everything above, and not only in code. What is due today
     * is a list of things to do; this is a list of people, and it is sent as
     * one notification rather than one each, on a day that was chosen, saying
     * how many. The whole argument for doing it this way is in
     * [Notify.digestDue]: somebody past their rhythm is past it again
     * tomorrow, so announcing it like a reminder would be the same
     * notification every morning until it got switched off - taking the
     * reminders with it.
     *
     * The day is recorded whether or not anything was sent, so a quiet week
     * does not leave the "a week has gone by" rule firing on the Monday.
     */
    private suspend fun digest(ocrm: club.cloudless.allo.data.Ocrm, settings: Settings) {
        if (!Notify.digestDue(ocrm.today(), settings.digestWeekday, settings.digestSentDay)) return
        settings.digestSentDay = ocrm.today().toEpochDay()
        val quiet = withContext(Dispatchers.IO) { ocrm.overduePeople() }
        // Nothing to say is said by saying nothing. A weekly "all caught up"
        // would be a notification somebody can do nothing with, every week,
        // which is how the useful ones stop being read.
        if (quiet.isEmpty()) return
        Notifications.channel(
            applicationContext,
            getString(Res.string.notify_channel_name),
            getString(Res.string.notify_channel_desc),
        )
        Notifications.digest(
            applicationContext,
            getPluralString(Res.plurals.notify_digest_title, quiet.size, quiet.size),
            quiet.map { s ->
                val name = s.person.name.ifBlank { getString(Res.string.person_unnamed) }
                val days = s.days
                if (days == null) {
                    getString(Res.string.notify_digest_never, name)
                } else {
                    "$name · " + getPluralString(Res.plurals.date_days_ago, days.toInt(), days.toInt())
                }
            },
        )
    }

    /** What the person reads first: their own words for the thing. */
    private suspend fun title(d: Notify.Due, who: String): String =
        d.label.ifBlank { who }.ifBlank { getString(Res.string.notify_channel_name) }

    /** The second line: what kind of thing it is, who it is about, how late. */
    private suspend fun detail(d: Notify.Due, who: String): String {
        val kind = when (d.kind) {
            Kind.REMINDER -> getString(Res.string.kind_reminder)
            Kind.TASK -> getString(Res.string.kind_task)
            else -> dateKind(d.dateKind)
        }
        val late = if (d.days < 0) getPluralString(Res.plurals.date_days_ago, (-d.days).toInt(), (-d.days).toInt()) else null
        // The label already said the thing, so the name is only repeated here
        // when it adds something.
        val about = who.takeIf { it.isNotBlank() && it != d.label }
        return listOfNotNull(kind, about, late).joinToString(" · ")
    }

    private suspend fun dateKind(wire: String?): String = when (wire) {
        "anniversary" -> getString(Res.string.date_kind_anniversary)
        "deceased" -> getString(Res.string.date_kind_deceased)
        "custom" -> getString(Res.string.date_kind_other)
        else -> getString(Res.string.date_kind_birthday)
    }

    companion object {
        private const val NAME = "allo-due"

        /** Books the next run for the chosen hour, tomorrow if today's has gone. */
        fun schedule(context: Context, settings: Settings = Settings(context)) {
            val now = Calendar.getInstance()
            val minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            val request = OneTimeWorkRequestBuilder<ReminderWorker>()
                .setInitialDelay(Notify.minutesUntil(settings.notifyHour, minuteOfDay), TimeUnit.MINUTES)
                .build()
            // REPLACE, not KEEP: changing the hour in settings has to move the
            // run that is already booked, or the change would take a day to
            // appear and look broken.
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}

/**
 * The phone's own settings: what it was told to do and what it has already
 * said. Not in the database, which holds what the server and the phone agree
 * on - "I already buzzed about this today" is neither, and belongs to this
 * phone alone.
 */
class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("allo.settings", Context.MODE_PRIVATE)

    var notifyEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    var notifyHour: Int
        get() = prefs.getInt(KEY_HOUR, 9)
        set(v) = prefs.edit().putInt(KEY_HOUR, v.coerceIn(0, 23)).apply()

    /**
     * Whether the app's people are written into the phone's address book.
     *
     * Off until asked for, and asked for in words rather than inferred from
     * the permission: writing into somebody's address book is the one thing
     * this app does that other apps can see, and it should never be a thing
     * that just started happening.
     */
    var mirrorEnabled: Boolean
        get() = prefs.getBoolean(KEY_MIRROR, false)
        set(v) = prefs.edit().putBoolean(KEY_MIRROR, v).apply()

    /**
     * The day of the week the digest goes out, 1 Monday to 7 Sunday.
     *
     * Sunday by default: it is the day somebody is most likely to be able to
     * do something about the answer, and a weekday morning is when a list of
     * people to call is least welcome.
     */
    var digestWeekday: Int
        get() = prefs.getInt(KEY_DIGEST_DAY, 7)
        set(v) = prefs.edit().putInt(KEY_DIGEST_DAY, v.coerceIn(1, 7)).apply()

    /** The day the last digest went out, or null if none ever has. */
    var digestSentDay: Long?
        get() = prefs.getLong(KEY_DIGEST_SENT, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }
        set(v) = prefs.edit().putLong(KEY_DIGEST_SENT, v ?: Long.MIN_VALUE).apply()

    /** Whether the system permission has been asked for, so it is asked once. */
    var notifyAsked: Boolean
        get() = prefs.getBoolean(KEY_ASKED, false)
        set(v) = prefs.edit().putBoolean(KEY_ASKED, v).apply()

    var notifiedDay: Long
        get() = prefs.getLong(KEY_DAY, Long.MIN_VALUE)
        set(v) = prefs.edit().putLong(KEY_DAY, v).apply()

    var notifiedIds: Set<String>
        get() = prefs.getStringSet(KEY_IDS, emptySet()).orEmpty()
        set(v) = prefs.edit().putStringSet(KEY_IDS, v).apply()

    /**
     * Whether the app asks for a fingerprint or PIN before showing anything.
     *
     * Here as well as behind the activity's switch because the home-screen
     * widget (#335) has to know, and it has no activity to ask: while this is
     * on, the widget says the app is locked and nothing else.
     */
    var lockEnabled: Boolean
        get() = prefs.getBoolean(KEY_LOCK, false)
        set(v) = prefs.edit().putBoolean(KEY_LOCK, v).apply()

    /** Whether the phone's own calls are watched at all. Off until asked for. */
    var callsEnabled: Boolean
        get() = prefs.getBoolean(KEY_CALLS, false)
        set(v) = prefs.edit().putBoolean(KEY_CALLS, v).apply()

    /**
     * The last call already dealt with, so hanging up twice does not offer the
     * same call twice, and so a phone that was rung before this was switched
     * on does not get asked about its history.
     */
    var lastCallAt: Long
        get() = prefs.getLong(KEY_LAST_CALL, 0)
        set(v) = prefs.edit().putLong(KEY_LAST_CALL, v).apply()
    /**
     * What has been put off until tomorrow. Here rather than in the database
     * for the same reason as the line above: "not this morning" is a thing
     * this phone was told, not a thing the server and the phone agree on.
     */
    var snoozed: Snooze.State
        get() = Snooze.decode(prefs.getStringSet(KEY_SNOOZED, emptySet()).orEmpty())
        set(v) = prefs.edit().putStringSet(KEY_SNOOZED, Snooze.encode(v)).apply()

    private companion object {
        const val KEY_ENABLED = "notify"
        const val KEY_HOUR = "notify_hour"
        const val KEY_ASKED = "notify_asked"
        const val KEY_DAY = "notified_day"
        const val KEY_IDS = "notified_ids"
        const val KEY_SNOOZED = "snoozed"
        const val KEY_MIRROR = "mirror_contacts"
        const val KEY_DIGEST_DAY = "digest_weekday"
        const val KEY_DIGEST_SENT = "digest_sent_day"
        const val KEY_CALLS = "calls"
        const val KEY_LOCK = "lock"
        const val KEY_LAST_CALL = "last_call_at"
    }
}
