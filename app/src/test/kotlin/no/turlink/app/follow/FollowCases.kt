package no.turlink.app.follow

import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.ServerTrack
import org.json.JSONArray
import org.json.JSONObject

/** A walk of the core's `follow.json` as the follow service gets it: a kept route, and the positions as they come. */
class FollowCase(
    val route: CachedRoute,
    val fixes: List<Pair<Double, Double>>,
)

/** The core's cases by name, for the tests of what is built on [no.turlink.app.trips.Follower] (its own test runs them all). */
object FollowCases {
    fun named(part: String): FollowCase {
        val text = checkNotNull(javaClass.classLoader?.getResourceAsStream("follow.json")).bufferedReader().readText()
        val case = JSONObject(text).getJSONArray("follow").objects().single { part in it.getString("name") }
        val segments = case.getJSONArray("segments").let { all -> (0 until all.length()).map { all.getJSONArray(it).places() } }
        val places = segments.flatten()
        val starts = segments.runningFold(0) { at, segment -> at + segment.size }.dropLast(1)
        val track = ServerTrack(places.map { it.second }, places.map { it.first }, places.map { null }, starts)
        val fixes = case.getJSONArray("fixes").objects().map { it.getDouble("lat") to it.getDouble("lon") }
        return FollowCase(CachedRoute("case", "Runde", 1, null, null, null, track), fixes)
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun JSONArray.places() = (0 until length()).map { getJSONArray(it).getDouble(0) to getJSONArray(it).getDouble(1) }
}
