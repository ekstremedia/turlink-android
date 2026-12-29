package no.turlink.app.follow

import no.turlink.app.trips.AlongRoute
import no.turlink.app.trips.DrawnRoute
import no.turlink.app.trips.Guide
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.Ways

/** What one position says, whatever the route is. */
internal class Told(
    val seen: Whereabouts,
    val strayed: Boolean,
    val returned: Boolean,
    /** They have come to the end of the route. */
    val arrived: Boolean = false,
    val goal: Guide.ToGoal? = null,
)

/**
 * The route under somebody's feet, as [FollowSession] asks it: a line with two ends ([LineGround]), or the lines of one that branches
 * ([BranchingGround]). The core has a rule for each, and here each is with what is drawn of it.
 */
internal sealed interface Ground {
    /** The route as it is drawn. */
    val segments: List<List<LonLatPoint>>

    /** Null where there is no one way through it. */
    val way: OneWay?

    /** The metres of it that have been walked. */
    val walkedM: Double

    fun fix(
        lat: Double,
        lon: Double,
    ): Told?

    /** Chooses a goal, or none, and says how it stands with it. */
    fun aim(goal: Guide.Goal?): Guide.ToGoal? = null

    /** The goal a press at a place on the map stands for. */
    fun goalNear(at: LonLatPoint): Guide.Goal? = null

    /** What has been walked, as it is drawn. */
    fun walked(): List<List<LonLatPoint>>

    /** From where the person is to the goal, as it is drawn. */
    fun towards(
        from: AlongRoute,
        goal: Guide.ToGoal,
    ): List<List<LonLatPoint>> = emptyList()
}

private fun Guide.Nearest.place() = LonLatPoint(lon, lat)

/** A trip, a reviewed outing, or a marked route that is one line. */
internal class LineGround(
    private val guide: Guide,
    override val segments: List<List<LonLatPoint>>,
    /** It is drawn as the way out, and comes back over the same ground. */
    returns: Boolean,
) : Ground {
    override val way = OneWay(guide.lengthM, guide.closed)
    private val drawn = DrawnRoute(segments, guide.lengthM, guide.closed, returns)

    override val walkedM get() = guide.walked.sumOf { it.toM - it.fromM }

    override fun fix(
        lat: Double,
        lon: Double,
    ): Told? =
        guide.fix(lat, lon)?.let {
            val along = Along(it.status.alongM, it.toStartM, it.toEndM)
            Told(Whereabouts(it.nearest.awayM, it.nearest.place(), it.off, along), it.strayed, it.returned, it.status.arrived, it.goal)
        }

    override fun aim(goal: Guide.Goal?) = guide.aim(goal)?.goal

    override fun goalNear(at: LonLatPoint) = guide.goalNear(at.lat, at.lon)

    override fun walked() = drawn.walked(guide.walked.map { place(it.fromM) to place(it.toM) })

    override fun towards(
        from: AlongRoute,
        goal: Guide.ToGoal,
    ) = drawn.towards(from, goal)

    private fun place(alongM: Double) = AlongRoute(alongM, guide.place(alongM))
}

/** A marked route that branches, has no plain order or lies in loose parts: nothing of it is an end, and nobody arrives (R27). */
internal class BranchingGround(
    private val ways: Ways,
    /** As the lines [ways] was made of, one for one: a stretch that ends in a junction is not to be found on another line. */
    override val segments: List<List<LonLatPoint>>,
) : Ground {
    override val way: OneWay? = null

    override val walkedM get() = ways.walked.sumOf { it.toM - it.fromM }

    override fun fix(
        lat: Double,
        lon: Double,
    ): Told? = ways.fix(lat, lon)?.let { Told(Whereabouts(it.nearest.awayM, it.nearest.place(), it.off), it.strayed, it.returned) }

    override fun walked() =
        ways.walked.groupBy { it.line }.flatMap { (line, stretches) ->
            DrawnRoute(listOf(segments[line]), ways.lengthM(line), closed = false, returns = false)
                .walked(stretches.map { place(line, it.fromM) to place(line, it.toM) })
        }

    private fun place(
        line: Int,
        alongM: Double,
    ) = AlongRoute(alongM, checkNotNull(ways.place(line, alongM)))
}
