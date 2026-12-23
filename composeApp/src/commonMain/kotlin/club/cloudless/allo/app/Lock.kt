package club.cloudless.allo.app

/**
 * When a lock the phone cannot ask for stops being a lock (#284).
 *
 * The app lock is the phone's own lock, borrowed: it asks for the fingerprint
 * or the PIN the system holds. Take that away - remove the screen lock, change
 * an enrolment - and there is nothing left to ask for, while the preference
 * saying to ask is still `true` in this app's own file.
 *
 * Measured on a device before this existed: PIN set, lock switched on, PIN
 * removed, and the app opened on a single `Unlock` button that could never
 * succeed. Three taps, no message, nothing. The switch to turn it off is
 * behind `canLock` and was gone from the settings screen too, so the only way
 * back in was clearing the app's data - which is the thing the lock was for.
 *
 * Nothing is protected by staying shut, either: a phone with no credential is
 * open to whoever is holding it, so the lock is not keeping anybody out. It is
 * only keeping the owner out. A switch that says ON with nothing behind it is
 * the bug #176 and #224 were, and the answer this app already gives three
 * times over is to say so and say the way out.
 */
object Lock {

    /**
     * Whether this failure means the phone cannot ask at all, rather than that
     * somebody said no this time.
     *
     * The codes are `BiometricPrompt`'s, named here rather than imported so
     * the rule is one thing under test - `composeApp` has no instrumented
     * tests, and the decision is worth more than the constant.
     *
     * Deliberately not `ERROR_HW_UNAVAILABLE`, `ERROR_CANCELED`,
     * `ERROR_USER_CANCELED`, `ERROR_NEGATIVE_BUTTON`, `ERROR_TIMEOUT` or
     * either lockout: a sensor that is busy, a prompt somebody dismissed and
     * too many wrong tries are all states that pass. Switching the lock off
     * for those would be this app turning off a lock because its owner walked
     * away from the prompt.
     */
    fun phoneCannotAsk(errorCode: Int): Boolean = errorCode in CANNOT_ASK

    /** No biometrics enrolled and no credential, no hardware, no credential. */
    private val CANNOT_ASK = setOf(
        ERROR_NONE_ENROLLED,
        ERROR_HW_NOT_PRESENT,
        ERROR_NO_DEVICE_CREDENTIAL,
    )

    const val ERROR_NONE_ENROLLED = 11
    const val ERROR_HW_NOT_PRESENT = 12
    const val ERROR_NO_DEVICE_CREDENTIAL = 14
}
