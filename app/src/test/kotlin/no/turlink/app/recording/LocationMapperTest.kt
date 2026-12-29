package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the phone's location becomes in the contract's point (`docs/app-api.md`, "One point"): ranges kept, nothing invented. */
class LocationMapperTest {
    private fun raw(
        lat: Double = 61.6365,
        lon: Double = 8.3135,
        accuracy: Double? = 12.0,
    ) = RawLocation(
        timeMs = 1_700_000_000_000L,
        lat = lat,
        lon = lon,
        mslAltitudeM = 1450.0,
        accuracyM = accuracy,
        verticalAccuracyM = 4.0,
        speedMps = 1.3,
        bearingDeg = 271.5,
    )

    private val mapper = LocationMapper(AltitudeFilter())

    @Test
    fun `a good location becomes a fix with the phone's own numbers`() {
        val fix = mapper.fix(raw())!!
        assertEquals(1_700_000_000_000L, fix.t)
        assertEquals(61.6365, fix.lat, 0.0)
        assertEquals(8.3135, fix.lon, 0.0)
        assertEquals(1450.0, fix.ele!!, 0.0)
        assertEquals(12.0, fix.hAcc!!, 0.0)
        assertEquals(4.0, fix.vAcc!!, 0.0)
        assertEquals(1.3, fix.speed!!, 0.0)
        assertEquals(271.5, fix.bearing!!, 0.0)
    }

    @Test
    fun `a place outside the earth or not a number is no fix at all`() {
        assertNull(mapper.fix(raw(lat = 91.0)))
        assertNull(mapper.fix(raw(lat = Double.NaN)))
        assertNull(mapper.fix(raw(lon = -180.5)))
        assertNull(mapper.fix(raw(lon = Double.POSITIVE_INFINITY)))
    }

    @Test
    fun `a value the contract has no room for is left out, never clamped`() {
        val odd =
            raw(accuracy = -1.0).copy(
                verticalAccuracyM = Double.NaN,
                speedMps = -2.0,
                bearingDeg = 400.0,
            )
        val fix = mapper.fix(odd)!!
        assertNull(fix.hAcc)
        assertNull(fix.vAcc)
        assertNull(fix.speed)
        assertNull(fix.bearing)
    }

    @Test
    fun `a bearing of exactly 360 is north and a negative one is left out`() {
        assertEquals(0.0, mapper.fix(raw().copy(bearingDeg = 360.0))!!.bearing!!, 0.0)
        assertNull(mapper.fix(raw().copy(bearingDeg = -0.5))!!.bearing)
    }

    @Test
    fun `without a sea level height the ellipsoid height is never used as one`() {
        val fix = mapper.fix(raw().copy(mslAltitudeM = null, altitudeEllipsoidM = 1490.0))!!
        assertNull(fix.ele)
    }

    @Test
    fun `the barometer's reading carries the height between two satellite heights`() {
        val smoothed = LocationMapper(AltitudeFilter())
        smoothed.fix(raw().copy(mslAltitudeM = 500.0), pressureHpa = 955.0)
        val second = smoothed.fix(raw().copy(mslAltitudeM = 515.0), pressureHpa = 954.0)!!
        assertEquals(508.3, second.ele!!, 1.0)
    }
}
