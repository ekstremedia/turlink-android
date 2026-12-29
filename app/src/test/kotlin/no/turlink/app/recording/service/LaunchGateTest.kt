package no.turlink.app.recording.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only the app's own notifications may ask `MainActivity` (which is exported) to finish a walk or take it up again. */
class LaunchGateTest {
    private class Memory : LaunchStore {
        var secret: String? = null
        var used: List<String> = emptyList()

        override fun secret() = secret

        override fun saveSecret(value: String) {
            secret = value
        }

        override fun used() = used

        override fun saveUsed(ids: List<String>) {
            used = ids
        }
    }

    private var counter = 0
    private val store = Memory()
    private val gate = LaunchGate(store) { "t${++counter}" }

    @Test
    fun `an intent from our own notification is accepted once`() {
        val (secret, id) = gate.mint()

        assertTrue(gate.accept(secret, id))
        // The recents overview hands the task's first intent to a new activity: the same request is not answered again.
        assertFalse(gate.accept(secret, id))
    }

    @Test
    fun `an intent from another app has no secret or the wrong one, and is refused`() {
        val (secret, id) = gate.mint()

        assertFalse(gate.accept(null, id))
        assertFalse(gate.accept("guess", id))
        assertFalse(gate.accept(secret, null))
        // A refused try does not use the id up.
        assertTrue(gate.accept(secret, id))
    }

    @Test
    fun `parsing believes a request only from our own notification and asks nothing for a plain launch`() {
        val (secret, id) = gate.mint()

        assertEquals(null, gate.parse(finish = true, resume = false, secret = "guess", id = id))
        assertEquals(null, gate.parse(finish = false, resume = false, secret = secret, id = id))
        assertEquals(true to false, gate.parse(finish = true, resume = false, secret = secret, id = id))
        assertEquals("replayed", null, gate.parse(finish = true, resume = false, secret = secret, id = id))
        val (_, next) = gate.mint()
        assertEquals(false to true, gate.parse(finish = false, resume = true, secret = secret, id = next))
    }

    @Test
    fun `before any notification was made there is no secret and nothing is accepted`() {
        assertFalse(gate.accept("anything", "id"))
    }

    @Test
    fun `the secret is made once and kept, and every build has its own launch id`() {
        val (first, a) = gate.mint()
        val (second, b) = gate.mint()

        assertEquals(first, second)
        assertNotEquals(a, b)
        assertEquals(first, store.secret)
    }

    @Test
    fun `only the latest ids are remembered, so that the list stays small`() {
        val (secret, _) = gate.mint()
        repeat(100) { assertTrue(gate.accept(secret, "id$it")) }

        assertTrue(store.used.size <= 64)
        assertTrue("the oldest id is forgotten", gate.accept(secret, "id0"))
        assertFalse(gate.accept(secret, "id99"))
    }
}
