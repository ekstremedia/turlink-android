package no.turlink.app.social

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The flyover's ten-minute view code is kept in memory across a rotation (so turning the phone does not make a new one and spend the
 * server's count of them), for a little less than its life, for the one trip, and never after a failure or a [ViewCodeKeeper.clear].
 */
class ViewCodeKeeperTest {
    private var now = 0L
    private var minted = 0
    private var next: String? = "code-1"
    private val keeper =
        ViewCodeKeeper({ now }) { _ ->
            minted++
            next?.also { next = "code-${minted + 1}" }
        }

    @Test
    fun `a rotation asks again and gets the same code without a new one being made`() =
        runTest {
            assertEquals("code-1", keeper.get("trip-a"))
            now += 30_000
            assertEquals("code-1", keeper.get("trip-a"))
            assertEquals(1, minted)
        }

    @Test
    fun `a code too old to be safe to use is made again, and so is one for another trip or one asked for as fresh`() =
        runTest {
            assertEquals("code-1", keeper.get("trip-a"))
            now += ViewCodeKeeper.KEEP_MS + 1
            assertEquals("a code about to run out is not handed out", "code-2", keeper.get("trip-a"))
            assertEquals("another trip is not the kept one", "code-3", keeper.get("trip-b"))
            assertEquals("Retry asks for a fresh one", "code-4", keeper.get("trip-b", fresh = true))
            assertEquals(4, minted)
        }

    @Test
    fun `a failure is not kept, and clearing forgets the code`() =
        runTest {
            next = null
            assertNull(keeper.get("trip-a"))
            next = "code-2"
            assertEquals("the next ask tries again", "code-2", keeper.get("trip-a"))
            keeper.clear()
            next = "code-9"
            assertEquals("code-9", keeper.get("trip-a"))
        }
}
