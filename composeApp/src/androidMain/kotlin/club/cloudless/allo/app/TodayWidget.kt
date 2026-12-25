package club.cloudless.allo.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import club.cloudless.allo.app.resources.*
import club.cloudless.allo.core.Feed
import club.cloudless.allo.core.Notify
import club.cloudless.allo.core.Widget
import club.cloudless.allo.data.AndroidPlatform
import club.cloudless.allo.data.Ocrm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import java.util.Calendar
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Today" on the home screen (#335): who has gone quiet past their rhythm, and
 * what is coming up this week.
 *
 * The rhythm only helps on the weeks the app is not opened, and until this the
 * only way to see it without opening the app was the weekly digest. What is
 * listed is [Feed.attention], the home screen's own list, through
 * [Widget.view]; nothing here decides who belongs on it.
 *
 * A plain [AppWidgetProvider] with [RemoteViews] rather than Glance. Glance
 * would bring `androidx.glance` and its own Compose runtime into an APK that
 * already carries Compose Multiplatform, for a widget that is a heading and a
 * few lines of text: nothing in it needs more than a `TextView`, and every
 * launcher since Android 1.5 knows how to draw one.
 *
 * Read-only, as the digest is: tapping it opens the app on the home screen,
 * behind the app's lock like any other way in, and no button on it can claim
 * to have done something.
 */
class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // Before the redraw, and on every update rather than only in
        // onEnabled: a widget restored by the launcher after a reinstall gets
        // updates without ever being "enabled" again. KEEP makes the repeats
        // free. It is also what keeps WorkManager from switching its own
        // receiver off between jobs - a component change that would broadcast
        // another update to every widget, and loop.
        TodayWidgets.daily(context)
        redraw(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        // Resized: how many rows fit has changed.
        redraw(context)
    }

    override fun onEnabled(context: Context) = TodayWidgets.daily(context)

    override fun onDisabled(context: Context) = TodayWidgets.stop(context)

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            // The words are the phone's language, and "tomorrow" is the
            // phone's clock: either changing makes what is on the widget wrong
            // until the next redraw, which could be a day away.
            Intent.ACTION_LOCALE_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> redraw(context)
        }
    }

    /** Off the main thread: drawing reads the database. */
    private fun redraw(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                TodayWidgets.draw(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Redraws the widgets, for the worker that is booked once a day and after a change. */
class TodayWidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        TodayWidgets.draw(applicationContext)
        return Result.success()
    }
}

object TodayWidgets {
    private const val DAILY = "allo-widget-daily"
    private const val SOON = "allo-widget-soon"
    private const val OPEN_REQUEST = 335

    private fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, TodayWidget::class.java))

    /**
     * Something the widget shows may have changed: redraw it shortly.
     *
     * Through WorkManager rather than at once, so that the redraw survives the
     * process going away straight after - which is what a notification button
     * or a background sync does - and so that a sync that writes a hundred
     * rows asks for one redraw: REPLACE keeps only the last request.
     *
     * Nothing at all when there is no widget, which is most phones.
     */
    fun changed(context: Context) {
        val app = context.applicationContext
        if (ids(app).isEmpty()) return
        val request = OneTimeWorkRequestBuilder<TodayWidgetWorker>()
            .setInitialDelay(1, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Once a day, just after midnight, when "tomorrow" becomes "today" and
     * every silence is a day longer - even on a day nothing was written.
     *
     * Periodic rather than re-booking itself as the reminder worker does: the
     * minute does not matter here, only that it happens, and a periodic job
     * carries on after a reboot with nothing having to book it again.
     */
    fun daily(context: Context) {
        val now = Calendar.getInstance()
        val minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val request = PeriodicWorkRequestBuilder<TodayWidgetWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(Notify.minutesUntil(0, minuteOfDay) + 5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** The last widget was removed: nothing left to keep up to date. */
    fun stop(context: Context) {
        val work = WorkManager.getInstance(context.applicationContext)
        work.cancelUniqueWork(DAILY)
        work.cancelUniqueWork(SOON)
    }

    private val watching = AtomicBoolean(false)

    /**
     * Redraws after every change made while the app is running.
     *
     * [Ocrm.version] moves after every local write and every sync that
     * changed something, which is every way the home screen's list can
     * change, so this is one hook instead of one per screen. Once per process.
     *
     * Counted from the version at the moment of the call, not from whatever
     * the collector first sees: it starts a little later, and a write made in
     * between would otherwise be taken for the starting point and missed.
     */
    @OptIn(FlowPreview::class)
    fun watch(context: Context, ocrm: Ocrm) {
        if (!watching.compareAndSet(false, true)) return
        val app = context.applicationContext
        val start = ocrm.version.value
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            ocrm.version.dropWhile { it == start }.debounce(500).collect { changed(app) }
        }
    }

    /** Writes every widget out. The book is read once, however many there are. */
    suspend fun draw(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = ids(context)
        if (ids.isEmpty()) return
        val locked = Settings(context).lockEnabled
        // Lazy, so that a locked app is never opened for the widget at all.
        val ocrm by lazy { AndroidPlatform.ocrm(context, BuildConfig.ALLOW_HTTP) }
        val attention by lazy {
            // Across books, exactly as the home screen reads it.
            Feed.attention(ocrm.allItemsEverywhere(), ocrm.peopleEverywhere(), ocrm.today(), ocrm.nowSeconds())
        }
        for (id in ids) {
            val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
            val view = Widget.view(locked, Widget.rows(height)) { attention }
            manager.updateAppWidget(id, views(context, view) { ocrm.nameAnywhere(it) })
        }
    }

    private suspend fun views(context: Context, view: Widget.View, nameOf: (String) -> String): RemoteViews {
        val root = RemoteViews(context.packageName, R.layout.widget_today)
        root.removeAllViews(R.id.widget_rows)
        fun text(layout: Int, s: String) {
            root.addView(R.id.widget_rows, RemoteViews(context.packageName, layout).apply { setTextViewText(R.id.widget_text, s) })
        }
        fun row(line: String, count: String, late: Boolean) {
            val r = RemoteViews(context.packageName, if (late) R.layout.widget_row_late else R.layout.widget_row)
            r.setTextViewText(R.id.widget_row_title, line)
            r.setTextViewText(R.id.widget_row_days, count)
            root.addView(R.id.widget_rows, r)
        }
        when (view) {
            Widget.View.Locked -> {
                root.setTextViewText(R.id.widget_title, getString(Res.string.widget_locked))
                text(R.layout.widget_note, getString(Res.string.widget_locked_hint))
            }
            is Widget.View.Open -> {
                root.setTextViewText(R.id.widget_title, getString(Res.string.home_title))
                if (view.clear) {
                    text(R.layout.widget_note, getString(Res.string.home_all_clear))
                    text(R.layout.widget_note, getString(Res.string.home_all_clear_hint))
                }
                if (view.coming.isNotEmpty()) text(R.layout.widget_section, getString(Res.string.widget_coming))
                for (l in view.coming) {
                    val title = l.label.ifBlank { kindWord(l.what) }
                    // The name only when it adds something, as on the home
                    // screen, where it is the line under the title.
                    val who = l.uid?.let(nameOf)?.takeIf { it.isNotBlank() && it != title }
                    val days = l.days ?: 0L
                    row(listOfNotNull(title, who).joinToString(" · "), countdown(days).replaceFirstChar { it.uppercase() }, late = days < 0)
                }
                if (view.quiet.isNotEmpty()) text(R.layout.widget_section, getString(Res.string.home_quiet))
                for (l in view.quiet) {
                    val days = l.days
                    row(
                        l.label.ifBlank { getString(Res.string.person_unnamed) },
                        // Nothing logged is said in words, never as a number
                        // the app would be making up.
                        days?.let { getPluralString(Res.plurals.days_count, it.toInt(), it.toInt()) } ?: getString(Res.string.rhythm_nothing),
                        late = days != null,
                    )
                }
                if (view.hidden > 0) text(R.layout.widget_note, getPluralString(Res.plurals.widget_more, view.hidden, view.hidden))
            }
        }
        root.setOnClickPendingIntent(R.id.widget_root, open(context))
        return root
    }

    /** The home screen's name for a row nobody gave words to. */
    private suspend fun kindWord(what: Widget.What): String = getString(
        when (what) {
            Widget.What.DATE -> Res.string.kind_date
            Widget.What.TASK -> Res.string.kind_task
            Widget.What.BIRTHDAY -> Res.string.date_kind_birthday
            Widget.What.REMINDER, Widget.What.QUIET -> Res.string.kind_reminder
        },
    )

    /** The home screen's `countdown`, which needs a composition to read its words. */
    private suspend fun countdown(days: Long): String = when {
        days < -1 -> getPluralString(Res.plurals.date_days_ago, (-days).toInt(), (-days).toInt())
        days == -1L -> getString(Res.string.date_yesterday)
        days == 0L -> getString(Res.string.date_today)
        days == 1L -> getString(Res.string.date_tomorrow)
        else -> getPluralString(Res.plurals.date_in_days, days.toInt(), days.toInt())
    }

    /**
     * The app, on the home screen, which is what the widget is a window onto.
     *
     * The intent the digest uses, so it goes through the same lock: the
     * activity decides what waits underneath and draws nothing until the
     * fingerprint or PIN is given.
     */
    private fun open(context: Context): PendingIntent = PendingIntent.getActivity(
        context, OPEN_REQUEST,
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .putExtra(Notifications.EXTRA_SCREEN, Notifications.SCREEN_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
