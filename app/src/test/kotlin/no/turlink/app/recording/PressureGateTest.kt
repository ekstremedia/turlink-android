package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The barometer's samples before they become a height (R44): a single bad one is dropped, a real change is never held for long. */
class PressureGateTest {
    private val gate = PressureGate()
    private var atNs = 0L

    /** The pressure some metres above where it is 955 hPa (near enough at this height). */
    private fun up(metres: Double) = 955.0 - metres / 8.75

    /** A sample [afterMs] after the one before (a barometer's normal rate is some five a second). */
    private fun sample(
        metres: Double,
        afterMs: Long = 200,
    ): Double? {
        atNs += afterMs * 1_000_000
        return gate.take(up(metres), atNs)
    }

    /** A gate that has been reading level air. */
    private fun settled() {
        sample(0.0)
        sample(0.0)
    }

    private fun assertUsed(
        metres: Double,
        used: Double?,
    ) = assertEquals(up(metres), used!!, 1e-9)

    @Test
    fun `a single bad sample is dropped and the one before stands`() {
        settled()
        assertUsed(0.0, sample(26.0))
        assertUsed(0.0, sample(0.0))
        assertUsed(1.0, sample(1.0))
    }

    @Test
    fun `a sample 10 m from the one before is used at once, one further off waits for the next`() {
        settled()
        assertUsed(9.9, sample(9.9))
        assertUsed(9.9, sample(20.5))
    }

    @Test
    fun `a change that stays is taken by the second sample of it`() {
        settled()
        assertUsed(0.0, sample(40.0))
        assertUsed(40.0, sample(40.0))
    }

    @Test
    fun `a change that goes on is taken by the second sample of it`() {
        settled()
        assertUsed(0.0, sample(-15.0))
        assertUsed(-30.0, sample(-30.0))
    }

    @Test
    fun `two bad samples on either side of the one before are both dropped`() {
        settled()
        assertUsed(0.0, sample(30.0))
        assertUsed(0.0, sample(-30.0))
        assertUsed(0.0, sample(0.0))
    }

    @Test
    fun `a descent as fast as a skier's is never held, sample by sample`() {
        settled()
        // 30 m a second is 6 m a sample.
        (1..20).forEach { assertUsed(-6.0 * it, sample(-6.0 * it)) }
    }

    @Test
    fun `after more than two seconds without a sample there is no reading before`() {
        settled()
        assertUsed(300.0, sample(300.0, afterMs = 2_001))
    }

    @Test
    fun `two seconds apart is still the same stretch`() {
        settled()
        assertUsed(0.0, sample(300.0, afterMs = 2_000))
    }

    @Test
    fun `the first sample is used when the next is near it`() {
        assertNull(sample(0.0))
        assertUsed(1.0, sample(1.0))
    }

    @Test
    fun `a bad first sample is never used`() {
        assertNull(sample(40.0))
        assertNull(sample(0.0))
        assertUsed(0.0, sample(0.0))
    }

    @Test
    fun `samples far apart in time are each used as they are`() {
        assertNull(sample(0.0))
        assertUsed(50.0, sample(50.0, afterMs = 5_000))
    }

    @Test
    fun `a sample that is no pressure at all is dropped`() {
        settled()
        atNs += 200_000_000
        assertUsed(0.0, gate.take(Double.NaN, atNs))
        assertUsed(0.0, sample(0.0))
    }
}
