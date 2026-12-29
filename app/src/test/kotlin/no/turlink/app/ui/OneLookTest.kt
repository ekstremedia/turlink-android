package no.turlink.app.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The same thing looks the same on every screen (rule 6 of the website's `docs/design.md`): Material's own button is a pill, the app's
 * has the corner of its fields and panels. So a screen draws a button that has a ground or a frame with `MainButton` or `FramedButton`,
 * and a question with `AppDialog` or `DialogFrame`; a field, and the two of Material's dialogs that stay, name their shape.
 */
class OneLookTest {
    private val screens = File("src/main/kotlin/no/turlink/app/ui")
    private val own = Regex("""(?<![A-Za-z.])(OutlinedButton|Button|FilledTonalButton|ElevatedButton)\(""")
    private val shaped = Regex("""(?<![A-Za-z.])(AlertDialog|OutlinedTextField)\(""")

    /** Where [found] is, for one who reads that a test failed. */
    private fun place(
        file: File,
        text: String,
        found: MatchResult,
    ) = "${file.name}:${text.take(found.range.first).count { it == '\n' } + 1}: ${found.groupValues[1]}"

    private fun sources() = screens.walkTopDown().filter { it.extension == "kt" }

    @Test
    fun `no screen draws a button of Material's own look`() {
        val offences =
            sources()
                .filter { it.parentFile.name != "theme" }
                .flatMap { file ->
                    val text = file.readText()
                    own.findAll(text).map { place(file, text, it) }
                }.toList()
        assertTrue("use MainButton or FramedButton:\n" + offences.joinToString("\n"), offences.isEmpty())
    }

    /** What stands between the parenthesis that opens before [from] and the one that closes it. */
    private fun arguments(
        text: String,
        from: Int,
    ): String {
        var open = 1
        var at = from
        while (open > 0 && at < text.length) {
            when (text[at]) {
                '(' -> open++
                ')' -> open--
            }
            at++
        }
        return text.substring(from, at)
    }

    @Test
    fun `every dialog and every field names its shape`() {
        val offences =
            sources()
                .flatMap { file ->
                    val text = file.readText()
                    shaped
                        .findAll(text)
                        .filterNot { "shape" in arguments(text, it.range.last + 1).lowercase() }
                        .map { place(file, text, it) }
                }.toList()
        assertTrue("these have Material's own shape:\n" + offences.joinToString("\n"), offences.isEmpty())
    }
}
