package no.turlink.app.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Every move of the camera that the app starts is driven by the app, frame by frame, so that the phone's animation speed reaches it and
 * "Remove animations" puts the map where it is going at once (R43). MapLibre's own `animateCamera` and `easeCamera`
 * ask neither, so only the turning of the map with the phone's heading, which is not a motion of R43, may use one.
 */
class CameraMotionTest {
    @Test
    fun `the map's own camera animations are used for the heading alone`() {
        val used =
            File("src/main/kotlin/no/turlink/app")
                .walk()
                .filter { it.extension == "kt" }
                .flatMap { file -> file.readLines().map { it.trim() } }
                .filter { line -> !line.startsWith("*") && !line.startsWith("//") && !line.startsWith("/**") }
                .flatMap { line -> Regex("""\b(animateCamera|easeCamera)\(""").findAll(line).map { it.groupValues[1] } }
                .toList()

        assertEquals(listOf("easeCamera"), used)
    }
}
