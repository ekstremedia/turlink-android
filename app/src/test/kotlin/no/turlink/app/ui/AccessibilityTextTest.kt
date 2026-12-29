package no.turlink.app.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What a screen reader says is text too: no description or state in the screens is a string written in the code ("on", "off",
 * "recording"), because every visible and spoken text is a string resource in all four languages.
 */
class AccessibilityTextTest {
    private val spoken =
        listOf(
            // a description or a state set to a literal, also in one branch of an if: = "x", = if (c) "x" else y (\x22 is a quote)
            Regex("""(stateDescription|contentDescription)\s*=\s*(if\s*\(.*\)\s*)?\x22"""),
            Regex("""\bstate\s*=\s*if\s*\(.*\)\s*\x22"""),
            // what the locate button says of its mode
            Regex("""LocateMode\.\w+\s*->\s*\x22"""),
        )

    @Test
    fun `no spoken description or state in the screens is a literal in the code`() {
        val offences =
            File("src/main/kotlin/no/turlink/app/ui")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .flatMap { file ->
                    file
                        .readLines()
                        .withIndex()
                        .filter { (_, line) -> !isComment(line) && spoken.any { it.containsMatchIn(line) } }
                        .map { (n, line) -> "${file.name}:${n + 1}: ${line.trim()}" }
                }.toList()
        assertTrue("these are not translated:\n" + offences.joinToString("\n"), offences.isEmpty())
    }

    private fun isComment(line: String) = line.trim().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") }
}
