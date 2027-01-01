package no.turlink.app.ui.map

import androidx.annotation.DrawableRes
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import no.turlink.app.R
import no.turlink.app.map.Locate
import no.turlink.app.map.LocateMode
import no.turlink.app.map.MapDetails
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderState
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.TurLinkSwitch
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular
import no.turlink.app.ui.theme.wordsAtStart

/** The colours the map's own panes use that Material has no name for: the record button, the position, the zone (the contract's tokens). */
object MapColours {
    val Route = Color(0xFFD4491B)

    /** The walk's circle while recording: the web's `--record` red, clearer beside [Paused]'s amber than [Route] is (D51). */
    val Recording = Color(0xFFC4271C)

    /** One's own walk and one's own place (the web's `--walk`): apart from [Follow] on the map, and in the bar that is its legend (R27). */
    val Walk = Color(0xFF1668C8)
    val Zone = Color(0xFF7A4BD1)
    val Start = Color(0xFF118355)
    val Track = Color(0xFF12634A)

    /** The route that is followed, wide and under one's own line (R27): the web's `--follow`. */
    val Follow = Color(0xFFA21F8E)

    /** The marked routes of the finder: the web's `--found-route`. */
    val Found = Color(0xFF8A2F6B)

    /** The coolest line on the heatmap (R30). */
    val Heat = Color(0xFF7139AC)

    /** The north end of the compass needle. */
    val North = Color(0xFFD93A2B)
    val RecordFill = Color(0xFFFFC162)
    val RecordText = Color(0xFF10291F)

    /** The walk's circle while paused: amber in both themes, where the light theme's accent is green. */
    val Paused = Color(0xFFFFC162)

    /** The walk's empty ring while waiting for GPS: ink, which carries no state's colour. */
    val Waiting = Color(0xFF102F26)
}

private val PaneShape = RoundedCornerShape(13.dp)
internal val ToolSize = 44.dp

/** What a tool's card has round it, for a finger's 48 dp. */
internal val ToolRim = 2.dp

/** Between two cards of the tools: 8 dp as they are seen, with the [ToolRim] of each. */
internal val ToolGap = 4.dp

/** From one tool that stands alone to the next, across or down. */
internal val ToolStep = ToolSize + ToolRim * 2 + ToolGap

/** What the tools take from the right edge: what stands beside them ends this far in. */
internal val ToolStrip = 54.dp

/**
 * A pane over the map: the surface, a hairline and a shadow. The web's panes are glass that blurs what is behind them; Compose has no
 * backdrop blur on every version this app runs on, and without it the map's names show through the words. So the app's panes let nothing
 * through (D92, noted in `docs/map-screen.md`).
 */
@Composable
internal fun Pane(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = PaneShape,
    /** False where [modifier] draws the pane's ground, hairline and shadow itself, as while one grows ([grownGround]). */
    ground: Boolean = true,
    /** What its ground has round what it holds: a sheet's reaches under the phone's own bar ([toTheEdges]). */
    around: PaddingValues = NothingAround,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = if (ground) shape else RectangleShape,
        color = if (ground) MaterialTheme.colorScheme.surface else Color.Transparent,
        border = if (ground) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        shadowElevation = if (ground) 8.dp else 0.dp,
    ) {
        Box(Modifier.padding(around), propagateMinConstraints = true) { content() }
    }
}

internal val NothingAround = PaddingValues(0.dp)

/** The upper corners of a sheet at the foot of a phone. */
internal val SheetShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)

/** What a sheet or a list has between its edge and its words, whichever it is. */
internal val SheetInset = 16.dp

/** For a panel's cross in a row that keeps [SheetInset]: its room for a finger ends at the panel's edge, and what is drawn of it near the inset. */
internal val CrossAtEdge = Modifier.offset(x = SheetInset)

/**
 * A sheet at the foot of a phone, from edge to edge and down to the bar or, where there is none, to the end of the screen: it is laid [around]
 * wider and lower than the place it is given and takes no more room for it. What it holds keeps within that place (`Pane(around = …)`).
 */
internal fun Modifier.toTheEdges(around: PaddingValues): Modifier =
    layout { measurable, constraints ->
        val left = around.calculateLeftPadding(layoutDirection).roundToPx()
        val wide = constraints.maxWidth + left + around.calculateRightPadding(layoutDirection).roundToPx()
        val low = around.calculateBottomPadding().roundToPx()
        val high = if (constraints.hasBoundedHeight) constraints.maxHeight + low else constraints.maxHeight
        val placed = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide, maxHeight = high))
        layout(constraints.maxWidth, (placed.height - low).coerceAtLeast(0)) { placed.place(-left, 0) }
    }

/** The running clock the numbers read: it moves once a second while it is composed and [running]. */
@Composable
internal fun rememberNow(running: Boolean = true): Long {
    val now by produceState(System.currentTimeMillis(), running) {
        while (running) {
            value = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now
}

/** A 44 dp tool in a pane. Its wrapper reserves the 48 dp Android touch target. */
@Composable
internal fun ToolButton(
    onClick: () -> Unit,
    description: String,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    state: String? = null,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.minimumInteractiveComponentSize(), contentAlignment = Alignment.Center) {
        Pane { ToolFace(onClick, description, tag, enabled, state, content = content) }
    }
}

/** One tool's square without a ground of its own: [ToolButton] and the joined group of the tools give it one. */
@Composable
private fun ToolFace(
    onClick: () -> Unit,
    description: String,
    tag: String,
    enabled: Boolean = true,
    state: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            modifier
                .size(ToolSize)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics {
                    contentDescription = description
                    if (state != null) stateDescription = state
                }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides
                MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
        ) { content() }
    }
}

// ----------------------------------------------------------------------------------------------------------------------
// The icons the web has no drawing of; every other one is the web's own ([WebIcon])

@Composable
internal fun Glyph(
    kind: Glyphs,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        when (kind) {
            // An arrow head that points up the screen: the way the person faces.
            Glyphs.Facing ->
                drawPath(
                    Path().apply {
                        moveTo(w * 0.5f, h * 0.06f)
                        lineTo(w * 0.88f, h * 0.9f)
                        lineTo(w * 0.5f, h * 0.7f)
                        lineTo(w * 0.12f, h * 0.9f)
                        close()
                    },
                    tint,
                )
            Glyphs.Compass ->
                listOf(MapColours.North to 0.02f, tint.copy(alpha = 0.45f) to 0.98f).forEach { (colour, tip) ->
                    drawPath(
                        Path().apply {
                            moveTo(w * 0.5f, h * tip)
                            lineTo(w * 0.66f, h * 0.5f)
                            lineTo(w * 0.34f, h * 0.5f)
                            close()
                        },
                        colour,
                    )
                }
        }
    }
}

/** What a [Glyph] shows. */
internal enum class Glyphs { Facing, Compass }

/** "On" or "Off" in the app's language, for what a screen reader says of a switch or a toggle. */
@Composable
internal fun onOffText(on: Boolean): String = stringResource(if (on) R.string.map_state_on else R.string.map_state_off)

// ----------------------------------------------------------------------------------------------------------------------
// The tools

/** Zoom in and Zoom out, wherever they stand ([zoomAmongTools]); each is dimmed at its end of the range. */
internal data class ZoomButtons(
    val onIn: () -> Unit,
    val onOut: () -> Unit,
    val canIn: Boolean,
    val canOut: Boolean,
)

/**
 * Whether the tools have room for the zoom buttons in a window this wide, and this [high] between the system's bars; where they have not, the
 * layers panel has them. The web's limits (`.map-tool-zoom` in its `map.css`) are 480 px, and 640 px where it is under 360 px wide. The app
 * needs more height, since its compass is among the tools: with Fit too in a review, and Satellite's credits open, they take 624 dp.
 * It goes by the size alone and not by what is on the map, so that the buttons do not come and go while walking (D88).
 */
internal fun zoomAmongTools(
    wide: Dp,
    high: Dp,
): Boolean = high > 632.dp && (wide >= 360.dp || high > 640.dp)

/** Whether the compass is among the tools: while the map is turned or tilted, and as long as it turns with the person, also as it passes north. */
internal fun compassShown(
    locate: LocateMode,
    camera: CameraInfo?,
): Boolean = locate == LocateMode.FACING || camera?.turned == true

/** How far the middle of the layers button is under the top of the tools, for what grows out of it. My position is over it where they stand [alone]. */
internal fun layersUnderTop(alone: Boolean): Dp = ToolRim + ToolSize / 2 + if (alone) ToolSize + DividerDefaults.Thickness else 0.dp

/**
 * The tools at the map's top right: Layers, Zoom in, Zoom out and Share this view in the main group (`map-tools`), under it the tools a
 * state brings, and last the compass, which only the app has. The main group is nearest the corner the column stands in, so that none of
 * its tools moves when another comes or goes. The foot of the map is left to what is read there (D92).
 *
 * On a phone that follows a route ([alone]) the header is away and the map comes first: My position is the first of the main group, and Share
 * this view is in the layers panel (R27).
 */
@Composable
internal fun Tools(
    locate: LocateMode,
    camera: CameraInfo?,
    onNorth: () -> Unit,
    /** Fit is a tool of the review; a followed route has "Show the whole route" in its sheet. */
    fit: Boolean,
    onFit: () -> Unit,
    /** Full screen: the button that ends it and My position, whose places in the panel and the header are away (R38). */
    fullscreen: Boolean,
    onFullscreen: () -> Unit,
    onLocate: () -> Unit,
    satellite: Boolean,
    onLayers: () -> Unit,
    /** Null where the layers panel has them ([zoomAmongTools]). */
    zoom: ZoomButtons?,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    /** For the layers button alone. */
    layersButton: Modifier = Modifier,
    /** Only a saved radar has a shortcut. The eye hides the rain and leaves this tool in place. */
    radar: MapRadar? = null,
    radarButton: Modifier = Modifier,
    alone: Boolean = false,
    /** A sheet leaves a low screen a strip of map: the compass stands beside the tools and not under them, and nothing is shared of a strip. */
    inStrip: Boolean = false,
) {
    val locateTool: @Composable (Boolean) -> Unit = { joined ->
        val tint = if (locate == LocateMode.OFF) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.secondary
        val name = stringResource(R.string.map_locate_label)
        if (joined) {
            val following = Locate.following(locate)
            val ground = if (following) Modifier.background(LocalLook.current.selected) else Modifier
            ToolFace(onLocate, name, "map-locate", state = locateState(locate), modifier = ground) { LocateIcon(locate, tint) }
        } else {
            ToolButton(onLocate, name, "map-locate", state = locateState(locate)) { LocateIcon(locate, tint) }
        }
    }
    val compass: @Composable (Boolean, Modifier) -> Unit = { here, room ->
        MotionPane(
            visible = here && compassShown(locate, camera),
            enter = Motion.growIn(),
            exit = Motion.shrinkAway(),
        ) {
            ToolButton(onNorth, stringResource(R.string.map_tools_north), "map-compass", room) {
                // The needle is not kept with the leaving button: it points where north is now, which on the way out is straight up.
                Glyph(Glyphs.Compass, modifier = Modifier.rotate(-(camera?.bearing ?: 0.0).toFloat()))
            }
        }
    }
    val extra: @Composable () -> Unit = {
        MotionPane(visible = fullscreen, enter = Motion.growIn(), exit = Motion.shrinkAway()) {
            Column(Modifier.padding(top = ToolGap), verticalArrangement = Arrangement.spacedBy(ToolGap)) {
                ToolButton(onFullscreen, stringResource(R.string.map_tools_full_exit), "map-fullscreen", state = onOffText(true)) {
                    WebIcon(R.drawable.ic_web_minimize_2)
                }
                if (!alone) locateTool(false)
            }
        }
        MotionPane(visible = fit, enter = Motion.growIn(), exit = Motion.shrinkAway()) {
            ToolButton(
                onFit,
                stringResource(R.string.map_tools_fit),
                "map-fit",
                Modifier.padding(top = ToolGap),
            ) { WebIcon(R.drawable.ic_web_scan) }
        }
    }
    val main: @Composable () -> Unit = {
        // One card with a line between its tools, as the web's group.
        Box(Modifier.padding(ToolRim).testTag("map-tools"), contentAlignment = Alignment.Center) {
            Pane {
                Column(Modifier.width(ToolSize)) {
                    val grow = expandVertically(Motion.pane()) + Motion.fade()
                    val shrink = shrinkVertically(Motion.pane()) + Motion.fadeAway()
                    MotionPane(visible = alone, enter = grow, exit = shrink) {
                        Column {
                            locateTool(true)
                            HorizontalDivider()
                        }
                    }
                    ToolFace(
                        onLayers,
                        stringResource(R.string.map_layers_open),
                        "map-layers",
                        state = stringResource(if (satellite) R.string.map_layers_satellite else R.string.map_layers_outdoor),
                        modifier = layersButton,
                    ) { WebIcon(R.drawable.ic_web_layers) }
                    MotionPane(radar, enter = grow, exit = shrink) { layer ->
                        Column {
                            HorizontalDivider()
                            ToolFace(
                                layer::toggleVisibility,
                                stringResource(R.string.map_radar_switch),
                                "map-radar-toggle",
                                state = onOffText(layer.on),
                                modifier = if (layer.on) radarButton.background(LocalLook.current.selected) else radarButton,
                            ) { WebIcon(R.drawable.ic_web_cloud_rain) }
                        }
                    }
                    if (zoom != null) {
                        HorizontalDivider()
                        ToolFace(zoom.onIn, stringResource(R.string.map_tools_zoom_in), "map-zoom-in", enabled = zoom.canIn) {
                            WebIcon(R.drawable.ic_web_plus)
                        }
                        HorizontalDivider()
                        ToolFace(zoom.onOut, stringResource(R.string.map_tools_zoom_out), "map-zoom-out", enabled = zoom.canOut) {
                            WebIcon(R.drawable.ic_web_minus)
                        }
                    }
                    // Share this view, the last of the tools as on the web.
                    MotionPane(visible = !alone && !inStrip, enter = grow, exit = shrink) {
                        Column {
                            HorizontalDivider()
                            ToolFace(onShare, stringResource(R.string.map_tools_share), "map-view-share") {
                                WebIcon(R.drawable.ic_web_share_2)
                            }
                        }
                    }
                }
            }
        }
    }
    // The tools that are always there, then what a state brings.
    Row(modifier) {
        compass(inStrip, Modifier.padding(end = ToolGap))
        Column(horizontalAlignment = Alignment.End) {
            main()
            extra()
            compass(!inStrip, Modifier.padding(top = ToolGap))
        }
    }
}

/** How a walk stands, as the bar and the circle in full screen say it: the contract's `data-state` and the words. */
internal enum class WalkStatus(
    val state: String,
    @androidx.annotation.StringRes val words: Int,
) {
    WAITING("waiting", R.string.map_status_waiting),
    RECORDING("recording", R.string.map_status_recording),
    PAUSED("paused", R.string.map_status_paused),
    ;

    companion object {
        /** Null while no walk is recorded or paused. */
        fun of(walk: RecorderState): WalkStatus? =
            when {
                walk.phase == Phase.IDLE -> null
                walk.phase == Phase.PAUSED -> PAUSED
                walk.phase == Phase.RECORDING && (walk.walk?.nextN ?: 0) == 0 -> WAITING
                else -> RECORDING
            }
    }
}

/** The walk's circle in full screen (`map-fullscreen-dot`, R38). A sign and not a button: it takes no press. */
@Composable
internal fun WalkCircle(
    status: WalkStatus,
    modifier: Modifier = Modifier,
) {
    val words = stringResource(status.words)
    WalkDot(status, modifier.semantics { contentDescription = words }.testTag("map-fullscreen-dot"))
}

/**
 * The circle that says how a walk stands (R38): red while recording, amber while paused, an empty ring while waiting for GPS, all
 * with a white edge so that it shows on the map and on satellite photos.
 */
@Composable
internal fun WalkDot(
    status: WalkStatus,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(16.dp)) {
        val edge = 2.dp.toPx()
        val radius = size.minDimension / 2
        // A faint line round the white, which would else be lost in the map's pale ground.
        drawCircle(Color.Black.copy(alpha = 0.35f), radius + 0.5.dp.toPx(), style = Stroke(1.dp.toPx()))
        drawCircle(Color.White, radius - edge / 2, style = Stroke(edge))
        when (status) {
            WalkStatus.RECORDING -> drawCircle(MapColours.Recording, radius - edge)
            WalkStatus.PAUSED -> drawCircle(MapColours.Paused, radius - edge)
            // Empty: the map is seen through its middle.
            WalkStatus.WAITING -> drawCircle(MapColours.Waiting, radius - edge * 1.5f, style = Stroke(edge))
        }
    }
}

/** The layers menu's width where there is room for it, as the web's. */
internal val LayersWidth = 312.dp

/** What the layers menu says of the heatmap: the switches, whether the person may use it, and the note when it draws nothing (R30). */
internal data class HeatMenu(
    val on: Boolean,
    val friends: Boolean,
    val signedIn: Boolean,
    /** `map.layers.heat_too_wide` or `heat_failed` when the heat could not be drawn; null otherwise. */
    @androidx.annotation.StringRes val note: Int?,
    /** A guest pressed the heatmap: the sign-in prompt is shown. */
    val askSignIn: Boolean,
)

/** The foot of the layers menu: what is not among the tools just now, of which there is one place at a time. It may be nothing at all. */
internal data class LayersFoot(
    /** Null while full screen is on: its button is a tool then. */
    val onFullscreen: (() -> Unit)?,
    /** Null where they are tools ([zoomAmongTools]). */
    val zoom: ZoomButtons?,
    /** "Share this view", null where it is a tool: it is one but on a phone that follows a route (R27). */
    val onShare: (() -> Unit)? = null,
)

/**
 * The layers menu (R35, R30), laid out as the web's: Outdoor and Satellite side by side, the trips (My tracks, the heatmap and friends'
 * trips), the map details, and the [foot]. A switch keeps the menu open.
 */
@Composable
internal fun LayersMenu(
    satellite: Boolean,
    heat: HeatMenu,
    routes: Boolean,
    activity: String,
    onRoutes: () -> Unit,
    details: MapDetails,
    onPick: (satellite: Boolean) -> Unit,
    onHeat: () -> Unit,
    onHeatFriends: () -> Unit,
    onSignIn: () -> Unit,
    onDetails: (MapDetails) -> Unit,
    foot: LayersFoot,
    modifier: Modifier = Modifier,
    /** "My tracks", the way to the own list; null where there is none to open. */
    onMine: (() -> Unit)? = null,
    /** In two columns on a wide, low map. */
    twoColumns: Boolean = false,
    width: Dp = LayersWidth,
    /** The groups between the trips and the details, each where the site has it: the weather (R54) and the warnings (R52). */
    weather: (@Composable () -> Unit)? = null,
    warnings: (@Composable () -> Unit)? = null,
) {
    val groups = listOfNotNull(weather, warnings)
    val base: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
            val half = Modifier.weight(1f).fillMaxHeight()
            LayerChoice(
                stringResource(R.string.map_layers_outdoor),
                R.drawable.ic_web_mountain_snow,
                !satellite,
                "map-layer-outdoor",
                half,
            ) {
                onPick(false)
            }
            LayerChoice(stringResource(R.string.map_layers_satellite), R.drawable.ic_web_globe, satellite, "map-layer-satellite", half) {
                onPick(true)
            }
        }
    }
    val trips: @Composable () -> Unit = {
        Heading(R.string.map_layers_trips, Modifier.padding(top = 6.dp))
        SwitchRow(
            stringResource(R.string.map_finder_tab_public) + " · " + activity,
            routes,
            "map-routes",
            onRoutes,
            R.drawable.ic_web_route,
        )
        if (onMine != null) {
            ActionRow(stringResource(R.string.map_tracks_switch), R.drawable.ic_web_route, "map-mine-open", onMine, opens = true)
        }
        SwitchRow(stringResource(R.string.map_layers_heatmap), heat.on, "map-layer-heatmap", onHeat, R.drawable.ic_web_flame)
        // Under the switch: the menu hangs from its upper edge, so what comes there does not move it from under the finger.
        Unfolding(heat.askSignIn) {
            Column {
                Text(
                    stringResource(R.string.map_guest_sign_in_for),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 10.dp).testTag("map-heat-signin-note"),
                )
                TextButton(
                    onClick = onSignIn,
                    modifier =
                        Modifier
                            .padding(start = 10.dp)
                            .wordsAtStart()
                            .heightIn(min = 48.dp)
                            .testTag("map-heat-signin"),
                ) {
                    Text(stringResource(R.string.map_trips_signin))
                }
            }
        }
        Unfolding(heat.note) {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodySmall,
                modifier =
                    Modifier
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("map-heat-note"),
            )
        }
        if (heat.signedIn) {
            SwitchRow(
                stringResource(R.string.map_layers_heat_friends),
                heat.friends,
                "map-heat-friends",
                onHeatFriends,
                enabled = heat.on,
            )
        }
    }
    val last: @Composable () -> Unit = {
        if (foot.onFullscreen != null || foot.zoom != null || foot.onShare != null) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            foot.onShare?.let { ActionRow(stringResource(R.string.map_tools_share), R.drawable.ic_web_share_2, "map-view-share", it) }
            if (foot.onFullscreen != null || foot.zoom != null) LayersFootRow(foot)
        }
    }
    val rest: @Composable () -> Unit = {
        MapDetailRows(details, onDetails)
        last()
    }
    Pane(modifier = modifier.testTag("map-layers-menu")) {
        // Scrolled where large text on a low screen makes it taller than the map.
        Column(Modifier.width(width).verticalScroll(rememberScrollState()).padding(8.dp)) {
            if (twoColumns) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        base()
                        trips()
                        // With one of those groups the foot moves over here, as on the web: that column is the shorter one.
                        if (groups.isNotEmpty()) last()
                    }
                    Column(Modifier.weight(1f)) {
                        if (groups.isEmpty()) {
                            rest()
                        } else {
                            groups.forEach {
                                it()
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                            }
                            MapDetailRows(details, onDetails)
                        }
                    }
                }
            } else {
                base()
                trips()
                groups.forEach {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    it()
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                rest()
            }
        }
    }
}

@Composable
internal fun Heading(
    @androidx.annotation.StringRes words: Int,
    modifier: Modifier = Modifier,
) = Text(
    stringResource(words),
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.padding(horizontal = 10.dp, vertical = 4.dp).semantics { heading() },
)

/** The group "Weather": the precipitation radar's switch (R54). */
@Composable
internal fun WeatherGroup(
    radarOn: Boolean,
    onRadar: () -> Unit,
) {
    Heading(R.string.map_radar_group)
    SwitchRow(stringResource(R.string.map_radar_switch), radarOn, "map-layer-radar", onRadar, R.drawable.ic_web_cloud_rain)
}

/** What can be taken off either base map (R35), in the web's order and with its words and icons. */
@Composable
private fun MapDetailRows(
    details: MapDetails,
    onDetails: (MapDetails) -> Unit,
) {
    Heading(R.string.map_layers_details)
    SwitchRow(stringResource(R.string.map_layers_paths), details.paths, "map-layer-paths", {
        onDetails(details.copy(paths = !details.paths))
    }, R.drawable.ic_web_footprints)
    SwitchRow(stringResource(R.string.map_layers_contours), details.contours, "map-layer-contours", {
        onDetails(details.copy(contours = !details.contours))
    }, R.drawable.ic_web_contours)
    SwitchRow(stringResource(R.string.map_layers_huts), details.huts, "map-layer-huts", {
        onDetails(details.copy(huts = !details.huts))
    }, R.drawable.ic_web_house)
    SwitchRow(stringResource(R.string.map_layers_peaks), details.peaks, "map-layer-peaks", {
        onDetails(details.copy(peaks = !details.peaks))
    }, R.drawable.ic_web_mountain)
}

@Composable
private fun LayersFootRow(foot: LayersFoot) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val full = foot.onFullscreen
        if (full != null) {
            val off = onOffText(false)
            ActionRow(
                stringResource(R.string.map_tools_full),
                R.drawable.ic_web_maximize_2,
                "map-fullscreen",
                full,
                Modifier.weight(1f),
                state = off,
            )
        } else {
            Box(Modifier.weight(1f))
        }
        val zoom = foot.zoom ?: return@Row
        ToolButton(zoom.onOut, stringResource(R.string.map_tools_zoom_out), "map-layers-zoom-out", enabled = zoom.canOut) {
            WebIcon(R.drawable.ic_web_minus)
        }
        ToolButton(zoom.onIn, stringResource(R.string.map_tools_zoom_in), "map-layers-zoom-in", enabled = zoom.canIn) {
            WebIcon(R.drawable.ic_web_plus)
        }
    }
}

/** A row of the menu that does or opens something. */
@Composable
private fun ActionRow(
    label: String,
    @DrawableRes icon: Int,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    state: String? = null,
    opens: Boolean = false,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics { if (state != null) stateDescription = state }
                .padding(horizontal = 10.dp)
                .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WebIcon(icon, tint = MaterialTheme.colorScheme.secondary)
        Text(label, modifier = Modifier.weight(1f))
        if (opens) WebIcon(R.drawable.ic_web_chevron_right, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun SwitchRow(
    label: String,
    on: Boolean,
    tag: String,
    onClick: () -> Unit,
    /** The web's icon for the switch; without one the words stand under those of the switch it belongs to. */
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
) {
    val spoken = onOffText(on)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = enabled, role = Role.Switch, onClick = onClick)
                .semantics { stateDescription = spoken }
                .alpha(if (enabled) 1f else 0.38f)
                .padding(horizontal = 10.dp, vertical = 2.dp)
                .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) {
            WebIcon(icon, tint = MaterialTheme.colorScheme.secondary)
        } else {
            Box(Modifier.size(20.dp))
        }
        // The state is the row's (one target); the switch is its picture.
        WordsAndSwitch(
            words = { Text(label) },
            switch = { TurLinkSwitch(checked = on) },
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * The words of a row with its switch at the end of the same line: the words wrap where the text is large. The switch goes under them only
 * where the longest word is wider than what it leaves, so that no word is broken.
 */
@Composable
private fun WordsAndSwitch(
    words: @Composable () -> Unit,
    switch: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) = Layout(listOf(words, switch), modifier) { (words, switch), constraints ->
    val gap = 10.dp.roundToPx()
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val toggle = switch.first().measure(loose)
    val beside = constraints.maxWidth - toggle.width - gap
    val fits = words.first().minIntrinsicWidth(Constraints.Infinity) <= beside
    val said = words.first().measure(loose.copy(maxWidth = (if (fits) beside else constraints.maxWidth).coerceAtLeast(0)))
    val height = if (fits) maxOf(said.height, toggle.height) else said.height + toggle.height
    layout(constraints.maxWidth, height) {
        said.placeRelative(0, if (fits) (height - said.height) / 2 else 0)
        toggle.placeRelative(constraints.maxWidth - toggle.width, if (fits) (height - toggle.height) / 2 else said.height)
    }
}

/** One of the two base maps: side by side, the one that is on filled, as on the web. */
@Composable
private fun LayerChoice(
    label: String,
    @DrawableRes icon: Int,
    on: Boolean,
    tag: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val spoken = onOffText(on)
    val accent = MaterialTheme.colorScheme.secondary
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(if (on) LocalLook.current.selected else Color.Transparent)
                // The one that is not on has a line around it, as the web's.
                .border(1.dp, if (on) Color.Transparent else MaterialTheme.colorScheme.outlineVariant, shape)
                .clickable(role = Role.RadioButton, onClick = onClick)
                .semantics { stateDescription = spoken }
                .padding(horizontal = 4.dp, vertical = 6.dp)
                .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
    ) {
        WebIcon(icon, tint = accent)
        WordsText(
            label,
            MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                color = if (on) accent else MaterialTheme.colorScheme.onSurface,
            ),
            Modifier.weight(1f, fill = false),
        )
    }
}

/** The web's ✕, the way a card or a panel closes: a target of 48 dp that a screen reader calls [name]. */
@Composable
internal fun CloseCross(
    name: String,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, modifier = modifier.size(48.dp).testTag(tag).semantics { contentDescription = name }) {
        WebIcon(R.drawable.ic_web_x, size = 22.dp)
    }
}

// ----------------------------------------------------------------------------------------------------------------------
// Numbers and the profile

@Composable
internal fun Figure(
    label: String,
    value: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.Start) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            tabular(value),
            style = MaterialTheme.typography.titleMedium.figures(),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag(tag),
        )
    }
}

/**
 * The height profile of a trip (`map-profile`): a line over its samples. With fewer than two heights there is nothing to draw and
 * nothing the person can do about it, so there is no row at all, not a note that waits: the map keeps the room. The
 * panes it stands in are laid from the bottom of the screen and it is their top row, so the buttons do not move when it comes.
 */
@Composable
internal fun Profile(
    profile: Numbers.Profile,
    /** The walk's own colour, or the accent for a trip that is looked at (R36). */
    line: Color,
    modifier: Modifier = Modifier,
    /** The ground under the line has its colour too. */
    filled: Boolean = false,
    tag: String = "map-profile",
    /** Public height samples can be unevenly spaced along a walk. */
    fractions: List<Float>? = null,
    /** A solid fill on the route sheet, the original fading line colour in the recording and review. */
    fill: Color? = null,
) {
    if (profile !is Numbers.Profile.Drawn) return
    val name = stringResource(R.string.map_profile_label)
    val spoken = stringResource(R.string.map_state_drawn)
    Canvas(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .semantics {
                contentDescription = name
                stateDescription = spoken
            }.testTag(tag),
    ) {
        val samples = profile.samples
        val low = samples.min()
        val span = maxOf(samples.max() - low, 1.0)
        val path = Path()
        samples.forEachIndexed { i, value ->
            val x = size.width * (fractions?.get(i) ?: (i.toFloat() / maxOf(samples.size - 1, 1)))
            // The lowest at 83 % of the height and the highest at 13 %, as on the web (R36).
            val y = size.height * (0.83f - ((value - low) / span).toFloat() * 0.7f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (filled) {
            val under =
                Path().apply {
                    addPath(path)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
            if (fill != null) {
                drawPath(under, fill)
            } else {
                drawPath(under, Brush.verticalGradient(listOf(line.copy(alpha = 0.33f), line.copy(alpha = 0f))))
            }
        }
        drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

// ----------------------------------------------------------------------------------------------------------------------
// Notes

/** A note at its widest. On a phone it is as wide as the map, less the insets, so that its edges are those of every card at the foot. */
internal val NoteWidest = 420.dp

/** A line over the map for a moment (the contract's toast). */
@Composable
internal fun NoteBar(
    text: String,
    tag: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Pane(
        modifier =
            modifier
                .widthIn(max = NoteWidest)
                .fillMaxWidth()
                .testTag(tag)
                .semantics { role = Role.Button },
    ) {
        Row(
            Modifier.padding(horizontal = SheetInset, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            action?.invoke()
        }
    }
}
