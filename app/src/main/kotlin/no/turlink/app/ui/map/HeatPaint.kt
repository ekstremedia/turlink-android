package no.turlink.app.ui.map

/** The number of distinct walks along one stretch. Width and additional glow are in dp at zoom 11. */
internal data class HeatStop(
    val visits: Int,
    val colour: Int,
    val width: Float,
    val glow: Float,
)

/** R30. Both the map and the scale interpolate linearly between counts and clamp at twelve visits. */
internal val HEAT_STOPS =
    listOf(
        HeatStop(1, 0xff7139ac.toInt(), 1.9f, 0f),
        HeatStop(2, 0xffb026c9.toInt(), 2.4f, 3f),
        HeatStop(3, 0xffd61fa8.toInt(), 2.9f, 5f),
        HeatStop(4, 0xfff0246e.toInt(), 3.4f, 7f),
        HeatStop(6, 0xfff5333f.toInt(), 4f, 9f),
        HeatStop(8, 0xfffa4b1e.toInt(), 4.6f, 11f),
        HeatStop(12, 0xffff7d00.toInt(), 5.4f, 13f),
    )

/** The outdoor map below the heat and above the ground. Satellite keeps its original contrast. */
internal const val HEAT_VEIL = 0xfff6f9f1.toInt()
internal const val VEIL_OPACITY = 0.42f
internal const val HEAT_ROUTE = 0xff4e6358.toInt()
internal const val HEAT_NAMED = 0.60f
internal const val HEAT_PLAIN = 0.40f
