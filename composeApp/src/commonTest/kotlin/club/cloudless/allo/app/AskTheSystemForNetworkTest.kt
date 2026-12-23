package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Whether a finished sync leaves something asking the system for a network.
 *
 * The sync screen says, while offline, "Changes are saved here and sent once
 * you're back online". Measured on a device before this existed: a contact
 * made in airplane mode was still unsent eleven minutes after the network came
 * back, with zero requests to the server, and bringing the app to the front
 * did not send it either - the sync on open is a `LaunchedEffect(Unit)` and
 * runs once per composition. The hourly worker's job was sitting with
 * `CONNECTIVITY` satisfied and `TIMING_DELAY` not, so what the change was
 * waiting for was the clock (#310).
 */
class AskTheSystemForNetworkTest {
    @Test
    fun `offline is the case the screen makes a promise about`() {
        assertTrue(askTheSystemForNetwork(offline = true, error = null))
    }

    @Test
    fun `a sync that worked asks for nothing`() {
        assertFalse(askTheSystemForNetwork(offline = false, error = null))
    }

    @Test
    fun `a server error is the hourly worker's business, not a network's`() {
        // "Server error. It will retry" is the periodic worker's promise. A
        // one-time request constrained on a network that is already there
        // would run at once, fail again, and come back every thirty seconds
        // against a server that is having a bad day.
        assertFalse(askTheSystemForNetwork(offline = false, error = "500"))
    }

    @Test
    fun `a revoked token needs a person, not a network`() {
        // The same reason `SyncWorker` answers `failure` to it rather than
        // `retry`: no amount of network fixes a token somebody revoked, and
        // the screen says so in its own words.
        assertFalse(askTheSystemForNetwork(offline = true, error = "unauthorized"))
    }
}
