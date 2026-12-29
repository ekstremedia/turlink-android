package no.turlink.app.trips

import no.turlink.app.recording.Cut
import no.turlink.app.recording.Original

/**
 * The places of a trip this device holds, as the map and the review draw them: the originals **outside the hidden zones** (R19), and
 * a new segment after a stretch that was left out or after a pause, so that no line crosses a zone. The originals themselves, and
 * the person's own GPX file, keep every fix; this is only what is drawn. What was cut off the trip ([Cut], R44) is left out as well.
 */
object DeviceTracks {
    /**
     * The fixes of a walk as the server is given them, for [TrimTrack]: a stretch that is hidden is not in it, and breaks the track. A zone's
     * stretch is not told of (R19).
     */
    fun sent(originals: List<Original>): List<TrimFix> {
        var before: Original? = null
        return originals.mapNotNull { original ->
            val gap = original.gap || before?.hidden == true
            before = original
            if (original.hidden) null else original.fix.let { TrimFix(it.lat, it.lon, it.ele, it.t, it.speed, gap) }
        }
    }

    fun points(
        originals: List<Original>,
        cut: Cut? = null,
    ): List<DevicePoint> {
        val points = ArrayList<DevicePoint>(originals.size)
        var skipped = false
        for (original in originals) {
            if (cut?.keeps(original.n) == false) continue
            if (original.hidden) {
                skipped = true
                continue
            }
            val fix = original.fix
            points += DevicePoint(fix.lon, fix.lat, fix.ele, newSegment = original.gap || (skipped && points.isNotEmpty()), timeMs = fix.t)
            skipped = false
        }
        return points
    }
}
