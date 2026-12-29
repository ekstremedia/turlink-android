package no.turlink.app.ui.social

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.links.SiteLink
import no.turlink.app.links.ViewLink
import no.turlink.app.trips.SharedLoad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Share state survives rotation and clears when Back or an incoming link closes the sheet.
 * Each shared trip belongs only to the code that opened it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SocialViewModelTest {
    private val model = SocialViewModel(ApplicationProvider.getApplicationContext<Application>())
    private val target = SocialViewModel.ShareTarget("trip-a", "Fjelltur", "a1")
    private val code = "ExampleCode0000000000x"

    @Test
    fun `a sheet's model is the same while its screen is open and a new one after Share is left`() {
        model.shareTarget = target
        val first = model.shares(target)
        assertSame("a rotation keeps it", first, model.shares(target))
        model.leaveShare()
        assertNull(model.shareTarget)
        assertNotSame(first, model.shares(target))
    }

    @Test
    fun `a lost or replaced session hides the current sheet and even an outgoing slide's retained target`() {
        for (owner in listOf(null, "a2")) {
            model.shareTarget = target
            val old = model.shares(target)
            val outgoing = model.shareTarget!!
            model.retainShareFor("a1")
            assertSame(target, model.shareTarget)
            assertSame(target, outgoing.forOwner("a1"))
            assertNull(outgoing.forOwner(owner))
            model.retainShareFor(owner)
            assertNull(model.shareTarget)
            assertNotSame(old, model.shares(target))
        }
    }

    @Test
    fun `a link of the site that arrives while the share sheet is open drops the sheet's model, as Back does`() {
        model.shareTarget = target
        val first = model.shares(target)
        model.openLink(code)
        assertNull("the sheet is not the screen any more", model.shareTarget)
        assertEquals(code, model.sharedCode)
        assertNotSame("what it held (the links made, the friends read) is gone", first, model.shares(target))
    }

    @Test
    fun `the shared trip that was read is kept for its code and for no other, and a new link starts clean`() {
        val read = SharedLoad.Gone
        model.openLink(code)
        assertNull(model.sharedRead(code))
        model.keepSharedRead(code, read)
        assertSame("a rotation does not read it again", read, model.sharedRead(code))
        assertNull("another code is another trip", model.sharedRead("AnotherCode000000000x1"))
        model.openLink(code)
        assertNull("the same link opened again is read again", model.sharedRead(code))
    }

    @Test
    fun `a link of the map drops what the screens over the map held, the code and the trip read for it too`() {
        model.openLink(code)
        model.keepSharedRead(code, SharedLoad.Gone)
        model.shareTarget = target
        val sheet = model.shares(target)
        model.flyover = FlyoverTarget.Link(code)

        model.takeSiteLink(SiteLink.View(ViewLink()))

        assertNull(model.sharedCode)
        assertNull("the trip the code read is gone with it", model.sharedRead(code))
        assertNull(model.shareTarget)
        assertNotSame(sheet, model.shares(target))
        assertNull(model.flyover)
    }

    @Test
    fun `a link of a trip shows that trip and drops the sheet and the flyover`() {
        model.shareTarget = target
        model.flyover = FlyoverTarget.Own("trip-a")

        model.takeSiteLink(SiteLink.Trip(code))

        assertEquals(code, model.sharedCode)
        assertNull(model.shareTarget)
        assertNull(model.flyover)
    }

    @Test
    fun `leaving the shared trip's page drops its code and the trip read for it`() {
        model.openLink(code)
        model.keepSharedRead(code, SharedLoad.Gone)

        model.leaveShared()

        assertNull(model.sharedCode)
        assertNull(model.sharedRead(code))
    }

    @Test
    fun `a read that answers after the page was left, or for another code, is not kept`() {
        model.openLink(code)
        model.leaveShared()
        model.keepSharedRead(code, SharedLoad.Gone)
        assertNull("the code and its trip are not taken up again", model.sharedRead(code))

        model.openLink("AnotherCode000000000x1")
        model.keepSharedRead(code, SharedLoad.Gone)
        assertNull(model.sharedRead(code))
    }

    @Test
    fun `a failed read is not kept, so Retry reads again`() {
        model.openLink(code)
        model.keepSharedRead(code, SharedLoad.Failed)
        assertNull(model.sharedRead(code))
    }
}
