package no.turlink.app.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import no.turlink.app.account.InMemorySessionStore
import no.turlink.app.account.MARI
import no.turlink.app.account.Session
import no.turlink.app.account.SessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who is signed in, as the upload, the library and the recorder read it: sealed by the Keystore, so never on the caller's thread. */
class SessionLoginSourceTest {
    /** A store that remembers the thread each read was made on. */
    private class Spy(
        private val inner: SessionStore,
    ) : SessionStore by inner {
        val threads = mutableListOf<String>()

        override fun read(): Session? {
            threads += Thread.currentThread().name
            return inner.read()
        }
    }

    @Test
    fun `the login is read on the io dispatcher, whichever thread asks`() {
        val spy = Spy(InMemorySessionStore(Session("tok", MARI)))
        val source = SessionLoginSource(spy)
        // The thread that asks: the test's own, a stand-in for a main thread or a recorder's scope.
        val asking = Thread.currentThread().name
        val login = runBlocking { source.current() }
        assertEquals("tok", login!!.token)
        assertEquals("a${MARI.id}", login.owner)
        assertEquals(1, spy.threads.size)
        assertTrue("read on $asking", spy.threads.single() != asking)
        assertTrue(spy.threads.single(), spy.threads.single().startsWith("DefaultDispatcher-worker"))
    }

    @Test
    fun `a device with no login has none, and the dispatcher is the caller's to choose in a test`() =
        runTest {
            assertNull(SessionLoginSource(InMemorySessionStore(null), Dispatchers.Unconfined).current())
        }

    @Test
    fun `the account whose login ended by itself is named as the owner of its walks`() =
        runTest {
            val store = InMemorySessionStore(Session("tok", MARI))
            val source = SessionLoginSource(store, Dispatchers.Unconfined)
            assertNull(source.ended())
            store.end(MARI.id)
            assertNull(source.current())
            assertEquals("a${MARI.id}", source.ended())
        }
}
