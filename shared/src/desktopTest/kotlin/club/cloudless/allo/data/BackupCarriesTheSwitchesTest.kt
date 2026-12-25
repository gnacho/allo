package club.cloudless.allo.data

import club.cloudless.allo.core.Backup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The phone's own switches, in the file and back out of it (#232).
 *
 * The hint over this feature says a new phone can be put back "the way this
 * one is". Measured on a device, a real file written through the save dialog
 * by a phone with call watching on:
 *
 * ```
 * claves: ['allo', 'exported_at', 'contacts', 'items', 'pending']
 * 'settings': False
 * ```
 *
 * Every person and every row, and none of the seven switches that decide what
 * the app does. A phone restored with the reminder off is a phone that stops
 * reminding, without saying so.
 *
 * The half that needed the thinking is not the writing but the putting back:
 * three of the switches are permissions this phone may never have granted, and
 * writing `true` into one of those leaves a switch that says ON and does
 * nothing, which is what #176 and #224 both were.
 */
class BackupCarriesTheSwitchesTest {
    private val everything = Backup.Settings(
        accent = "FOREST",
        notify = true,
        notifyHour = 7,
        digestWeekday = 3,
        calls = true,
        mirror = true,
        lock = true,
        hideScreen = true,
    )

    private fun content(s: Backup.Settings) =
        Backup.Content(exportedAt = 1_700_000_000, contacts = emptyList(), items = emptyList(), pending = emptyList(), settings = s)

    private val nothingAllowed = Backup.Allowed(notify = false, calls = false, mirror = false, lock = false)
    private val allAllowed = Backup.Allowed(notify = true, calls = true, mirror = true, lock = true)

    @Test
    fun `the switches survive the file`() {
        val back = Backup.read(Backup.write(content(everything)))

        assertEquals(everything, back?.settings, "what the phone was set to is what comes back")
    }

    @Test
    fun `a file written before this says nothing, rather than saying off`() {
        // The only thing worse than not carrying the switches would be
        // carrying them as `false` from a file that never had them: a restore
        // from an old backup would switch off the reminder on a phone that had
        // it on.
        val old = """{"allo":1,"exported_at":1,"contacts":[],"items":[],"pending":[]}"""

        val back = Backup.read(old)

        assertEquals(Backup.Settings.NONE, back?.settings)
        assertEquals(null, back?.settings?.notify, "null is \"the file does not say\", and nothing is applied")
    }

    @Test
    fun `a switch this phone cannot honour comes back off, and is named`() {
        val (apply, held) = Backup.restorable(everything, nothingAllowed)

        assertEquals(false, apply.notify, "a reminder nothing can post is not a reminder")
        assertEquals(false, apply.calls)
        assertEquals(false, apply.mirror)
        assertEquals(false, apply.lock)
        assertEquals(
            listOf(Backup.Held.NOTIFY, Backup.Held.CALLS, Backup.Held.MIRROR, Backup.Held.LOCK),
            held,
            "left off on purpose, so the screen can say which ones",
        )
    }

    @Test
    fun `switching something off needs no permission`() {
        // Nothing can refuse an off, and a file that says off has to be
        // believed: somebody turned it off for a reason.
        val off = everything.copy(notify = false, calls = false, mirror = false, lock = false)

        val (apply, held) = Backup.restorable(off, nothingAllowed)

        assertEquals(false, apply.notify)
        assertEquals(false, apply.mirror)
        assertTrue(held.isEmpty(), "nothing was held back: nothing was being switched on")
    }

    @Test
    fun `what the file does not say is not touched`() {
        // A backup written on a desktop says nothing about the mirror, because
        // there is no address book there. Arriving on a phone, that silence
        // must not read as "switch the mirror off".
        val quiet = Backup.Settings(accent = "FOREST", notifyHour = 7)

        val (apply, held) = Backup.restorable(quiet, allAllowed)

        assertEquals(null, apply.mirror, "silence is not an instruction")
        assertEquals(null, apply.notify)
        assertTrue(held.isEmpty())
    }

    @Test
    fun `the hour comes back even when the reminder cannot`() {
        // An hour is harmless on a phone with the reminder off, and it is the
        // hour somebody chose: it is there for the day they allow the
        // notification and turn it on.
        val (apply, held) = Backup.restorable(everything, nothingAllowed)

        assertEquals(7, apply.notifyHour)
        assertEquals(3, apply.digestWeekday)
        assertEquals("FOREST", apply.accent, "the accent needs nobody's permission")
        // Neither does hiding the app from screenshots: no permission is
        // behind it, so nothing can make it a switch that says ON and does
        // nothing (#340).
        assertEquals(true, apply.hideScreen)
        assertTrue(Backup.Held.NOTIFY in held)
    }

    @Test
    fun `a phone that allows them gets them all`() {
        val (apply, held) = Backup.restorable(everything, allAllowed)

        assertEquals(everything, apply, "nothing is held back from a phone that can honour it")
        assertTrue(held.isEmpty())
    }
}
