package no.turlink.app.social

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the Friends screen promises (`friends.explain`, map-screen R29) is the web's text, word for word: a share with all friends
 * reaches friends made later too (`docs/app-api.md`, "Shares"), and nothing else is shared without being asked for.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FriendsExplainTest {
    private fun says(text: String) =
        assertEquals(text, ApplicationProvider.getApplicationContext<Application>().getString(R.string.friends_explain))

    @Test
    @Config(qualifiers = "nb-rNO")
    fun bokmal() =
        says("Nye venner kan se turer du allerede har delt med alle venner. Posisjonen din og andre turer deles ikke automatisk.")

    @Test
    @Config(qualifiers = "nn-rNO")
    fun nynorsk() =
        says("Nye vener kan sjå turar du alt har delt med alle vener. Posisjonen din og andre turar blir ikkje delte automatisk.")

    @Test
    @Config(qualifiers = "en-rGB")
    fun english() =
        says(
            "New friends can see trips you’ve already shared with all friends. " +
                "Your location and other trips stay private unless you share them.",
        )

    @Test
    @Config(qualifiers = "es-rES")
    fun spanish() =
        says(
            "Tus nuevas amistades pueden ver las rutas que ya has compartido con todos tus amigos. " +
                "Tu ubicación y las demás rutas no se comparten automáticamente.",
        )

    @Test
    @Config(qualifiers = "de-rDE")
    fun anyOtherLanguageGetsBokmal() = bokmal()
}
