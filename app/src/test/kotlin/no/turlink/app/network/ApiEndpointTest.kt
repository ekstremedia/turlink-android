package no.turlink.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ApiEndpointTest {
    @Test
    fun `signup links use the configured site and the exact language of the agreement`() {
        for (language in listOf("nb", "nn", "en", "es")) {
            val root = "https://example.test/base"
            val localized = if (language == "nb") root else "$root/$language"
            assertEquals("$localized/terms", ApiEndpoint.termsUrl("$root/api", language))
            assertEquals("$localized/privacy", ApiEndpoint.privacyUrl("$root/api", language))
        }
    }

    @Test
    fun `normalizes trailing slashes and rejects non-http schemes`() {
        assertEquals("https://turlink.no/api", ApiEndpoint.normalizeApiBaseUrl(" https://turlink.no/api/ "))
        assertEquals("http://10.0.2.2:8140/api", ApiEndpoint.normalizeApiBaseUrl("http://10.0.2.2:8140/api"))

        assertThrows(IllegalArgumentException::class.java) {
            ApiEndpoint.normalizeApiBaseUrl("dev")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ApiEndpoint.normalizeApiBaseUrl("ftp://turlink.no/api")
        }
    }

    @Test
    fun `site links preserve authority and deployment path on production, emulator and USB targets`() {
        assertEquals("https://turlink.no", ApiEndpoint.siteRoot("https://turlink.no/api"))
        assertEquals("http://10.0.2.2:8140", ApiEndpoint.siteRoot("http://10.0.2.2:8140/api/"))
        assertEquals("http://localhost:8140/base", ApiEndpoint.siteRoot("http://localhost:8140/base/api"))
    }

    @Test
    fun `the forgotten password page is the site's own, in each of its languages`() {
        assertEquals("https://turlink.no/forgot-password", ApiEndpoint.passwordResetUrl("https://turlink.no/api"))
        assertEquals("https://turlink.no/forgot-password", ApiEndpoint.passwordResetUrl("https://turlink.no/api", "nb"))
        assertEquals("https://turlink.no/nn/forgot-password", ApiEndpoint.passwordResetUrl("https://turlink.no/api", "nn"))
        assertEquals("http://10.0.2.2:8140/es/forgot-password", ApiEndpoint.passwordResetUrl("http://10.0.2.2:8140/api/", "es"))
    }

    @Test
    fun `the password is changed on the site's own page, with nothing of the account in the address`() {
        assertEquals("https://turlink.no/profile/edit", ApiEndpoint.profileEditUrl("https://turlink.no/api"))
        assertEquals("http://10.0.2.2:8140/en/profile/edit", ApiEndpoint.profileEditUrl("http://10.0.2.2:8140/api/", "en"))
    }

    @Test
    fun `the map's and the GPX tool's addresses are the site's, in each of its languages`() {
        assertEquals("https://turlink.no/map#12/61.5/8.8", ApiEndpoint.mapUrl("https://turlink.no/api", "nb", "#12/61.5/8.8"))
        assertEquals("https://turlink.no/es/map#find", ApiEndpoint.mapUrl("https://turlink.no/api", "es", "#find"))
        assertEquals("https://turlink.no/gpx#draw", ApiEndpoint.gpxUrl("https://turlink.no/api", "nb", draw = true))
        assertEquals("https://turlink.no/nn/gpx", ApiEndpoint.gpxUrl("https://turlink.no/api", "nn", draw = false))
        assertEquals("http://10.0.2.2:8140/en/gpx#draw", ApiEndpoint.gpxUrl("http://10.0.2.2:8140/api/", "en", draw = true))
    }

    @Test
    fun `About's address is the site's about page in the app's language`() {
        assertEquals("https://turlink.no/about", ApiEndpoint.aboutUrl("https://turlink.no/api", "nb"))
        listOf("nn", "en", "es").forEach {
            assertEquals("https://turlink.no/$it/about", ApiEndpoint.aboutUrl("https://turlink.no/api", it))
        }
        assertEquals("http://10.0.2.2:8140/en/about", ApiEndpoint.aboutUrl("http://10.0.2.2:8140/api/", "en"))
    }
}
