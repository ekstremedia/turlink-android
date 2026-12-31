package no.turlink.app.map

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.MapLayer
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RadarMode
import no.turlink.app.sync.Login
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The layers panel's choices follow the account (R25a, "The map's choices" of `docs/app-api.md`), as the web's `map-choices.ts`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapChoiceSyncTest {
    private val mari = Owners.account(1)
    private val kari = Owners.account(2)
    private var login: Login? = Login("synthetic-token", mari)
    private val unsent = MemoryUnsentChoices()

    /** Each request's token and `map` object, and the status it is answered with. */
    private val sent = mutableListOf<Pair<String, Map<String, Any>>>()
    private var status = 200
    private var whileSending: suspend () -> Unit = {}

    private val sync =
        MapChoiceSync(unsent, { login }) { token, choices ->
            sent += token to choices
            whileSending()
            status
        }

    @Test
    fun `only what a press changed is a choice, under the account's keys`() {
        val before = DeviceSettings()
        assertEquals(mapOf("paths" to true), MapChoices.pressed(before, before.copy(paths = true)))
        assertEquals(mapOf("routes" to false), MapChoices.pressed(before, before.copy(routes = false)))
        assertEquals(before.copy(routes = false, paths = true), MapChoices.apply(before, mapOf("routes" to false, "paths" to true)))
        assertEquals(mapOf("contours" to true), MapChoices.pressed(before, before.copy(contours = true)))
        assertEquals(
            mapOf("layer" to "satellite", "heat_friends" to true),
            MapChoices.pressed(before, before.copy(layer = MapLayer.SATELLITE, heatFriends = true)),
        )
        // What is not a choice of the panel stays on the device.
        assertEquals(emptyMap<String, Any>(), MapChoices.pressed(before, before.copy(screenOn = false, creditsRead = true)))
    }

    @Test
    fun `R54 radar stays on the device across account changes`() {
        val before = DeviceSettings()
        for (mode in RadarMode.entries) {
            val chosen = before.copy(radar = mode)
            assertEquals(emptyMap<String, Any>(), MapChoices.pressed(before, chosen))
            assertEquals(chosen, MapChoices.apply(chosen, mapOf("radar" to true)))
        }
    }

    @Test
    fun `the warnings' switches are the account's choices too, off where it never chose (R52)`() {
        val before = DeviceSettings()
        val on = before.copy(avalanche = true, flood = true, landslide = true)
        assertEquals(mapOf("avalanche" to true, "flood" to true, "landslide" to true), MapChoices.pressed(before, on))
        val answer = JSONObject("""{"settings":{"map":{"avalanche":true,"landslide":true}}}""")
        val shown = MapChoices.apply(before, MapChoices.of(answer))
        assertEquals(listOf(true, false, true), listOf(shown.avalanche, shown.flood, shown.landslide))
    }

    @Test
    fun `an account that never chose contour lines leaves them off, and one that did has them`() {
        // The server leaves out what was never chosen, so the app's own default holds.
        fun shown(map: String) = MapChoices.apply(DeviceSettings(), MapChoices.of(JSONObject("""{"settings":{"map":$map}}""")))

        assertFalse(shown("""{"paths":true}""").contours)
        assertTrue(shown("""{"contours":true}""").contours)
    }

    @Test
    fun `a signed-in person's press is sent at once, that key alone, and then forgotten`() =
        runBlocking {
            sync.chose(mari, mapOf("paths" to true))
            sync.flush()
            assertEquals(listOf("synthetic-token" to mapOf<String, Any>("paths" to true)), sent)
            assertEquals(emptyMap<String, Any>(), unsent.get(mari))
        }

    @Test
    fun `a guest's press is never sent, not even after a login`() =
        runBlocking {
            login = null
            sync.chose(Owners.GUEST, mapOf("paths" to true))
            sync.flush()
            login = Login("synthetic-token", mari)
            sync.flush()
            assertEquals(emptyList<Pair<String, Map<String, Any>>>(), sent)
        }

    @Test
    fun `a choice that could not be sent waits under its account and goes with the next one`() =
        runBlocking {
            status = 0
            sync.chose(mari, mapOf("huts" to false))
            sync.flush()
            assertEquals(mapOf<String, Any>("huts" to false), unsent.get(mari))
            // Another account on the device sends nothing of it.
            login = Login("other-token", kari)
            sync.flush()
            assertEquals(1, sent.size)

            login = Login("synthetic-token", mari)
            status = 200
            sync.chose(mari, mapOf("peaks" to false))
            sync.flush()
            assertEquals(mapOf<String, Any>("huts" to false, "peaks" to false), sent.last().second)
            assertEquals(emptyMap<String, Any>(), unsent.get(mari))
        }

    @Test
    fun `a refused choice stays on the device and is not sent for ever`() =
        runBlocking {
            status = 422
            sync.chose(mari, mapOf("paths" to true))
            sync.flush()
            sync.flush()
            assertEquals(1, sent.size)
            assertEquals(emptyMap<String, Any>(), unsent.get(mari))
        }

    @Test
    fun `a choice changed again while it is on its way is still sent`() =
        runBlocking {
            val arrived = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            whileSending = {
                if (sent.size == 1) {
                    arrived.complete(Unit)
                    answer.await()
                }
            }
            sync.chose(mari, mapOf("paths" to true))
            val first = launch { sync.flush() }
            arrived.await()
            sync.chose(mari, mapOf("paths" to false))
            val second = launch(start = CoroutineStart.UNDISPATCHED) { sync.flush() }
            answer.complete(Unit)
            first.join()
            second.join()
            assertEquals(listOf(true, false), sent.map { it.second["paths"] })
            assertEquals(emptyMap<String, Any>(), unsent.get(mari))
        }

    @Test
    fun `the account's choices are shown, and one still unsent wins over the older one there`() {
        unsent.set(mari, mapOf("paths" to false))
        val choices = sync.adopt(mari, mapOf("paths" to true, "huts" to false, "layer" to "satellite", "wind" to true))
        val shown = MapChoices.apply(DeviceSettings(), choices)
        assertEquals(DeviceSettings(huts = false, layer = MapLayer.SATELLITE), shown)
    }

    @Test
    fun `what was pressed while the account's answer was on its way is not undone by it`() =
        runBlocking {
            sync.chose(mari, mapOf("paths" to true))
            sync.flush()
            assertEquals(mapOf<String, Any>("peaks" to false), sync.adopt(mari, mapOf("paths" to false, "peaks" to false)))
            // Another device's change is shown at the next account read.
            assertEquals(mapOf<String, Any>("paths" to false), sync.adopt(mari, mapOf("paths" to false)))
        }

    @Test
    fun `a value this app does not know is left alone`() {
        val before = DeviceSettings(layer = MapLayer.SATELLITE)
        assertEquals(before, MapChoices.apply(before, mapOf("layer" to "streets", "paths" to "yes")))
    }

    @Test
    fun `the choices are read from the account's answer, and an answer without any has none`() {
        val body = JSONObject("""{"settings":{"share_gpx":false,"map":{"paths":true,"layer":"satellite"}}}""")
        assertEquals(mapOf<String, Any>("paths" to true, "layer" to "satellite"), MapChoices.of(body))
        assertEquals(emptyMap<String, Any>(), MapChoices.of(JSONObject("""{"settings":{}}""")))
        assertEquals(emptyMap<String, Any>(), MapChoices.of(null))
    }

    @Test
    fun `unsent choices are kept over a restart, and a deleted account's are removed`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("test_choices", Context.MODE_PRIVATE)
        PreferencesUnsentChoices(prefs).set(mari, mapOf("paths" to true, "layer" to "outdoor"))
        val again = PreferencesUnsentChoices(prefs)
        assertEquals(mapOf<String, Any>("paths" to true, "layer" to "outdoor"), again.get(mari))
        assertEquals(emptyMap<String, Any>(), again.get(kari))
        MapChoiceSync(again, { null }) { _, _ -> 200 }.forget(mari)
        assertEquals(emptyMap<String, Any>(), PreferencesUnsentChoices(prefs).get(mari))
    }

    @Test
    fun `the request is PATCH me with what was pressed and nothing else`() =
        runBlocking {
            LoopbackHttpServer().use { server ->
                server.answer = ScriptedAnswer(200, "{}")
                val status = httpMapChoices("${server.url}/api/", "0.1.0")("tok", mapOf("paths" to true)).status
                assertEquals(200, status)
                val request = server.requests.single()
                assertEquals("PATCH", request.method)
                assertEquals("/api/me", request.path)
                assertEquals("Bearer tok", request.headers["authorization"])
                assertEquals("""{"settings":{"map":{"paths":true}}}""", request.body)
            }
        }
}
