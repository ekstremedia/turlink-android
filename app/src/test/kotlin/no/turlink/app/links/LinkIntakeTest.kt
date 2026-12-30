package no.turlink.app.links

import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the activity takes from an intent that anyone can send (R28): the data address of a VIEW, believed only through [AppLinks], and
 * nothing else of it: no extra, no other action. The address is taken off the intent so that a recreated activity does not open it again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkIntakeTest {
    private val code = "ExampleCode0000000000x"
    private val links = AppLinks.forBuild("https://turlink.no/api", debug = false)

    private fun view(data: String?): Intent = Intent(Intent.ACTION_VIEW).apply { if (data != null) setData(Uri.parse(data)) }

    @Test
    fun `a view of the site's link gives its code and the address is taken off the intent`() {
        val intent = view("https://turlink.no/t/$code")
        assertEquals(SiteLink.Trip(code), LinkIntake.take(intent, links))
        assertNull(intent.data)
        // Taken once: the same intent offered again (a recreation) gives nothing.
        assertNull(LinkIntake.take(intent, links))
    }

    @Test
    fun `a view of the site's map gives what its fragment says and the address is taken off the intent`() {
        val intent = view("https://turlink.no/nn/map#walk=$code&find").putExtra(Intent.EXTRA_TEXT, "#14/61/8")
        assertEquals(SiteLink.View(ViewLink(walk = code, find = true)), LinkIntake.take(intent, links))
        assertNull(intent.data)
        assertNull(LinkIntake.take(intent, links))
    }

    @Test
    fun `the map's link is read on the same terms as a share's`() {
        val address = "https://turlink.no/map#14.2/61.5/8.8"
        assertNull(LinkIntake.take(Intent(Intent.ACTION_SEND).setData(Uri.parse(address)), links))
        val replayed = view(address).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull(LinkIntake.take(replayed, links))
        assertNotNull(replayed.data)
        assertNull(LinkIntake.takeOnLaunch(view(address), links, restored = true))
        assertNull(LinkIntake.take(Intent(Intent.ACTION_VIEW).putExtra(Intent.EXTRA_TEXT, address), links))
    }

    @Test
    fun `what a link holds is never printed`() {
        val trip = LinkIntake.take(view("https://turlink.no/t/$code"), links)
        val walk = LinkIntake.take(view("https://turlink.no/map#14.2/61.5/8.8&walk=$code"), links)
        listOf(trip, walk, (walk as SiteLink.View).link).forEach { said ->
            assertFalse("$said", "$said".contains(code))
            assertFalse("$said", "$said".contains("61.5"))
        }
    }

    @Test
    fun `another action never opens a link, whatever its data`() {
        listOf(Intent.ACTION_MAIN, Intent.ACTION_SEND, Intent.ACTION_EDIT, "no.turlink.app.SOMETHING").forEach { action ->
            val intent = Intent(action).setData(Uri.parse("https://turlink.no/t/$code"))
            assertNull(action, LinkIntake.take(intent, links))
        }
    }

    @Test
    fun `an extra is never read, not even one that holds the link`() {
        val intent =
            Intent(Intent.ACTION_VIEW)
                .putExtra(Intent.EXTRA_TEXT, "https://turlink.no/t/$code")
                .putExtra("code", code)
                .putExtra("url", "https://turlink.no/t/$code")
        assertNull(LinkIntake.take(intent, links))
    }

    @Test
    fun `an address that is not the site's own gives nothing and is left as it came`() {
        listOf(
            "http://turlink.no/t/$code",
            "https://turlink.no.evil.example/t/$code",
            "https://turlink.no/t/short",
            "https://turlink.no/trips/$code",
            "turlink://t/$code",
        ).forEach { address ->
            val intent = view(address)
            assertNull(address, LinkIntake.take(intent, links))
            assertNotNull(address, intent.data)
        }
    }

    @Test
    fun `an intent with no data gives nothing`() {
        assertNull(LinkIntake.take(view(null), links))
    }

    @Test
    fun `an intent the system replays from Recents is not a link that was just followed`() {
        // Android 9 to 11 start the task's old intent again from the history with this flag: the person did not follow the link again.
        val intent = view("https://turlink.no/t/$code").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull(LinkIntake.take(intent, links))
        assertNotNull("left as it came", intent.data)
    }

    @Test
    fun `a recreated activity takes nothing of its intent, a new one does`() {
        val link = view("https://turlink.no/t/$code")
        assertNull("restored from saved state: the link was taken the first time", LinkIntake.takeOnLaunch(link, links, restored = true))
        assertEquals(SiteLink.Trip(code), LinkIntake.takeOnLaunch(link, links, restored = false))
    }

    @Test
    fun `a route from a mail is taken once, and not again when the phone is turned`() {
        val route = "0192e0a0-1111-7222-8333-0123456789ab"
        val link = view("https://turlink.no/map?r=$route")
        assertEquals(SiteLink.View(ViewLink(route = route)), LinkIntake.takeOnLaunch(link, links, restored = false))
        assertNull(link.data)
        assertNull(LinkIntake.takeOnLaunch(link, links, restored = true))
        assertNull(LinkIntake.take(link, links))
    }
}
