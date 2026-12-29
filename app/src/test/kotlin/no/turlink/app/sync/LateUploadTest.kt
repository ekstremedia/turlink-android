package no.turlink.app.sync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Clock
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.Walk
import no.turlink.app.recording.WalkStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the late note is due (R46), in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class LateUploadTest {
    private class Rig(
        private val scope: TestScope,
    ) {
        val stores = MemoryStores()

        /** Added to the test's time: the wall clock moved, by hand. */
        var skew = 0L
        val clock = Clock { START + scope.currentTime + skew }
        var late = false
        private var job: Job? = null

        suspend fun trip(
            uuid: String,
            owner: String = "a1",
            build: (Walk) -> Walk = { it },
        ) = stores.walks.putWalk(
            build(Walk(uuid = uuid, owner = owner, startedAtMs = START, endedAtMs = START, running = false)),
        )

        suspend fun sent(uuid: String) = stores.walks.updateWalk(uuid) { it.copy(endSent = true) }

        /** The model's part: whatever changed, the watch starts again. A new [LateUpload] each time, as after a restart. */
        fun look(
            canSend: Boolean = true,
            owner: String = "a1",
            walks: WalkStore = stores.walks,
        ) {
            stop()
            job = scope.launch { LateUpload(walks, clock).watch(owner, canSend) { late = it } }
            scope.runCurrent()
        }

        /** The process dies, or the model is cleared. */
        fun stop() {
            job?.cancel()
            job = null
        }

        fun pass(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    private fun rig(block: suspend Rig.() -> Unit) =
        runTest {
            val rig = Rig(this)
            rig.block()
            rig.stop()
        }

    @Test
    fun `due ten minutes after the trip is first seen waiting, not a moment before`() =
        rig {
            trip("w1")
            look()
            pass(TEN - 1)
            assertFalse(late)
            pass(1)
            assertTrue(late)
        }

    @Test
    fun `a trip that ended long before it was finished is not late at once`() =
        rig {
            // "Still recording?" ends a walk where the movement ended, and a restart's Stop at its last fix.
            trip("w1") { it.copy(endedAtMs = START - 3 * 60 * MINUTE) }
            look()
            assertFalse(late)
        }

    @Test
    fun `a process that dies does not start the ten minutes over`() =
        rig {
            trip("w1")
            look()
            pass(6 * MINUTE)
            stop()
            pass(2 * MINUTE)
            look()
            pass(2 * MINUTE - 1)
            assertFalse(late)
            pass(1)
            assertTrue(late)
        }

    @Test
    fun `without a network it may use it is silent, and counts from the network's return`() =
        rig {
            trip("w1")
            look()
            pass(9 * MINUTE)
            look(canSend = false)
            pass(60 * MINUTE)
            assertFalse(late)

            look()
            pass(TEN - 1)
            assertFalse(late)
            pass(1)
            assertTrue(late)

            look(canSend = false)
            assertFalse(late)
        }

    @Test
    fun `a network that comes and goes never adds up`() =
        rig {
            trip("w1")
            repeat(6) {
                look()
                pass(9 * MINUTE)
                look(canSend = false)
                pass(MINUTE)
                assertFalse(late)
            }
        }

    @Test
    fun `each trip waits for itself, and the note goes when the late one is sent`() =
        rig {
            trip("w1")
            look()
            pass(9 * MINUTE)
            trip("w2")
            look()
            pass(30_000)
            sent("w1")
            look()
            pass(30_000)
            assertFalse("the first one's time must not be the second one's", late)
            pass(9 * MINUTE)
            assertTrue(late)
            trip("w3")
            look()
            assertTrue(late)
            sent("w2")
            look()
            assertFalse(late)
        }

    @Test
    fun `a running walk, a sent, refused or gone trip and another account's are not counted`() =
        rig {
            trip("running") { it.copy(running = true, endedAtMs = null) }
            trip("sent") { it.copy(endSent = true) }
            trip("refused") { it.copy(failed = UploadFailure.REJECTED) }
            trip("gone") { it.copy(failed = UploadFailure.GONE) }
            trip("theirs", owner = "a2")
            look()
            pass(60 * MINUTE)
            assertFalse(late)
        }

    @Test
    fun `a guest is told nothing`() =
        rig {
            trip("w1", owner = Owners.GUEST)
            look(owner = Owners.GUEST)
            pass(60 * MINUTE)
            assertFalse(late)
        }

    @Test
    fun `an account that was left starts over`() =
        rig {
            trip("w1")
            look()
            pass(TEN)
            stop()
            LateUpload(stores.walks, clock).forget("a1")
            pass(MINUTE)
            look()
            assertFalse(late)
            pass(TEN)
            assertTrue(late)
        }

    @Test
    fun `a clock that was set back counts from now, not from the future`() =
        rig {
            trip("w1")
            look()
            stop()
            skew = -24 * 60 * MINUTE
            look()
            pass(TEN)
            assertTrue(late)
        }

    @Test
    fun `a store that cannot be read says nothing`() =
        rig {
            trip("w1")
            val damaged =
                object : WalkStore by stores.walks {
                    override suspend fun meta(
                        owner: Owner,
                        name: String,
                    ): String = error("damaged")
                }
            look(walks = damaged)
            pass(60 * MINUTE)
            assertFalse(late)
        }

    private companion object {
        const val START = 1_000_000_000_000L
        const val MINUTE = 60_000L
        const val TEN = 10 * MINUTE
    }
}
