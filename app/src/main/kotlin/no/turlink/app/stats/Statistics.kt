package no.turlink.app.stats

/** One server bucket. A measured zero and a sensor that was never read are different. */
data class Values(
    val distance: Long,
    val time: Long,
    val steps: Long?,
    val climb: Long?,
    val calories: Long? = null,
) {
    /** The metric buttons use the same indices as the web ridge and the API's values array. */
    operator fun get(measure: Int): Long? =
        when (measure) {
            0 -> distance
            1 -> time
            2 -> steps
            3 -> climb
            4 -> calories
            else -> error("Unknown walking measure")
        }
}

/** Distinct contributing walks, then those with steps and those with climb, for this period alone. */
data class Coverage(
    val total: Int,
    val steps: Int,
    val climb: Int,
)

/** A local calendar date. A walk spanning midnight contributes to both days but starts only once. */
data class Day(
    val date: String,
    val values: Values,
    val starts: Int,
    val coverage: Coverage,
)

/** A record chosen before rounding. Its target is a trip UUID for distance and height, a date otherwise. */
data class Best(
    val value: Long,
    val target: String,
)

/** The first Monday and last Sunday of the longest run of weeks with a walk start. */
data class Streak(
    val weeks: Int,
    val start: String,
    val end: String,
)

/** The owner's all-time records. Each can be missing independently. */
data class Records(
    val distance: Best?,
    val height: Best?,
    val climb: Best?,
    val steps: Best?,
    val streak: Streak?,
)

/** Active recordings with points and the latest one's details. None contributes to the totals. */
data class Unfinished(
    val uuid: String,
    val distanceM: Long,
    val lastFixMs: Long,
    val count: Int,
)

/** GET stats, with days in ascending date order and each month's 24 hourly distances in metres. */
data class Overview(
    val days: List<Day>,
    val months: Map<String, List<Long>>,
    val coverage: Map<String, Coverage>,
    val records: Records,
    val unfinished: Unfinished?,
)

/** A walk's contribution to one date, beside the length of the entire, unfiltered recording. */
data class Walk(
    val uuid: String,
    val name: String?,
    val distanceM: Long,
    val wholeM: Long,
    val beganEarlier: Boolean,
)

/** Sparse local hours and the walks that contributed to this date. */
data class DayDetail(
    val hours: Map<Int, Values>,
    val walks: List<Walk>,
)

/** GET stats/months/{month}. Only days with walking hours are present. */
data class Detail(
    val month: String,
    val days: Map<String, DayDetail>,
)
