package no.turlink.app.ui.warnings

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import no.turlink.app.sync.Reply
import no.turlink.app.ui.theme.TurLinkForestTheme
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.warnings.WarningsClient
import no.turlink.app.warnings.answerList
import no.turlink.app.warnings.areaJson
import no.turlink.app.warnings.metJson
import no.turlink.app.warnings.metText
import no.turlink.app.warnings.outlinesJson
import no.turlink.app.warnings.saved
import no.turlink.app.warnings.savedHazard
import no.turlink.app.warnings.shapesJson
import no.turlink.app.warnings.textsJson
import no.turlink.app.warnings.withMet
import org.json.JSONObject
import org.junit.After
import org.junit.Rule
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import java.io.File

internal const val FLOOD = 525535
internal const val LANDSLIDE = 525520

/** NVE's saved warnings of the day of [NOW]: regions 3001, 3003 and 3028. */
internal fun savedToday(language: String = "nb"): Array<JSONObject> =
    saved("forecast-$language").filter { it.getString("ValidFrom").startsWith("2026-12-23") }.toTypedArray()

/** Our server, made up: the list, its areas and the whole warnings, each of which a test may change before it is asked. */
internal class MadeUpWarnings : WarningsApi {
    var flood = listOf(areaJson(FLOOD, level = 2, area = "deler av Sør-Norge"))
    var landslide = listOf(areaJson(LANDSLIDE, level = 4, area = "Deler av Trøndelag og Nordland"))
    var met: List<JSONObject>? =
        listOf(
            metJson("a"),
            metJson(
                "b",
                "event" to "rain",
                "level" to 3,
                "from" to "2026-12-28T06:00:00.000Z",
                "to" to "2026-12-29T18:00:00.000Z",
            ),
        )

    /** A last change to the list before it is answered. */
    var change: (JSONObject) -> Unit = {}

    /** The whole warnings by `source/language`; what is not here cannot be had. */
    val texts =
        mutableMapOf(
            "avalanche/nb" to textsJson(*savedToday()),
            "avalanche/en" to textsJson(*savedToday("en")),
            "flood/nb" to textsJson(savedHazard("flood-nb")),
            "flood/en" to textsJson(savedHazard("flood-nb")),
            "landslide/nb" to textsJson(savedHazard("landslide-nb")),
            "weather/nb" to textsJson(metText()),
            "weather/en" to textsJson(metText()),
        )

    override suspend fun list(etag: String?): Reply {
        val list = answerList(flood = flood, landslide = landslide)
        val answered = met?.let { withMet(it, list = list) } ?: list
        change(answered)
        return Reply(200, answered)
    }

    override suspend fun shapes(hash: String) =
        Reply(
            200,
            when (hash) {
                "f10d" -> outlinesJson(FLOOD to (10.0 to 60.0))
                "511de" -> outlinesJson(LANDSLIDE to (12.0 to 60.0))
                "e7" -> outlinesJson("a" to (10.0 to 60.0), "b" to (12.0 to 60.0))
                else -> shapesJson()
            },
        )

    override suspend fun texts(
        source: Source,
        language: WarningLanguage,
        etag: String?,
    ) = texts["${source.wire}/${language.wire}"]?.let { Reply(200, it) } ?: Reply(503)
}

/** The dialog over a real client and [MadeUpWarnings], and what its tests read off the screen. */
abstract class WarningDialogHarness {
    @get:Rule
    val compose = createComposeRule()

    internal val server = MadeUpWarnings()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client =
        WarningsClient(scope, server, now = { NOW }, elapsed = { 0 }, parsing = Dispatchers.Main.immediate)
    internal val state = WarningSheetState(scope, client)

    /** Every address that was asked to be opened in the browser. */
    protected val opened = mutableListOf<String>()

    protected var dark by mutableStateOf(false)

    @After
    fun stop() = scope.cancel()

    /** The map in front, its warnings answered, and the dialog put up over nothing. */
    protected fun screen() {
        compose.setContent {
            TurLinkForestTheme(darkTheme = dark) { WarningDialog(state, openLink = { opened += it }) }
        }
        compose.runOnIdle {
            client.use(true)
            client.need()
        }
        compose.waitForIdle()
    }

    internal fun open(
        view: SheetView,
        day: Int = 0,
    ) {
        compose.runOnIdle { state.open(view, day) }
        compose.waitForIdle()
    }

    internal fun one(
        source: Source,
        id: Any,
    ) = open(SheetView.One(Item(source, "$id")))

    protected fun press(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** The phone's Back, which goes to the dialog's own window. */
    protected fun back() {
        compose.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)

    private fun all(): List<SemanticsNode> = compose.onAllNodes(isDialog(), useUnmergedTree = true).fetchSemanticsNodes().flatMap(::nodes)

    private fun textsOf(node: SemanticsNode): List<AnnotatedString> = node.config.getOrNull(SemanticsProperties.Text).orEmpty()

    /** Every text in the dialog, its title and what is scrolled out of sight too, with its spaces made one. */
    protected fun written(): String = flat(all().flatMap(::textsOf).joinToString(" ") { it.text })

    /** The languages a text that says exactly [text] is marked with, for TalkBack. */
    protected fun languagesOf(text: String): List<String> =
        all()
            .flatMap(::textsOf)
            .first { flat(it.text) == flat(text) }
            .spanStyles
            .flatMap {
                it.item.localeList
                    ?.localeList
                    .orEmpty()
            }.map { it.language }

    protected fun flat(text: String) = text.replace(Regex("\\s+"), " ").trim()

    /**
     * Pictures of the dialog in `app/build/warnings-pictures/`: what is in sight, and with [pages] what further scrolling
     * shows, in both themes.
     */
    protected fun pictures(
        name: String,
        pages: Int = 1,
    ) {
        val folder = File("build/warnings-pictures").apply { mkdirs() }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            compose.waitForIdle()
            val theme = if (night) "dark" else "light"
            var page = 1
            var before: Float? = null
            while (page <= pages) {
                val scroll = compose.onNodeWithTag("map-warning").fetchSemanticsNode()
                val at = scroll.config[SemanticsProperties.VerticalScrollAxisRange].value()
                if (at == before) break
                before = at
                val image = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
                File(folder, "$name-$theme-$page.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                page++
                if (page <= pages) {
                    val down = scroll.size.height * 0.9f
                    compose.onNodeWithTag("map-warning").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, down) }
                    compose.waitForIdle()
                }
            }
            compose.onNodeWithTag("map-warning").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -100_000f) }
            compose.waitForIdle()
        }
        compose.runOnIdle { dark = false }
    }
}
