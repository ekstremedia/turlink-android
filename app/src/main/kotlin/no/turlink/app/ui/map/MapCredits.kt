package no.turlink.app.ui.map

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.follow.FollowState
import no.turlink.app.links.openInBrowser
import no.turlink.app.map.ScaleSteps
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.MapLayer
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RouteNotice
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.settings.Credits
import no.turlink.app.ui.theme.AppDialog
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.LocalStatusGround
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.warnings.Link
import no.turlink.app.ui.warnings.rememberWarningWords
import no.turlink.app.warnings.MET_LICENCE
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.weather.MET_ADDRESS

/**
 * Whether the credits are the box or the button (R42). Satellite's box is open until the person has pressed OK on it once; after that,
 * and on Outdoor, they are the button until the person asks for the box. In full screen a box that waits for its OK is the button too
 * (R38), which is no OK: it is open again afterwards.
 */
internal fun creditsOpen(
    settings: DeviceSettings,
    asked: Boolean,
    fullscreen: Boolean = false,
): Boolean = asked || (!fullscreen && settings.layer == MapLayer.SATELLITE && !settings.creditsRead)

/** Marked routes are on the map: whoever has made them is to be credited wherever that is. */
data class CatalogueShown(
    val sourceDay: String?,
    /** Some are of the route catalogue. */
    val catalogue: Boolean = true,
    /** Whose the others are, each once: walkers', which the catalogue has no part in. */
    val walkers: Set<RouteNotice> = emptySet(),
)

/** Whose routes are drawn: the finder's paths and what is looked at while it is [finding], and a marked route that is followed. */
internal fun catalogueShown(
    found: RouteFinderState,
    following: FollowState?,
    finding: Boolean,
    /** A dismissed preview's route stands alone. */
    selectedOnly: Boolean = false,
): CatalogueShown? {
    val marked = following?.marked
    val looked = found.open?.preview.takeIf { finding }
    val listed = finding && !selectedOnly && found.open?.favourite != true

    // Beside what is looked at, which its own notice tells of.
    fun lists(walkers: Boolean) = listed && found.rows.orEmpty().any { it.summary.byWalker == walkers && it.id != looked?.summary?.id }
    val notices = listOfNotNull(looked?.notice, found.notice.takeIf { listed })
    val catalogue =
        looked?.notice?.byWalker == false ||
            (listed && found.tiles != null) ||
            lists(walkers = false) ||
            (marked != null && marked.walker == null)
    val walkers =
        setOfNotNull(
            looked?.notice?.takeIf { it.byWalker },
            marked?.walker,
            RouteNotice.WALKERS.takeIf { lists(walkers = true) },
        )
    if (!catalogue && walkers.isEmpty()) return null
    return CatalogueShown(notices.firstOrNull { !it.byWalker }?.sourceDay ?: marked?.sourceDay, catalogue, walkers)
}

/**
 * The foot of the map: the scale bar at the left and, at the right end of the same line, the credits in short (`map-credits-button`,
 * "© OpenMapTiles © OpenStreetMap", "© Esri © OpenStreetMap" on Satellite). They are written on the map as its own names are, with a rim and
 * no ground of their own. A press grows the box with who made what is drawn and an OK (`map-credits-box`) out of the words, and OK shrinks
 * it back into them (R42). The scale bar fades out in full screen (R38).
 */
@Composable
internal fun MapCredits(
    satellite: Boolean,
    open: Boolean,
    onOpen: () -> Unit,
    onOk: () -> Unit,
    camera: CameraInfo?,
    scaleShown: Boolean,
    modifier: Modifier = Modifier,
    /** Marked routes are on the map. */
    routes: CatalogueShown? = null,
    /** Contour lines are on the map: their terrain is named also under Satellite. */
    contours: Boolean = false,
    /** The warnings whose layers are on (R52): NVE is credited while any is, on either base map. */
    warned: Set<Source> = emptySet(),
    /** The precipitation radar is on the map (R54): MET Norway is credited, on either base map. */
    radar: Boolean = false,
    /** Its strip names MET Norway itself, so the words here need not. */
    radarNamed: Boolean = false,
) {
    val paper = if (satellite) OnPhotographs else OnPaper
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val corner = TransformOrigin(0.8f, 1f)
        MotionPane(visible = open, enter = Motion.growIn(corner, Motion.pane()), exit = Motion.shrinkAway(corner, Motion.pane())) {
            // As wide as the radar's strip over it, so that the two have the same edges.
            Pane(Modifier.widthIn(max = STRIP_WIDTH).fillMaxWidth()) { CreditsBox(satellite, contours, routes, warned, radar, onOk) }
        }
        // One line, the words standing on the bar's own.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            // As wide as the bar can ever be, so that a zoom does not move the words.
            Box(Modifier.width(MAX_BAR_DP.dp)) {
                MotionPane(visible = scaleShown, enter = Motion.fade(), exit = Motion.fadeAway()) { ScaleBar(camera, paper) }
            }
            Box(Modifier.weight(1f).padding(start = 12.dp), contentAlignment = Alignment.BottomEnd) {
                MotionPane(visible = !open, enter = Motion.fade(), exit = Motion.fadeAway()) {
                    CreditsWords(satellite, warned.isNotEmpty(), radar && !radarNamed, paper, onOpen)
                }
            }
        }
    }
}

@Composable
private fun CreditsBox(
    satellite: Boolean,
    contours: Boolean,
    routes: CatalogueShown?,
    warned: Set<Source>,
    radar: Boolean,
    onOk: () -> Unit,
) {
    val name = stringResource(R.string.map_credits_label)
    // Said here and not left to the screen around it: a pane is see-through, and gives its text no colour of its own.
    val ink = MaterialTheme.colorScheme.onSurface
    Column(
        // A screen reader says the box's name when it opens.
        Modifier
            .semantics { paneTitle = name }
            .testTag("map-credits-box")
            .padding(start = 12.dp, top = 10.dp, end = 10.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.End,
    ) {
        // At most a third of the screen's height, and scrolled beyond that: the pane under the credits (the dock, a walk's controller)
        // is measured after them, and with large text would get what little they leave.
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp / 3).dp)
                .verticalScroll(rememberScrollState()),
        ) {
            if (satellite) {
                Text(
                    stringResource(R.string.map_credits_esri),
                    style = MaterialTheme.typography.bodySmall,
                    color = ink,
                    modifier = Modifier.padding(bottom = 4.dp).testTag("map-credits-esri"),
                )
            }
            Text(Credits.onMap(satellite, contours), style = MaterialTheme.typography.bodySmall, color = ink)
            routes?.walkers?.forEach { made ->
                Text(
                    listOfNotNull(madeBy(made), made.licence?.let { "(${it.label})" }).joinToString(" "),
                    style = MaterialTheme.typography.bodySmall,
                    color = ink,
                    modifier = Modifier.padding(top = 4.dp).testTag("map-credits-walker"),
                )
            }
            if (routes?.catalogue == true) {
                Text(
                    "©\u00A0Kartverket (Turrutebasen, CC BY 4.0, ${stringResource(R.string.routes_credit_processed)})",
                    style = MaterialTheme.typography.bodySmall,
                    color = ink,
                    modifier = Modifier.padding(top = 4.dp).testTag("map-credits-routes"),
                )
                routes.sourceDay?.let {
                    Text("Turrutebasen, $it", Modifier.testTag("map-credits-day"), style = MaterialTheme.typography.bodySmall, color = ink)
                }
            }
            if (warned.isNotEmpty()) WarningCredits(warned)
            if (radar) {
                val context = LocalContext.current
                FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Link(
                        stringResource(R.string.map_radar_credit),
                        onClick = { openInBrowser(context, MET_ADDRESS) },
                        modifier = Modifier.testTag("map-credits-radar"),
                    )
                    Link(stringResource(R.string.warnings_weather_licence), onClick = { openInBrowser(context, MET_LICENCE) })
                }
            }
        }
        FramedButton(
            onClick = onOk,
            contentPadding = PaddingValues(horizontal = 18.dp),
            modifier = Modifier.testTag("map-credits-ok"),
        ) { Text(stringResource(R.string.map_credits_ok)) }
    }
}

/** NVE's own words for each kind of warning that is on, each the way to where it is read. */
@Composable
private fun WarningCredits(warned: Set<Source>) {
    val context = LocalContext.current
    val language = rememberWarningWords().language
    listOf(
        Source.AVALANCHE to R.string.map_warnings_credit,
        Source.FLOOD to R.string.map_warnings_credit_flood,
        Source.LANDSLIDE to R.string.map_warnings_credit_landslide,
    ).filter { (source, _) -> source in warned }
        .forEach { (source, words) ->
            val address = if (source == Source.AVALANCHE) varsom(language) else VARSOM_HAZARDS
            Link(
                stringResource(words),
                onClick = { openInBrowser(context, address) },
                modifier = Modifier.testTag("map-credits-warnings"),
            )
        }
}

/** NVE's warnings in Norwegian or English, as they are read. */
private fun varsom(language: WarningLanguage) =
    if (language == WarningLanguage.NB) "https://www.varsom.no/" else "https://www.varsom.no/en/"

private const val VARSOM_HAZARDS = "https://www.varsom.no/flom-og-jordskred/varsling/"

/** What is written on the map: [ink] with a [rim] round it, which keeps it apart from whatever it lies on. */
private class Paper(
    val ink: Color,
    val rim: Color,
)

/** The colours go by the map and not by the theme: Outdoor is as light in the dark one. */
private val OnPaper = Paper(ink = Color(0xFF10291F), rim = Color(0xE6FFFFFF))
private val OnPhotographs = Paper(ink = Color.White, rim = Color(0xB3000000))

/**
 * The map pales towards its foot, so that a name of the map's own is not read into the scale and the credits, which are written there.
 * [foot] is how far down the screen that is: over the bar, or over the sheet that stands there. From there [on] it stays as pale to the edge
 * of the screen, under the phone's own bar; else, where more of the map is seen under the line, it comes back as it went.
 */
@Composable
internal fun MapFade(
    satellite: Boolean,
    on: Boolean,
    foot: Density.() -> Float,
) {
    val stops = paling(satellite)
    val share by animateFloatAsState(if (on) 1f else 0f, Motion.pane(), label = "pale to the edge")
    Box(
        Modifier.fillMaxSize().drawBehind {
            val line = foot()
            val high = FadeHigh.toPx()
            val pale = Brush.verticalGradient(*stops.toTypedArray(), startY = line - high, endY = line)
            drawRect(pale, Offset(0f, line - high), Size(size.width, high))
            val left = size.height - line
            if (left <= 0f) return@drawBehind
            if (share > 0f) drawRect(stops.last().second, Offset(0f, line), Size(size.width, left), alpha = share)
            if (share < 1f) {
                val back = stops.map { (at, colour) -> 1 - at to colour }.reversed().toTypedArray()
                val clears = Brush.verticalGradient(*back, startY = line, endY = line + high)
                drawRect(clears, Offset(0f, line), Size(size.width, minOf(left, high)), alpha = 1 - share)
            }
        },
    )
}

/** From nothing to the palest there is, or on photographs the darkest. */
private fun paling(satellite: Boolean): List<Pair<Float, Color>> {
    val ground = if (satellite) Color.Black else Color.White
    val most = if (satellite) 0.55f else 0.8f
    return listOf(0f to ground.copy(alpha = 0f), 0.45f to ground.copy(alpha = most * 0.6f), 1f to ground.copy(alpha = most))
}

/**
 * The top of the map where the header is away ([shown]) and the phone's clock and symbols stand on the map: it pales behind them too, and they
 * take the colour that is seen on it. [high] is what they take. In full screen they are away, and nothing [fades].
 */
@Composable
internal fun MapUnderStatus(
    shown: Boolean,
    fades: Boolean,
    satellite: Boolean,
    high: Dp,
) {
    val status = LocalStatusGround.current
    val here = shown && LocalInFront.current
    DisposableEffect(status, here, satellite) {
        status.dark = satellite.takeIf { here }
        onDispose { status.dark = null }
    }
    MotionPane(visible = shown && fades, enter = Motion.fade(), exit = Motion.fadeAway()) {
        val fade = Brush.verticalGradient(*paling(satellite).map { (at, colour) -> 1 - at to colour }.reversed().toTypedArray())
        Box(Modifier.fillMaxWidth().height(high + 16.dp).background(fade))
    }
}

private val FadeHigh = 56.dp

/** Words on the map, drawn as its own names are: a rim first and the letters over it. No word is broken: with large text the longest is fitted. */
@Composable
private fun MapWords(
    words: String,
    paper: Paper,
) {
    val style = MaterialTheme.typography.labelSmall
    val rim = with(LocalDensity.current) { Stroke(3.dp.toPx(), join = StrokeJoin.Round) }
    Box {
        // The same words once more, for the eye alone.
        WordsText(words, style.copy(drawStyle = rim), Modifier.clearAndSetSemantics {}, paper.rim, TextAlign.End)
        WordsText(words, style, color = paper.ink, textAlign = TextAlign.End)
    }
}

/** A small inset map cannot fit the expanded credits. Keep the names together and open a scrollable dialog. */
@Composable
internal fun PreviewCredits(modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        CreditsWords(false, false, false, OnPaper, { open = true }, singleLine = true)
    }
    if (open) {
        AppDialog(
            title = stringResource(R.string.map_credits_label),
            onDismiss = { open = false },
            tag = "map-credits-box",
            answers = {
                FramedButton({ open = false }, Modifier.fillMaxWidth().testTag("map-credits-ok")) {
                    Text(stringResource(R.string.map_credits_ok))
                }
            },
        ) {
            Text(Credits.onMap(satellite = false, contours = false))
        }
    }
}

/**
 * The credits in short, which are the button. It is no higher than its words, so that what stands over the line is as near as over anything
 * else at the foot: Compose lets a finger take hold of a small button from 48 dp round it all the same.
 */
@Composable
private fun CreditsWords(
    satellite: Boolean,
    warned: Boolean,
    radar: Boolean,
    paper: Paper,
    onOpen: () -> Unit,
    singleLine: Boolean = false,
) {
    val name = stringResource(R.string.map_credits_label)
    Column(
        Modifier
            .sizeIn(minWidth = 48.dp, minHeight = if (singleLine) 44.dp else 0.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = name }
            .testTag("map-credits-button"),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.Bottom,
    ) {
        // NVE's line stands over the map's own while its warnings are drawn (R52).
        val open = expandVertically(Motion.pane()) + Motion.fade()
        val fold = shrinkVertically(Motion.pane()) + Motion.fadeAway()
        MotionPane(visible = warned, enter = open, exit = fold) { MapWords(stringResource(R.string.map_warnings_credit_short), paper) }
        MotionPane(visible = radar, enter = open, exit = fold) { MapWords(stringResource(R.string.map_radar_credit_short), paper) }
        val words = together(stringResource(if (satellite) R.string.map_credits_satellite else R.string.map_credits_outdoor))
        MapWords(if (singleLine) words.replace(' ', '\u00A0') else words, paper)
    }
}

/** With large text the line breaks between two names, and never after a "©". */
internal fun together(credits: String): String = credits.replace("© ", "©\u00A0")

// ----------------------------------------------------------------------------------------------------------------------
// The scale bar (MapLibre Native has none)

@Composable
private fun ScaleBar(
    camera: CameraInfo?,
    paper: Paper,
    modifier: Modifier = Modifier,
) {
    // MapLibre's "pixel" is the map's own point (512 to a tile at zoom 0), which is a dp on the screen: no density in the sum.
    val bar = camera?.let { ScaleSteps.choose(it.metresPerPixel, MAX_BAR_DP.toFloat()) } ?: return
    Column(modifier = modifier.testTag("map-scale"), horizontalAlignment = Alignment.Start) {
        MapWords(ScaleSteps.label(bar.metres), paper)
        // The bar with its two ends turned up, as on a printed map.
        Canvas(Modifier.width(bar.widthPx.dp).height(BarHigh)) {
            val line = 2.dp.toPx()
            val inset = 2.dp.toPx()
            val foot = size.height - inset
            val way =
                Path().apply {
                    moveTo(inset, inset)
                    lineTo(inset, foot)
                    lineTo(size.width - inset, foot)
                    lineTo(size.width - inset, inset)
                }
            drawPath(way, paper.rim, style = Stroke(line * 2, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(way, paper.ink, style = Stroke(line, cap = StrokeCap.Butt, join = StrokeJoin.Miter))
        }
    }
}

private const val MAX_BAR_DP = 92
private val BarHigh = 8.dp
