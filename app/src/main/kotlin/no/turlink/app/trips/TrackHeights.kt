package no.turlink.app.trips

import no.turlink.app.recording.HeightFix
import no.turlink.app.recording.Numbers

/*
 * The heights of a finished trip as the screens draw and count them (R44): smoothed run by run between breaks, by the points'
 * times. The points and the track themselves keep what was recorded.
 */

/** The places' heights, one run for each unbroken stretch, as the smoothing and the ascent take them. */
internal fun heightRuns(points: List<DevicePoint>): List<List<HeightFix>> {
    val runs = mutableListOf<MutableList<HeightFix>>()
    points.forEach {
        if (it.newSegment || runs.isEmpty()) runs += mutableListOf<HeightFix>()
        runs.last() += HeightFix(it.ele, it.timeMs)
    }
    return runs
}

/** The height to show at each of [points], null where a place has none. */
internal fun shownHeights(points: List<DevicePoint>): List<Double?> = heightRuns(points).flatMap(Numbers::smoothed)

/** The places of a track as the server (or the copy kept of it) has it. */
internal fun ServerTrack.points(): List<DevicePoint> {
    val breaks = starts.toSet()
    return lon.indices.map { DevicePoint(lon[it], lat[it], ele.getOrNull(it), it in breaks, t.getOrNull(it)) }
}

/** The height to show at each point of the track. */
internal fun ServerTrack.shownHeights(): List<Double?> = shownHeights(points())
