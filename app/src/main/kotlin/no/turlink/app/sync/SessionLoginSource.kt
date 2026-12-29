package no.turlink.app.sync

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.account.SessionStore
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners

/**
 * Who is signed in, read from the sealed login at every request (`KeystoreSessionStore`): the owner of a walk is `a<id>` of the
 * account that was signed in when it was recorded, and a request is made only with that account's own token. Blocks (the
 * Keystore): [Uploader] and the library call it off the main thread.
 *
 * A login that is not on the device is `null`: a guest, or a person who signed out, sends nothing.
 */
class SessionLoginSource(
    private val store: SessionStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : LoginSource {
    // Read on [io] whoever asks: the recorder, the library and the worker are not all on a thread that may block.
    override suspend fun current(): Login? = withContext(io) { store.read()?.let { Login(it.token, Owners.account(it.user.id)) } }

    override suspend fun ended(): Owner? = withContext(io) { store.ended()?.let(Owners::account) }
}
