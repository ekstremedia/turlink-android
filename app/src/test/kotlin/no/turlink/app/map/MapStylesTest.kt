package no.turlink.app.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.MapLayer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the map draws when the server's style cannot be read, and how the satellite layer's photographs are kept out of the cache. */
@OptIn(ExperimentalCoroutinesApi::class)
class MapStylesTest {
    @Test
    fun `without the server's style the map gets a local empty one, so the line, the dot and the camera still work`() {
        val choice = MapStyles.choose(null)
        assertTrue(choice.fallback)

        val style = JSONObject(choice.json)
        assertEquals(8, style.getInt("version"))
        assertEquals("background", style.getJSONArray("layers").getJSONObject(0).getString("type"))
        assertEquals(0, style.getJSONObject("sources").length())
    }

    /** Else a quick tile of the style that comes after it asks for its letters at no address, and they never come ("Start" and "Slutt" were gone). */
    @Test
    fun `the empty style names the letters where the server's styles have them, and no other address`() {
        val site = "https://turlink.no"
        val served = JSONObject(StyleAddress.absolute("""{"glyphs":"/map/glyphs/{fontstack}/{range}.pbf"}""", site)).getString("glyphs")
        val empty = MapStyles.choose(null, "$site/").json
        assertEquals(served, JSONObject(empty).getString("glyphs"))
        assertEquals("one address, the site's own", 1, empty.split("://").size - 1)
        // Nothing is written on it, so nothing is asked for there.
        assertFalse(empty.contains("symbol"))
    }

    @Test
    fun `a style that was read is used as it is`() {
        val choice = MapStyles.choose("""{"version":8}""")
        assertFalse(choice.fallback)
        assertEquals("""{"version":8}""", choice.json)
    }

    /** A tile cache that records what it was asked and answers when the test says. */
    private class FakeCache : TileCache {
        val calls = mutableListOf<String>()
        var holdAnswers = false
        var failing = false
        private val waiting = mutableListOf<() -> Unit>()

        private fun answer(done: (Boolean) -> Unit) {
            if (holdAnswers) waiting += { done(!failing) } else done(!failing)
        }

        override fun clear(done: (Boolean) -> Unit) {
            calls += "clear"
            answer(done)
        }

        override fun limit(
            bytes: Long,
            done: (Boolean) -> Unit,
        ) {
            calls += "limit=$bytes"
            answer(done)
        }

        fun release() {
            waiting.toList().also { waiting.clear() }.forEach { it() }
        }
    }

    @Test
    fun `the satellite style waits until the cache is emptied and set to nothing`() =
        runTest {
            val cache = FakeCache().apply { holdAnswers = true }
            val guard = CacheGuard(cache, defaultBytes = 50)

            val ready = async { guard.prepare(MapLayer.SATELLITE) }
            runCurrent()
            assertFalse("the style was set before the cache answered", ready.isCompleted)
            assertEquals(listOf("clear"), cache.calls)

            cache.release()
            runCurrent()
            assertEquals(listOf("clear", "limit=0"), cache.calls)
            cache.release()
            runCurrent()
            assertTrue(ready.await())
        }

    @Test
    fun `leaving the satellite layer empties the photographs again before the cache is let to grow`() =
        runTest {
            val cache = FakeCache()
            val guard = CacheGuard(cache, defaultBytes = 50)
            guard.prepare(MapLayer.SATELLITE)
            cache.calls.clear()

            assertTrue(guard.prepare(MapLayer.OUTDOOR))

            assertEquals(listOf("clear", "limit=50"), cache.calls)
        }

    @Test
    fun `the outdoor layer from the start only sets the size, and asks twice for nothing`() =
        runTest {
            val cache = FakeCache()
            val guard = CacheGuard(cache, defaultBytes = 50)

            guard.prepare(MapLayer.OUTDOOR)
            guard.prepare(MapLayer.OUTDOOR)

            assertEquals(listOf("limit=50", "limit=50"), cache.calls)
        }

    @Test
    fun `a cache that cannot be emptied does not let the satellite style load`() =
        runTest {
            val cache = FakeCache().apply { failing = true }
            val guard = CacheGuard(cache, defaultBytes = 50)

            assertFalse(guard.prepare(MapLayer.SATELLITE))
            // The outdoor layer does not depend on it.
            assertTrue(guard.prepare(MapLayer.OUTDOOR))
        }
}
