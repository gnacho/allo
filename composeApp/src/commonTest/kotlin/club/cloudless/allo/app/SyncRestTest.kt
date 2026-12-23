package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What is left to say about a sync once nothing is wrong with it.
 *
 * Measured on a device with a network, an account that works and one card just
 * made: Home read `1 change pending` and the sync screen read `Up to date ·
 * last sync today` directly above its own line saying `1 change pending to
 * send`. Two screens, the same moment, two answers - and the second one calls
 * a phone holding something the server has not got "up to date" (#312).
 *
 * The ladder existed twice and one copy was missing this rung, which is #181
 * pointed the other way: there the home screen claimed a sync that was being
 * refused. One question now, asked in one place; the words stay each screen's
 * own.
 */
class SyncRestTest {
    @Test
    fun `something waiting after a sync that worked is not up to date`() {
        // #312 itself: this used to come back as "Up to date · last sync today".
        assertEquals(SyncRest.PENDING, syncRest(pending = 1, lastSyncAt = 1_700_000_000))
    }

    @Test
    fun `nothing waiting and a sync behind it is up to date`() {
        assertEquals(SyncRest.UP_TO_DATE, syncRest(pending = 0, lastSyncAt = 1_700_000_000))
    }

    @Test
    fun `waiting with no sync ever is its own answer`() {
        // Not a kind of waiting: there is no last sync to date the sentence
        // from, and dating it from zero reads as "last sync 55 years ago".
        assertEquals(SyncRest.PENDING_UNSYNCED, syncRest(pending = 3, lastSyncAt = null))
    }

    @Test
    fun `nothing waiting and never synced is never`() {
        assertEquals(SyncRest.NEVER, syncRest(pending = 0, lastSyncAt = null))
    }

    @Test
    fun `waiting wins over the time of the last sync`() {
        // The order is the whole bug: a sync finished seconds ago says nothing
        // about a card saved after it, because saving a card syncs nothing.
        assertEquals(SyncRest.PENDING, syncRest(pending = 1, lastSyncAt = Long.MAX_VALUE))
    }
}
