package no.turlink.app.recording

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Hidden zones (decisions 19 to 21; R19 to R21 of `docs/map-screen.md`): a circle a person draws around somewhere they do not
 * want a trip to show, kept **only on this device**. A fix inside one is never queued for upload, so it never leaves the
 * phone: the zone is not sent, not logged, not backed up, and the server only ever learns a break in a track.
 *
 * The cut is made with a **shifted** circle (R20): a centre moved by a random amount, fixed when the zone is made, and a radius
 * widened by that amount, so the circle contains the one that was drawn but its edge is not a constant distance from the real
 * centre. The shift is kept as a bearing and a **fraction** of the radius, so a resize keeps it in 0.3 to 0.6. A port of
 * `resources/js/record/zones.ts`, pinned by the same tables (`ZonesTest`).
 */
object Zones {
    /** The smallest and the largest circle a person may draw, in metres (decision 19). */
    const val MIN_RADIUS_M = 100
    const val MAX_RADIUS_M = 1000

    /** The shift is this part of the radius: a fraction chosen evenly between the two (the contract's choice, R20). */
    const val SHIFT_MIN = 0.3
    const val SHIFT_MAX = 0.6

    /** A radius a zone may have: a whole number of metres from 100 to 1000. A number that is not one (NaN) is the largest. */
    fun clampRadius(radius: Double): Int = if (radius.isNaN()) MAX_RADIUS_M else min(MAX_RADIUS_M, max(MIN_RADIUS_M, radius.roundToInt()))

    /**
     * A zone with its shift drawn now and kept for good. [random] gives numbers in [0, 1): the first is the direction, evenly
     * over 360 degrees, the second the length.
     */
    fun create(
        id: Long,
        at: LatLon,
        radius: Double,
        name: String? = null,
        random: () -> Double,
    ): Zone {
        val bearing = random() * 360.0
        val fraction = SHIFT_MIN + (SHIFT_MAX - SHIFT_MIN) * random()
        // As the web's `newZone`: a radius that is not a number is kept as it is (NaN), and a zone with no usable radius cuts every
        // place (`insideCut`), so a zone made from a broken gesture hides too much and never nothing.
        val kept = if (radius.isNaN()) Double.NaN else clampRadius(radius).toDouble()
        return Zone(id, at.lat, at.lon, kept, name, bearing, fraction)
    }

    /** A circle in the plane of the cut: its centre and radius in metres. */
    data class Circle(
        val centre: LatLon,
        val radius: Double,
    )

    /**
     * The circle the cut uses: the zone's centre moved by its shift (`fraction` of the radius, towards `bearing`), `radius + shift`
     * wide, so it always contains the drawn one. A stored zone that lost its shift (or holds something that is not a number)
     * must cut **more**, never nothing: a NaN radius makes every comparison false and would let home go up. The widest shift is
     * the safe default (the drawn circle is always inside it), a missing bearing is north, and a fraction outside the contract's
     * range is brought into it.
     */
    fun cutCircle(zone: Zone): Circle {
        val fraction = if (zone.shiftFraction.isFinite()) zone.shiftFraction.coerceIn(SHIFT_MIN, SHIFT_MAX) else SHIFT_MAX
        val bearing = if (zone.shiftBearing.isFinite()) zone.shiftBearing else 0.0
        val length = fraction * zone.radius
        return Circle(moved(LatLon(zone.lat, zone.lon), bearing, length), zone.radius + length)
    }

    /** `from` moved [metres] in the direction [bearing], by the flat step that is exact enough under a kilometre. */
    private fun moved(
        from: LatLon,
        bearing: Double,
        metres: Double,
    ): LatLon {
        val rad = bearing * PI / 180.0
        return LatLon(
            from.lat + metres * cos(rad) / Geodesy.METRES_PER_DEGREE,
            from.lon + metres * sin(rad) / (Geodesy.METRES_PER_DEGREE * cos(from.lat * PI / 180.0)),
        )
    }

    /** Validate the stored centre before shifting. A valid shift can cross the date line or a pole. */
    internal fun checkedCircle(zone: Zone): Circle? {
        if (zone.lat !in -90.0..90.0 || zone.lon !in -180.0..180.0) return null
        if (zone.radius !in MIN_RADIUS_M.toDouble()..MAX_RADIUS_M.toDouble()) return null
        return cutCircle(zone).takeIf { it.centre.lat.isFinite() && it.centre.lon.isFinite() }
    }

    /** A damaged zone pauses sending just like a zone store that could not be read. */
    internal fun usable(zones: List<Zone>?): Boolean = zones != null && zones.all { checkedCircle(it) != null }

    /** An uncertain comparison hides a new fix but cannot authorize deleting an existing one. */
    private fun Circle.contains(
        place: LatLon,
        metres: Metres,
    ): Boolean? {
        val distance = metres.between(centre, place)
        if (!distance.isFinite() || distance < 0) return null
        return distance <= radius
    }

    /** Hide fixes inside or on the cut circle, and any fix whose safety we cannot determine. */
    fun insideCut(
        zone: Zone,
        place: LatLon,
        metres: Metres,
    ): Boolean = checkedCircle(zone)?.contains(place, metres) ?: true

    /** Whether any of [zones] cuts [place]. */
    fun insideAny(
        zones: Collection<Zone>,
        place: LatLon,
        metres: Metres,
    ): Boolean = zones.any { insideCut(it, place, metres) }

    /** What `GET trips/{uuid}?fields=seq` answers of a track: parallel arrays, one entry per point, in `seq` order. */
    class SeqTrack(
        val seq: List<Int>,
        val lat: List<Double>,
        val lon: List<Double>,
    )

    /**
     * The stretches of an uploaded track that [zone] would have cut, as `seq` ranges (both ends included), one for each run of
     * points that follow each other inside the cut circle: what `DELETE trips/{uuid}/points?ranges=` is told (R21). The ranges
     * speak in `seq`, which is not the index when a stretch was deleted before. Null stops cleanup without deleting this trip.
     */
    fun stretchesInside(
        track: SeqTrack,
        zone: Zone,
        metres: Metres,
    ): List<SeqRange>? {
        val circle = checkedCircle(zone) ?: return null
        val ranges = mutableListOf<SeqRange>()
        var from: Int? = null
        for (i in track.seq.indices) {
            val cut = circle.contains(LatLon(track.lat[i], track.lon[i]), metres) ?: return null
            if (cut && from == null) from = track.seq[i]
            if (!cut && from != null) {
                ranges += SeqRange(from, track.seq[i - 1])
                from = null
            }
        }
        if (from != null) ranges += SeqRange(from, track.seq.last())
        return ranges
    }
}
