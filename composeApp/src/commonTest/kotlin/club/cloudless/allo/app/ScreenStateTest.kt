package club.cloudless.allo.app

import club.cloudless.allo.core.Share
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The stack has to survive the activity, which on Android is recreated by
 * every configuration change: rotation, light and dark, a font size changed
 * in the system settings. These tests are the half of that which can be
 * decided without a phone.
 */
class ScreenStateTest {
    private fun roundTrip(stack: List<Screen>) = ScreenState.read(ScreenState.write(stack))

    @Test
    fun `a stack of tabs and screens comes back as it went`() {
        val stack = listOf(Screen.People, Screen.Contact("local:default/ana.vcf"), Screen.Journal)
        assertEquals(stack, roundTrip(stack))
    }

    @Test
    fun `the screens that carry nothing all survive`() {
        val stack = listOf(Screen.Home, Screen.People, Screen.Upcoming, Screen.More, Screen.Pets, Screen.Journal, Screen.Sync, Screen.Import)
        assertEquals(stack, roundTrip(stack))
    }

    @Test
    fun `a contact is restored with the person it was showing`() {
        // The href is the whole screen: restoring it empty would be a card of
        // nobody, which is worse than going back to the list.
        assertEquals(listOf(Screen.Contact("a/b.vcf")), roundTrip(listOf(Screen.Contact("a/b.vcf"))))
        assertEquals(listOf(Screen.Home), ScreenState.read("""[{"s":"contact","v":""}]"""))
        assertEquals(listOf(Screen.Home), ScreenState.read("""[{"s":"contact"}]"""))
    }

    @Test
    fun `pairing keeps the code it was given, and keeps being pairing without one`() {
        assertEquals(listOf(Screen.Connect("ocrm1:abc")), roundTrip(listOf(Screen.Connect("ocrm1:abc"))))
        assertEquals(listOf(Screen.Connect(null)), roundTrip(listOf(Screen.Connect(null))))
    }

    @Test
    fun `shared text survives with its line breaks and its quotes`() {
        // It is written into JSON, so the characters that break JSON are the
        // ones worth pinning: a share is somebody else's text, not ours.
        val shared = Share.Text("Un \"título\"", "primera línea\nsegunda \\ línea")
        assertEquals(listOf(Screen.FileShared(shared)), roundTrip(listOf(Screen.FileShared(shared))))
    }

    @Test
    fun `a screen this version does not know is dropped, not fatal`() {
        // A stack written by a newer build, or naming a screen since removed.
        val restored = ScreenState.read("""[{"s":"home"},{"s":"telepathy"},{"s":"journal"}]""")
        assertEquals(listOf(Screen.Home, Screen.Journal), restored)
    }

    @Test
    fun `nonsense restores as the home screen rather than as nothing`() {
        // An empty stack has no `current`, so there would be nothing to draw.
        for (text in listOf("", "null", "{}", "[]", "not json at all", """[{"s":"telepathy"}]""")) {
            assertEquals(listOf(Screen.Home), ScreenState.read(text), "restoring ${'"'}$text${'"'}")
        }
    }

    @Test
    fun `it is one line, because it goes in a Bundle`() {
        val text = ScreenState.write(listOf(Screen.Home, Screen.Contact("a.vcf")))
        assertTrue('\n' !in text, text)
    }
}
