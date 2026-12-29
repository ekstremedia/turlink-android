package no.turlink.app.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What the manifest asks the phone for, pinned (D26): each permission is here for a reason written beside it in the
 * manifest, and the ones that would change what the app is (background location, the phone's identity) are refused. The one wake
 * lock of our own is for a live sharing only (D72), and the source scan below pins that one file takes it. The merged manifest is
 * pinned too.
 */
class RecordingManifestTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()
    private val permissions = Regex("""<uses-permission android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()

    @Test
    fun `the app asks for exactly these permissions`() {
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_LOCATION",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.ACTIVITY_RECOGNITION",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                // Following a route buzzes once at going off it and twice at arriving (D32).
                "android.permission.VIBRATE",
                // Kept awake only while the walk is shared live (D72).
                "android.permission.WAKE_LOCK",
            ),
            permissions,
        )
    }

    @Test
    fun `our own manifest has no background location and no phone state`() {
        listOf("ACCESS_BACKGROUND_LOCATION", "READ_PHONE_STATE", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE").forEach {
            assertFalse("$it must not be asked for", manifest.contains(it))
        }
    }

    /**
     * The manifest the phone gets is ours merged with every library's, and a library may add a permission we never wrote. These are
     * the ones that are added, each with who adds it: the biometric and credentials libraries ask for the fingerprint, and
     * WorkManager's constraints read the Wi-Fi state (its wake lock permission is one we now ask for ourselves). Anything else
     * appearing here is a new library the person's phone will ask about: decide it, then add it.
     */
    @Test
    fun `the merged manifest adds only the libraries' known permissions and never the refused ones`() {
        val merged = File("build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml")
        assertTrue("the merged manifest is made by processDebugManifest first", merged.exists())
        val all = Regex("""<uses-permission android:name="([^"]+)"""").findAll(merged.readText()).map { it.groupValues[1] }.toSet()

        val added = all - permissions - "no.turlink.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        assertEquals(
            setOf(
                "android.permission.ACCESS_WIFI_STATE",
                "android.permission.USE_BIOMETRIC",
                "android.permission.USE_FINGERPRINT",
            ),
            added,
        )
        listOf("ACCESS_BACKGROUND_LOCATION", "READ_PHONE_STATE", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE").forEach { refused ->
            assertFalse("$refused must not be in the merged manifest", all.any { it.endsWith(refused) })
        }
    }

    @Test
    fun `the service is private, of type location, and the boot receiver is private too`() {
        val service = manifest.substringAfter("<service").substringBefore("/>")
        assertTrue(service.contains("""android:name=".recording.service.RecordingService""""))
        assertTrue(service.contains("""android:exported="false""""))
        assertTrue(service.contains("""android:foregroundServiceType="location""""))
        val receiver = manifest.substringAfter("<receiver").substringBefore("</receiver>")
        assertTrue(receiver.contains("""android:exported="false""""))
        assertEquals(1, Regex("<action ").findAll(receiver).count())
    }

    @Test
    fun `the follow service is private, of type location, and asks for nothing the recording does not`() {
        val services = manifest.split("<service").drop(1).map { it.substringBefore(">") }
        assertEquals(3, services.size)
        // The third never runs: AppCompat reads a flag on it, to keep the chosen language before Android 13 (D46).
        val language = services.single { it.contains("AppLocalesMetadataHolderService") }
        assertTrue(language.contains("""android:enabled="false"""") && language.contains("""android:exported="false""""))
        val follow = services.single { it.contains(".follow.FollowService") }
        assertTrue(follow.contains("""android:exported="false""""))
        assertTrue(follow.contains("""android:foregroundServiceType="location""""))
        // The same two permissions carry both services: no background location, and no new foreground type.
        assertFalse(manifest.contains("FOREGROUND_SERVICE_DATA_SYNC"))
        assertEquals(1, Regex("FOREGROUND_SERVICE_LOCATION").findAll(manifest).count())
    }

    @Test
    fun `only the live sharing takes a wake lock, always with a time limit, and nothing asks for the background location`() {
        val code =
            File("src/main/kotlin")
                .walkTopDown()
                .filter { it.extension == "kt" }
                .associate { source -> source.name to source.readLines().filterNot { isComment(it) } }
        val locking = code.filterValues { lines -> lines.any { it.contains("WakeLock") } }.keys
        assertEquals(setOf("SharingAwake.kt"), locking)
        assertTrue(code.getValue("SharingAwake.kt").any { it.contains("acquire(TIMEOUT_MS)") })
        assertFalse(code.getValue("SharingAwake.kt").any { it.contains("acquire()") })
        assertTrue(code.values.none { lines -> lines.any { it.contains("ACCESS_BACKGROUND_LOCATION") } })
    }

    private fun isComment(line: String): Boolean = line.trim().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") }
}
