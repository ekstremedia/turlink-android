package no.turlink.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Rules about where a login must never end up, pinned as tests because they are broken by an
 * addition elsewhere (a log line, a manifest edit) and not by the code that handles the token.
 *
 * Unit tests run in the module's folder, so `src/main` is the app's own source and manifest.
 */
class CredentialHygieneTest {
    private val main = File("src/main")
    private val manifest = File(main, "AndroidManifest.xml").readText()

    @Test
    fun `the app opts out of backups, and says so for the 12 and later mechanism too`() {
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:fullBackupContent="false""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
    }

    @Test
    fun `the extraction rules leave out every folder, for a cloud backup and for a device transfer`() {
        val rules = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(main, "res/xml/data_extraction_rules.xml"))
        val domains =
            setOf(
                "root",
                "file",
                "database",
                "sharedpref",
                "external",
                "device_root",
                "device_file",
                "device_database",
                "device_sharedpref",
            )

        listOf("cloud-backup", "device-transfer").forEach { section ->
            val sections = rules.getElementsByTagName(section)
            assertEquals(section, 1, sections.length)
            val body = sections.item(0) as Element
            val excluded = body.getElementsByTagName("exclude")
            val folders =
                (0 until excluded.length).map { index ->
                    val rule = excluded.item(index) as Element
                    assertEquals("$section excludes the entire folder", ".", rule.getAttribute("path"))
                    rule.getAttribute("domain")
                }
            assertEquals(section, domains, folders.toSet())
        }
        assertEquals(0, rules.getElementsByTagName("include").length)
        assertEquals(0, rules.getElementsByTagName("cross-platform-transfer").length)
    }

    @Test
    fun `no source of the app logs, prints or traces`() {
        val forbidden =
            listOf("android.util.Log", "Log.d(", "Log.i(", "Log.w(", "Log.e(", "Log.v(", "println(", "printStackTrace", "Timber")
        val offences =
            File(main, "kotlin")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .flatMap { source ->
                    val text = source.readText()
                    forbidden.filter { text.contains(it) }.map { "${source.name}: $it" }
                }.toList()

        assertEquals("a log line can carry a token or an address", emptyList<String>(), offences)
    }

    @Test
    fun `the passkey client does not keep an activity alive in a job of the view model`() {
        // A ceremony runs in the view model's scope, which outlives the activity a turn of the screen
        // destroys; a field holding the activity would keep every old one until the sheet closes.
        val source = File(main, "kotlin/no/turlink/app/account/PasskeyClient.kt").readText()

        assertTrue(source.contains("WeakReference<Activity>"))
        assertTrue(!Regex("""(private )?val activity: Activity""").containsMatchIn(source))
    }

    @Test
    fun `the HTTP client never logs a request`() {
        val build = File("build.gradle.kts").readText()
        assertTrue(!build.contains("logging-interceptor"))
        assertTrue(!build.contains("HttpLoggingInterceptor"))
    }

    @Test
    fun `release builds allow no cleartext traffic, and debug builds only the emulator's loopback hosts`() {
        val release = File(main, "res/xml/network_security_config_release.xml").readText()
        assertTrue(release.contains("""cleartextTrafficPermitted="false""""))
        assertTrue(!release.contains("<domain-config"))

        val debug = File("src/debug/res/xml/network_security_config_debug.xml").readText()
        assertTrue(debug.contains("""<base-config cleartextTrafficPermitted="false" />"""))
        val cleartextHosts =
            Regex("""<domain[^>]*>([^<]+)</domain>""")
                .findAll(debug.substringAfter("""cleartextTrafficPermitted="true""""))
                .map {
                    it.groupValues[1]
                }.toList()
        // 10.0.2.2 is the emulator's address for the Mac; localhost and 127.0.0.1 are adb reverse;
        // turlink.test is a name the emulator's hosts file points at 10.0.2.2.
        assertEquals(listOf("10.0.2.2", "localhost", "127.0.0.1", "turlink.test"), cleartextHosts)
    }
}
