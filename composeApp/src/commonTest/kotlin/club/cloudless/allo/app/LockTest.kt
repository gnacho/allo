package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Which failures mean the phone cannot ask for the lock at all (#284).
 *
 * The difference the app acts on: a prompt somebody dismissed leaves the lock
 * where it is, and a phone with nothing left to ask for opens, because a lock
 * nobody can open is not protecting the data - it is only keeping its owner
 * away from it.
 */
class LockTest {

    @Test
    fun `nothing to ask for means the lock cannot be asked for`() {
        // Measured on a device: a PIN removed after the lock was switched on
        // put the app on a single `Unlock` button for good.
        assertTrue(Lock.phoneCannotAsk(Lock.ERROR_NO_DEVICE_CREDENTIAL))
        assertTrue(Lock.phoneCannotAsk(Lock.ERROR_NONE_ENROLLED))
        assertTrue(Lock.phoneCannotAsk(Lock.ERROR_HW_NOT_PRESENT))
    }

    @Test
    fun `somebody saying no this time is not the phone saying never`() {
        // `ERROR_CANCELED`, `ERROR_USER_CANCELED`, `ERROR_NEGATIVE_BUTTON`,
        // `ERROR_TIMEOUT`, both lockouts and a busy sensor. Switching the lock
        // off for any of these would be turning a lock off because its owner
        // walked away from the prompt.
        for (code in listOf(1, 3, 5, 7, 9, 10, 13)) {
            assertFalse(Lock.phoneCannotAsk(code), "el codigo $code no dice que el movil no pueda pedir nada")
        }
    }

    @Test
    fun `an error nobody has listed is not a reason to drop the lock`() {
        // The set is named, not a range: a code this app has never seen is a
        // code it knows nothing about, and the safe answer about a lock is to
        // keep asking.
        for (code in listOf(0, 2, 4, 6, 8, 15, 16, 100)) {
            assertFalse(Lock.phoneCannotAsk(code), "el codigo $code no esta en la lista")
        }
    }
}
