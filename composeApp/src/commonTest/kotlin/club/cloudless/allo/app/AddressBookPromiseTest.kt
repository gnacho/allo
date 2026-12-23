package club.cloudless.allo.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the refusal screen is allowed to promise about the address book.
 *
 * The sentence it shows is a reassurance offered at the moment somebody is
 * deciding whether to grant a permission, and it used to be the same sentence
 * on every phone: "It never writes anything back, and the permission is used
 * nowhere else." Measured with the mirror on and the permission then revoked,
 * eight rows written by this app were in the phone's address book while that
 * sentence was on screen (#224).
 *
 * Which half somebody is shown is what these three decide. What the writing
 * half is allowed to say is the gate's job, and it had to be measured too: it
 * claimed those rows could not be taken back until the permission was granted
 * again, and switching the mirror off takes them back with no permission at
 * all (#280).
 */
class AddressBookPromiseTest {
    @Test
    fun `with the mirror on, the app is also writing`() {
        assertEquals(AddressBookUse.ALSO_WRITING, addressBookUse(canMirror = true, mirrorOn = true))
    }

    @Test
    fun `on a fresh install the importer is the only thing that touches it`() {
        // The mirror is off until asked for, which is why the old sentence was
        // true for long enough to be written down.
        assertEquals(AddressBookUse.ONLY_READ, addressBookUse(canMirror = true, mirrorOn = false))
    }

    @Test
    fun `where there is no mirror at all, a setting left on is not a promise broken`() {
        // Desktop answers false to `canMirrorContacts` while the stored
        // setting can say anything, so the claim has to be read off what the
        // platform can do and not off the switch alone.
        assertEquals(AddressBookUse.ONLY_READ, addressBookUse(canMirror = false, mirrorOn = true))
    }
}
