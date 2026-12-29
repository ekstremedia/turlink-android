package no.turlink.app.account

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * How a login is kept: encrypted, readable only with the same key, and never as plain text.
 *
 * A software AES key stands in for the Android Keystore's, which does not exist on the JVM; the
 * envelope code under test is the same.
 */
class SessionStoreTest {
    private val session = Session("tok-synthetic-1", AccountUser(42, "Mari Berg", "mariberg", "mari@example.com"))

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `a session survives being written and read back`() {
        val key = newKey()
        val cipher = SessionCipher { key }

        val envelope = cipher.encrypt(AccountJson.encode(session))

        assertEquals(session, AccountJson.session(JSONObject(cipher.decrypt(envelope)!!)))
    }

    @Test
    fun `what is stored shows neither the token nor the email`() {
        val key = newKey()

        val envelope = SessionCipher { key }.encrypt(AccountJson.encode(session))

        assertFalse(envelope.contains(session.token))
        assertFalse(envelope.contains("mari"))
    }

    @Test
    fun `every write uses a fresh nonce`() {
        val key = newKey()
        val cipher = SessionCipher { key }

        assertNotEquals(cipher.encrypt("same text"), cipher.encrypt("same text"))
    }

    @Test
    fun `a changed, cut or foreign envelope reads as nothing`() {
        val key = newKey()
        val cipher = SessionCipher { key }
        val envelope = cipher.encrypt("secret")
        val (nonce, sealed) = envelope.split('.')
        val oneBitOff = Base64.getDecoder().decode(sealed).also { it[0] = (it[0].toInt() xor 1).toByte() }

        assertNull(cipher.decrypt(nonce + "." + Base64.getEncoder().encodeToString(oneBitOff)))
        assertNull(cipher.decrypt(envelope.substringBefore('.')))
        assertNull(cipher.decrypt(""))
        assertNull(cipher.decrypt("not base64.at all!"))
        assertNull(SessionCipher { newKey() }.decrypt(envelope))
    }

    @Test
    fun `a session printed in a log shows no token`() {
        assertFalse(session.toString().contains(session.token))
        assertFalse("$session".contains("mari"))
    }
}
