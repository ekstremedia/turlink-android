package no.turlink.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The credits and licences screen's list: complete enough to be an honest credit, and nothing in it
 * is an address the app itself would call.
 */
class CreditsTest {
    private val all = Credits.all

    @Test
    fun `names the data and imagery the map is made of, with the credit each asks for`() {
        val byName = all.filter { it.kind == CreditKind.MapData }.associateBy { it.name }

        // docs/map-tiles.md in the server repository: the sources, and the credit each is used under.
        assertEquals("© OpenStreetMap contributors", byName.getValue("OpenStreetMap contributors").attribution)
        assertEquals("© OpenMapTiles", byName.getValue("OpenMapTiles").attribution)
        assertTrue(byName.getValue("Mapterhorn").attribution!!.contains("Kartverket"))
        assertTrue(byName.getValue("Mapterhorn").attribution!!.contains("Copernicus"))
        assertTrue(byName.getValue("Esri World Imagery").attribution!!.contains("Esri"))
        assertTrue(byName.containsKey("Natural Earth"))
        assertTrue(byName.containsKey("Noto Sans"))
        // The forecast's (R46), in the words its contract asks for.
        assertEquals("Data from MET Norway", byName.getValue("MET Norway").attribution)
    }

    @Test
    fun `the map names the terrain while the terrain is drawn, as hillshade or as contour lines`() {
        val named = { satellite: Boolean, contours: Boolean -> "Mapterhorn" in Credits.onMap(satellite, contours) }

        assertTrue("Outdoor draws the hillshade", named(false, false))
        assertTrue(named(false, true))
        assertTrue("Satellite with contour lines on top (R35)", named(true, true))
        assertTrue("Satellite alone reads no terrain", !named(true, false))
    }

    @Test
    fun `says in our own words what each source of the map is used for`() {
        all.filter { it.kind == CreditKind.MapData }.forEach { assertNotNull("${it.name} has a usage", it.usage) }
    }

    @Test
    fun `every credit has a name, a licence of its own words and a secure link to it`() {
        all.forEach { credit ->
            assertTrue("${credit.name} has a name", credit.name.isNotBlank())
            assertNotEquals("${credit.name} has a licence", 0, credit.licence)
            assertTrue("${credit.name} links over https", credit.url.startsWith("https://"))
        }
        assertEquals("a credit appears once", all.size, all.map { it.name }.toSet().size)
    }

    @Test
    fun `no English is written in code but the names and wording the rights holders gave`() {
        // The licence's name, its terms and the "by region" of a licence are resources, so that all four
        // languages say them; what is left in a string literal is a proper name or a mandated credit.
        val source = File("src/main/kotlin/no/turlink/app/ui/settings/Credits.kt").readText()

        listOf("Public domain", "Esri terms of use", "by region", " or Apache", "Apache License", "Terrain:").forEach {
            assertTrue("\"$it\" is written in Credits.kt", !source.contains(it))
        }
    }

    @Test
    fun `the list does not name the imagery's tile host, which only the map's style may`() {
        // Only the server's satellite style names the imagery host (D24).
        assertTrue(all.none { it.url.contains("arcgisonline") || (it.attribution ?: "").contains("arcgisonline") })
    }

    /** Which credit covers each library the app ships. A library that is missing here is missing a credit. */
    private val coveredBy =
        mapOf(
            "androidx.core.ktx" to "AndroidX Core, AppCompat, Activity and Lifecycle",
            "androidx.core.location.altitude" to "AndroidX Core, AppCompat, Activity and Lifecycle",
            "androidx.appcompat" to "AndroidX Core, AppCompat, Activity and Lifecycle",
            "androidx.activity.compose" to "AndroidX Core, AppCompat, Activity and Lifecycle",
            "androidx.lifecycle.runtime.ktx" to "AndroidX Core, AppCompat, Activity and Lifecycle",
            "androidx.lifecycle.runtime.compose" to "AndroidX Core, AppCompat, Activity and Lifecycle",
            "androidx.lifecycle.viewmodel.compose" to "AndroidX Core, AppCompat, Activity and Lifecycle",
            "kotlinx.coroutines.android" to "kotlinx.coroutines",
            "androidx.compose.ui" to "Jetpack Compose",
            "androidx.compose.ui.graphics" to "Jetpack Compose",
            "androidx.compose.material3" to "Jetpack Compose",
            "maplibre.android" to "MapLibre Native",
            "play.services.location" to "Google Play services",
            "androidx.room.runtime" to "Room",
            "androidx.room.ktx" to "Room",
            "androidx.work.runtime.ktx" to "WorkManager",
            "jna" to "JNA",
            "androidx.credentials" to "AndroidX Credentials",
            "androidx.credentials.play.services.auth" to "Google Play services",
            "androidx.exif" to "AndroidX ExifInterface",
            "avif" to "libavif",
            "altcha" to "ALTCHA",
            "okhttp" to "OkHttp",
        )

    @Test
    fun `every library the release ships has a credit`() {
        val build = File("build.gradle.kts").readText()
        // `implementation(libs.x.y)` and `implementation("${libs.x.get()}@aar")`; debug, test and ksp ones do not ship.
        val shipped =
            Regex("""^\s*implementation\((?:"\$\{)?libs\.([a-z0-9.]+?)(?:\.get\(\))?[)}"@]""", RegexOption.MULTILINE)
                .findAll(build)
                .map { it.groupValues[1] }
                .toSet()

        assertTrue("found the implementation lines", shipped.size >= 15)
        shipped.forEach { alias ->
            val credit = coveredBy[alias]
            assertNotNull("`$alias` is shipped and has no credit: add it to Credits.kt and to this table", credit)
            assertTrue("$credit is in Credits.all", all.any { it.name == credit })
        }
        // The libraries the ones above bring along and the licences ask to name.
        listOf("Kotlin", "Okio", "Protocol Buffers").forEach { name -> assertTrue("$name is credited", all.any { it.name == name }) }
    }
}
