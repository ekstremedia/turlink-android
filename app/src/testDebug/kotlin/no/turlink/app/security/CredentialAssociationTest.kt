package no.turlink.app.security

import android.content.Context
import android.content.pm.PackageManager
import android.util.JsonReader
import android.util.JsonToken
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Pins the app's side of Digital Asset Links for the passkey routes in the web's `docs/passkeys.md`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CredentialAssociationTest {
    /** Checks that application metadata resolves to the sole credential association with turlink.no. */
    @Test
    fun `the merged application points to the site's Digital Asset Links file`() {
        val androidNamespace = "http://schemas.android.com/apk/res/android"
        val manifest = File("build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml")
        val document =
            DocumentBuilderFactory
                .newInstance()
                .apply { isNamespaceAware = true }
                .newDocumentBuilder()
                .parse(manifest)
        val metadata = document.getElementsByTagName("meta-data")
        val name = "asset_statements"
        val declarations =
            (0 until metadata.length).map { metadata.item(it) as Element }.filter {
                it.getAttributeNS(androidNamespace, "name") == name
            }
        assertEquals("exactly one asset_statements declaration in the merged manifest", 1, declarations.size)
        val declaration = declarations.single()
        assertEquals("application", declaration.parentNode.nodeName)
        assertEquals("@string/asset_statements", declaration.getAttributeNS(androidNamespace, "resource"))

        // Resolve the compiled string as a credential provider would, including Android's quote escaping.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val flags = PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())
        val application = context.packageManager.getApplicationInfo(context.packageName, flags)
        val resourceId = application.metaData?.getInt(name) ?: 0
        assertNotEquals("application metadata must contain a resource ID", 0, resourceId)
        JsonReader(context.getString(resourceId).reader()).use { json ->
            json.beginArray()
            json.beginObject()
            assertEquals("include", json.nextName())
            assertEquals("https://turlink.no/.well-known/assetlinks.json", json.nextString())
            json.endObject()
            json.endArray()
            assertEquals(JsonToken.END_DOCUMENT, json.peek())
        }
    }
}
