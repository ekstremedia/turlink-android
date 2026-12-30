package no.turlink.app.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyStoreException
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * What the store does when the key misbehaves, with a fake keystore: a login that cannot be read for
 * a moment must survive the moment; one that can never be read again must not be kept to fail on
 * every start; and a key that fails on every use is thrown away and made again.
 */
class SealedSessionStoreTest {
    private val session = Session("tok-synthetic-1", AccountUser(42, "Mari Berg", "mariberg", "mari@example.com"))

    /** The disk: one string, as the preferences file keeps it. */
    private class MemorySlot : EnvelopeSlot {
        var value: String? = null

        override fun get() = value

        override fun put(value: String) {
            this.value = value
        }

        override fun remove() {
            value = null
        }
    }

    /** A keystore with one key that can be made to fail, lost or replaced. */
    private class FakeKeystore {
        var key: SecretKey = newKey()
        var failure: Throwable? = null
        var discarded = 0

        /** Fails with [failure] only until the key is discarded, as a broken key does. */
        fun supply(): SecretKey {
            failure?.let { throw it }
            return key
        }

        fun discard() {
            discarded++
            key = newKey()
            failure = null
        }

        companion object {
            fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
    }

    private val slot = MemorySlot()
    private val keystore = FakeKeystore()
    private val mark = MemorySlot()
    private val store = SealedSessionStore(slot, mark, SessionCipher(keystore::supply), keystore::discard)

    @Test
    fun `a written login is read back`() {
        store.write(session)

        assertEquals(session, store.read())
    }

    @Test
    fun `a keystore that cannot answer for a moment does not cost the login`() {
        store.write(session)
        val stored = slot.value
        keystore.failure = ProviderException("keystore busy")

        assertNull(store.read())

        // Kept, not wiped: the next start reads it once the keystore answers again.
        assertEquals(stored, slot.value)
        keystore.failure = null
        assertEquals(session, store.read())
    }

    @Test
    fun `a keystore that cannot be opened at all is a moment too, not a crash`() {
        store.write(session)
        keystore.failure = KeyStoreException("could not open", IOException("io"))

        assertNull(store.read())
        assertNotNull(slot.value)
    }

    @Test
    fun `a login sealed by a key that is gone is wiped, because it can never be read`() {
        store.write(session)
        keystore.key = FakeKeystore.newKey()

        assertNull(store.read())

        assertNull(slot.value)
    }

    @Test
    fun `a changed or foreign envelope is wiped`() {
        slot.value = "AAAA.BBBB"

        assertNull(store.read())

        assertNull(slot.value)
    }

    @Test
    fun `a login that decrypts to something that is not a login is wiped`() {
        slot.value = SessionCipher(keystore::supply).encrypt("""{"token":42}""")

        assertNull(store.read())

        assertNull(slot.value)
    }

    @Test
    fun `a key that fails on every use is thrown away and made again, and the login is written`() {
        keystore.failure = ProviderException("key permanently broken")

        store.write(session)

        assertEquals(1, keystore.discarded)
        assertEquals(session, store.read())
    }

    @Test
    fun `when even a new key fails the login is not stored at all`() {
        slot.value = "something old"
        val alwaysFails =
            SealedSessionStore(slot, mark, SessionCipher { throw ProviderException("no keystore") }, keystore::discard)

        alwaysFails.write(session)

        // Never in plain text, and never an old login kept as if it were this one.
        assertNull(slot.value)
        assertTrue(keystore.discarded >= 1)
    }

    @Test
    fun `clearing forgets the login`() {
        store.write(session)

        store.clear()

        assertNull(slot.value)
        assertNull(store.read())
    }

    @Test
    fun `a login that ended by itself is forgotten, and whose it was is known until somebody logs in or out`() {
        assertNull(store.ended())
        val ways = listOf<Pair<String, () -> Unit>>("a login" to { store.write(session) }, "a log out" to { store.clear() })
        for ((what, forgets) in ways) {
            store.write(session)
            store.end(42)

            assertNull(store.read())
            assertNull(slot.value)
            assertEquals(42L, store.ended())

            forgets()
            assertNull(what, store.ended())
        }
    }

    @Test
    fun `a login that can no longer be read says nothing of whose it was`() {
        store.write(session)
        keystore.key = FakeKeystore.newKey()

        assertNull(store.read())

        assertNull(store.ended())
    }
}
