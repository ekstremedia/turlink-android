package no.turlink.app.ui.map

/** A visit count and its colour on the map and in Layers. */
internal data class HeatStop(
    val visits: Int,
    val colour: Int,
)

/** R30. Both the map and the scale interpolate linearly between counts and clamp at twelve visits. */
internal val HEAT_STOPS =
    listOf(
        HeatStop(1, 0xff37a6ff.toInt()),
        HeatStop(2, 0xff3677e8.toInt()),
        HeatStop(3, 0xff7057d1.toInt()),
        HeatStop(4, 0xffb143a3.toInt()),
        HeatStop(6, 0xffe83563.toInt()),
        HeatStop(8, 0xffef2f35.toInt()),
        HeatStop(12, 0xffeb2e12.toInt()),
    )

/** Public routes recede under the heatmap without changing the underlying terrain. */
internal const val HEAT_ROUTE = 0xff4e6358.toInt()
internal const val HEAT_NAMED = 0.60f
internal const val HEAT_PLAIN = 0.40f
