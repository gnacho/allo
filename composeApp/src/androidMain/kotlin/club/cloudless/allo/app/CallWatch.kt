package club.cloudless.allo.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CallLog
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Calls
import club.cloudless.allo.core.Formats
import club.cloudless.allo.core.Kind
import club.cloudless.allo.data.AndroidPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

/**
 * The part of this app that only a phone can do: knowing who is ringing.
 *
 * Two moments, both of them a notification and nothing more. An overlay over
 * the incoming call screen would need a permission that is hard to justify and
 * easy to abuse, and a full screen of this app on top of a ringing phone is
 * not what somebody wants while they are deciding whether to answer.
 *
 * - **While it rings**: who it is according to the cards here, when you last
 *   spoke, and whether anything about them is due. That is the briefing.
 * - **After it ends**: an offer to write the call down, which is one tap
 *   instead of a form filled in from memory later - the moment at which
 *   somebody stops bothering.
 *
 * Nothing happens for a number that is not already somebody's, and nothing is
 * stored until it is tapped. The decisions are all in `core/Calls.kt`, which
 * is where they are tested.
 */
object CallWatch {
    const val CHANNEL = "calls"

    /** Fixed, because there is only ever one call to talk about at a time. */
    const val BRIEF_ID = 2
    const val RECORD_ID = 3

    const val EXTRA_NUMBER = "club.cloudless.allo.app.NUMBER"
    const val EXTRA_AT = "club.cloudless.allo.app.AT"
    const val EXTRA_SECONDS = "club.cloudless.allo.app.SECONDS"
    const val EXTRA_UID = "club.cloudless.allo.app.UID"

    fun allowed(context: Context): Boolean = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * `READ_CALL_LOG` is not only for reading the log afterwards: since
     * Android 9 it is what the number in the ringing broadcast is gated on, so
     * without it the briefing would know a call is happening and not who from.
     */
    val PERMISSIONS = arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)

    /** The last call the log holds, or null while it has not been written yet. */
    fun lastCall(context: Context): Calls.Call? {
        if (!allowed(context)) return null
        val cursor = runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DURATION, CallLog.Calls.DATE),
                // No LIMIT: the call log rejects one in the sort order with
                // "Invalid token LIMIT", because the provider parses it
                // strictly. Measured, not guessed - it is a silent null
                // otherwise. Only the first row is read regardless.
                null, null, "${CallLog.Calls.DATE} DESC",
            )
        }.getOrNull() ?: return null
        return cursor.use {
            if (!it.moveToFirst()) return@use null
            Calls.Call(
                number = it.getString(0).orEmpty(),
                direction = when (it.getInt(1)) {
                    CallLog.Calls.OUTGOING_TYPE -> Calls.Direction.OUTGOING
                    CallLog.Calls.INCOMING_TYPE -> Calls.Direction.INCOMING
                    else -> Calls.Direction.MISSED
                },
                seconds = it.getLong(2),
                // The log is in milliseconds and everything here is in seconds.
                at = it.getLong(3) / 1000,
            )
        }
    }
}

/**
 * The system saying the phone changed state. Registered in the manifest rather
 * than while the app is open, because the app being open is exactly when this
 * is not needed.
 */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "android.intent.action.PHONE_STATE") return
        val app = context.applicationContext
        // Switched off, or never allowed: the receiver stays declared and does
        // nothing, which is cheaper than an app that asks at install time.
        if (!Settings(app).callsEnabled || !CallWatch.allowed(app)) return
        val state = intent.getStringExtra("state")
        val number = intent.getStringExtra("incoming_number").orEmpty()
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (state) {
                    "RINGING" -> brief(app, number)
                    "IDLE" -> {
                        NotificationManagerCompat.from(app).cancel(CallWatch.BRIEF_ID)
                        offerToRecord(app)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    /** Who is this, and what do I already know about them. */
    private suspend fun brief(context: Context, number: String) {
        val ocrm = AndroidPlatform.ocrm(context, BuildConfig.ALLOW_HTTP)
        val uids = Calls.candidates(number, ocrm.cardsForCalls())
        if (uids.isEmpty()) return
        // A number two people share. Which of them is calling cannot be known
        // from the number, and that is the reason to say something rather than
        // the reason to stay quiet: a dialer shows one name or none, and this
        // is the one case where the number itself answers nothing. Measured
        // before this, with two cards carrying one landline: the phone rang
        // with no notification at all, while the same call from the same
        // number posted the full briefing when only one card had it (#240).
        //
        // Their rows are deliberately left out. A note or a debt belongs to one
        // of them and this cannot say which, so the names are the whole of it;
        // the count is there because a long title is cut off and two names cut
        // short read as one.
        if (uids.size > 1) {
            Notifications.channel(
                context,
                getString(Res.string.calls_channel_name),
                getString(Res.string.calls_channel_desc),
                CallWatch.CHANNEL,
                urgent = true,
            )
            Notifications.plain(
                context, CallWatch.BRIEF_ID, CallWatch.CHANNEL,
                title = uids.map { ocrm.nameAnywhere(it) }.sorted().joinToString(" · "),
                text = getPluralString(Res.plurals.call_brief_several, uids.size, uids.size),
            )
            return
        }
        val uid = uids.single()
        // Their card as well as their rows: a birthday that only ever existed
        // on the card is still a thing due today while the phone is ringing.
        //
        // Asked as one question across every book, because a ringing phone has
        // no open book. Three separate scoped answers is how a call from
        // somebody in the account came back with nothing on a phone sitting on
        // its own book, while this very function could print their name. #123
        val known = ocrm.knownAnywhere(uid) ?: return
        val brief = Calls.brief(known.items, known.person, ocrm.today(), ocrm.zone)
        // Nothing to say but the name. Whether that is noise depends on a
        // screen this app does not own: the mirror writes these people into
        // the phone's address book, and where it has, the dialer is already
        // showing the name and this would be a second copy of it.
        //
        // Where it has not - and it is off until it is asked for, deliberately,
        // because it is the one setting that changes what other apps see - the
        // dialer has the number and nothing else, and so does the person
        // holding the phone. Measured: a card with a number and no rows, mirror
        // off, rang with no notification at all while the app could have said
        // her name. The setting is called "Tell me who is ringing" (#242).
        //
        // Asked of the account rather than of the setting, because the account
        // is what owns those rows: remove it and the system takes them with it,
        // whatever the setting says.
        if (!Calls.worthBriefing(brief, dialerShowsName = MirrorAccount.exists(context))) return
        // The language's own decimal mark and grouping, read from the system
        // rather than from a composition: there is none here, and `formats()`
        // needs one. Same answer, since `Locale.current` is this.
        val style = java.util.Locale.getDefault().let { Formats.styleOf(it.language, it.country) }
        // Facts before summaries, which is deliberate (#206, #208). On a line
        // this long most of it is cut off, and a note or a debt is a thing
        // somebody said or owes; when you last spoke and how many things are
        // due are counts of other things. The dialer is already showing the
        // name, so none of this is spent repeating it.
        val lines = listOfNotNull(brief.note) + brief.debts.map { d ->
            // Which way it goes and how much. The direction is never left to
            // be guessed: owing and being owed are opposite facts, and getting
            // that backwards on a lock screen is worse than saying nothing.
            getString(
                if (d.theyOwe) Res.string.debt_they_owe else Res.string.debt_i_owe,
            ).let { who ->
                val amount = Formats.money(d.minor, d.currency, style)
                if (amount.isBlank()) who else getString(Res.string.call_brief_debt, who, amount)
            }
        } + listOfNotNull(
            brief.daysSinceLast?.let { days ->
                if (days <= 0) {
                    getString(Res.string.call_brief_today)
                } else {
                    getPluralString(Res.plurals.date_days_ago, days.toInt(), days.toInt())
                }
            },
            brief.lastSummary,
            brief.due.takeIf { it > 0 }?.let { getPluralString(Res.plurals.notify_summary, it, it) },
        ) + brief.coming.map { c ->
            // An open task is named rather than counted: a number would say
            // the same as the one above it and mean something else.
            when (val days = c.days) {
                null -> c.label
                else -> getString(
                    Res.string.call_brief_coming,
                    c.label,
                    when (days) {
                        0L -> getString(Res.string.date_today)
                        1L -> getString(Res.string.date_tomorrow)
                        else -> getPluralString(Res.plurals.date_in_days, days.toInt(), days.toInt())
                    },
                )
            }
        }
        Notifications.channel(
            context,
            getString(Res.string.calls_channel_name),
            getString(Res.string.calls_channel_desc),
            CallWatch.CHANNEL,
            urgent = true,
        )
        Notifications.plain(
            context, CallWatch.BRIEF_ID, CallWatch.CHANNEL,
            title = ocrm.nameAnywhere(uid),
            // The name on its own still needs a second line, and saying there
            // is nothing yet is both true and the invitation to write
            // something - the same words the weekly digest uses for somebody
            // who has never been written about.
            text = lines.joinToString(" · ").ifEmpty { getString(Res.string.call_brief_nothing_yet) },
        )
    }

    /** It is over: offer to write down what just happened. */
    private suspend fun offerToRecord(context: Context) {
        // The log is written around the same time this broadcast arrives, not
        // before it, so the first read usually finds the call before last.
        // Measured on a device: the row appears within a second.
        val before = Settings(context).lastCallAt
        var call: Calls.Call? = null
        // Eight tries rather than `repeat`, which cannot be broken out of: the
        // first version kept polling after it had an answer, which worked and
        // was still wrong.
        var tries = 0
        while (call == null && tries < 8) {
            call = CallWatch.lastCall(context)?.takeIf { it.at > before }
            if (call == null) delay(500)
            tries++
        }
        val fresh = call ?: return
        Settings(context).lastCallAt = fresh.at
        if (!Calls.worthRecording(fresh)) return
        val ocrm = AndroidPlatform.ocrm(context, BuildConfig.ALLOW_HTTP)
        val uid = Calls.match(fresh.number, ocrm.cardsForCalls()) ?: return
        Notifications.channel(
            context,
            getString(Res.string.calls_channel_name),
            getString(Res.string.calls_channel_desc),
            CallWatch.CHANNEL,
            urgent = true,
        )
        Notifications.offer(
            context,
            id = CallWatch.RECORD_ID,
            channel = CallWatch.CHANNEL,
            title = getString(Res.string.call_record_title),
            text = listOf(
                ocrm.nameAnywhere(uid),
                howLong(fresh.seconds),
            ).joinToString(" · "),
            action = getString(Res.string.call_record_action),
            intent = Intent(context, RecordCallReceiver::class.java)
                .putExtra(CallWatch.EXTRA_UID, uid)
                .putExtra(CallWatch.EXTRA_NUMBER, fresh.number)
                .putExtra(CallWatch.EXTRA_AT, fresh.at)
                .putExtra(CallWatch.EXTRA_SECONDS, fresh.seconds)
                .putExtra(Notifications.EXTRA_KIND, if (fresh.direction == Calls.Direction.INCOMING) "in" else "out"),
        )
    }
}

/**
 * The tap. Writes the interaction the ordinary way - the same call the form
 * makes, queued for the ordinary sync - so it works offline and with no
 * account, and so there is only one way into the database.
 */
class RecordCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uid = intent.getStringExtra(CallWatch.EXTRA_UID) ?: return
        val app = context.applicationContext
        NotificationManagerCompat.from(app).cancel(CallWatch.RECORD_ID)
        val call = Calls.Call(
            number = intent.getStringExtra(CallWatch.EXTRA_NUMBER).orEmpty(),
            direction = if (intent.getStringExtra(Notifications.EXTRA_KIND) == "in") {
                Calls.Direction.INCOMING
            } else {
                Calls.Direction.OUTGOING
            },
            seconds = intent.getLongExtra(CallWatch.EXTRA_SECONDS, 0),
            at = intent.getLongExtra(CallWatch.EXTRA_AT, 0),
        )
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val summary = getString(
                    if (call.direction == Calls.Direction.INCOMING) {
                        Res.string.call_summary_in
                    } else {
                        Res.string.call_summary_out
                    },
                )
                val ocrm = AndroidPlatform.ocrm(app, BuildConfig.ALLOW_HTTP)
                // In their book, wherever that is: a row filed in the open
                // book about a card in another one is an orphan. Without
                // opening it, because nobody is watching - a phone ringing is
                // not a reason to move the app somewhere else. #123
                val who = ocrm.personAnywhere(uid) ?: return@launch
                ocrm.addAbout(
                    who, Kind.ACTIVITY,
                    Calls.record(call, summary, howLong(call.seconds)),
                    openTheirBook = false,
                )
                // A call is what ends a silence, so this is the change the
                // widget's people are most likely to be waiting for (#335).
                TodayWidgets.changed(app)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * How long the call was, in the unit somebody would use for it. Eight seconds
 * rounded up to "1 minute" is a small lie, and the one being written into a
 * record of a conversation with a person.
 */
private suspend fun howLong(seconds: Long): String =
    if (seconds < 60) {
        getPluralString(Res.plurals.call_seconds, seconds.toInt(), seconds.toInt())
    } else {
        ((seconds + 30) / 60).toInt().let { getPluralString(Res.plurals.call_minutes, it, it) }
    }
