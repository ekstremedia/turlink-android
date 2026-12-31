package no.turlink.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import no.turlink.app.social.FriendsModel
import no.turlink.app.social.SharesModel
import no.turlink.app.ui.social.FlyoverTarget
import no.turlink.app.ui.social.SocialViewModel
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.TurLinkForestTheme

/** Which screen is in front. This is what the movement goes by, and it keeps it for longer than the screen: no secret is in it. */
internal data class Shown(
    val screen: Screen,
    /** A move to a lower one is a way back. */
    val depth: Int,
    /** Moves for a screen of a kind that is opened anew, such as a second link: that is another screen. */
    val visit: Int = 0,
) {
    /** Which screen this is. A text, so that its hash, which saved state is filed under, is the same in another process. */
    val key: String get() = "${screen.ordinal}:$visit"
}

/**
 * What a screen is about. A screen on its way out is drawn from what it had, so this is held for it and not read again from
 * [SocialViewModel], which has dropped it by then. Nothing of it is saved, and it is let go when the movement is over: [code] is a
 * secret (D36). Not a data class, so that no text of it shows one.
 */
internal class About(
    val contribution: no.turlink.app.contributions.ContributionSession? = null,
    val friends: FriendsModel? = null,
    val share: SocialViewModel.ShareTarget? = null,
    val shares: SharesModel? = null,
    val code: String? = null,
    val flyover: FlyoverTarget? = null,
)

/**
 * The map and the screens over it (R43): [screen] slides in from the right over a map that stands still, and out to the
 * right on the way back. The map is **kept** behind it ([KeptMap]) and is let go only behind the 3D page, once that has arrived.
 */
@Composable
internal fun AppStage(
    shown: Shown,
    about: About,
    emptied: Int,
    map: @Composable (onDrawn: () -> Unit) -> Unit,
    screen: @Composable (Shown, About) -> Unit,
) {
    // The map is not one of the screens over itself.
    val slides = rememberSlides(shown, Shown::key, Shown::depth) { it.screen == Screen.Map }
    val underFlyover = shown.screen == Screen.Flyover && slides.any { it.front && it.arrived }
    // A plain map: it changes only along with what recomposes this. Nothing of a screen that has gone is held.
    val held = remember { HashMap<String, About>() }
    held[shown.key] = about
    held.keys.retainAll(slides.mapTo(HashSet<Any>()) { it.key } + shown.key)
    Box(Modifier.fillMaxSize()) {
        KeptMap(covered = shown.screen != Screen.Map, letGo = underFlyover, emptied = emptied, content = map)
        ScreenSlides(slides, Modifier.fillMaxSize()) { here -> held[here.key]?.let { screen(here, it) } }
    }
}

/** One screen or page that is there: what it shows, whether it is the one asked for, and where it is in its movement. */
internal class Slide<T>(
    val key: Any,
    /** As it was the last time it was in front: a screen on its way out keeps what it showed. */
    val value: T,
    val front: Boolean,
    val visible: MutableTransitionState<Boolean>,
) {
    /** It has moved all the way in. */
    val arrived: Boolean get() = visible.isIdle && visible.currentState
}

/**
 * The screens or pages that are there while [target] is asked for, the lowest first (R43). A move to a higher [depth] puts the new one
 * on top, to slide in over what stands; a move to a lower one sends the one in front out to the right and uncovers what is asked for.
 * One on its way out stays until it is gone, also when another is opened meanwhile. What is under the one in front stays until that has
 * arrived; going back before that, it has been covered and goes at once. [ground] is a state with nothing of its own to draw: the map,
 * which lies under all of this.
 *
 * Kept here and not by an `AnimatedContent`, which drops a state that is neither the old nor the new one, in the middle of its way out.
 */
@Composable
internal fun <T> rememberSlides(
    target: T,
    key: (T) -> Any,
    depth: (T) -> Int,
    ground: (T) -> Boolean = { false },
): List<Slide<T>> = remember { Stack(key, depth, ground) }.at(target)

/** [slides] drawn over one another, all but the one asked for [Behind]. */
@Composable
internal fun <T> ScreenSlides(
    slides: List<Slide<T>>,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    Box(modifier) {
        slides.forEach { slide ->
            key(slide.key) {
                val value = slide.value
                val front = slide.front
                AnimatedVisibility(
                    visibleState = slide.visible,
                    enter = Motion.slideIn(Motion.Edge.RIGHT, Motion.screen()),
                    exit = Motion.slideOut(Motion.Edge.RIGHT, Motion.screen()),
                ) {
                    Behind(!front, Modifier.fillMaxSize()) { content(value) }
                }
            }
        }
    }
}

/** What [rememberSlides] keeps. A plain holder: it changes only along with what recomposes its reader. */
private class Stack<T>(
    private val key: (T) -> Any,
    private val depth: (T) -> Int,
    private val ground: (T) -> Boolean,
) {
    /** One screen or page that is there, from when it is asked for until it is out of sight. */
    private class Layer<T>(
        val key: Any,
        var value: T,
        val visible: MutableTransitionState<Boolean>,
    )

    private val layers = mutableListOf<Layer<T>>()
    private var now: Pair<Any, Int>? = null

    fun at(target: T): List<Slide<T>> {
        val to = key(target)
        val was = now
        if (was == null) {
            if (!ground(target)) layers.add(Layer(to, target, MutableTransitionState(true)))
        } else if (was.first != to) {
            move(was.first, target, back = ground(target) || depth(target) < was.second)
        }
        now = to to depth(target)
        layers.find { it.key == to }?.value = target
        // Once the one in front has arrived, what is under it is covered altogether.
        val front = layers.indexOfFirst { it.key == to }
        if (front > 0 && layers[front].visible.let { it.isIdle && it.currentState }) layers.subList(0, front).clear()
        layers.removeAll { it.visible.isIdle && !it.visible.currentState }
        return layers.map { Slide(it.key, it.value, it.key == to, it.visible) }
    }

    private fun move(
        from: Any,
        target: T,
        back: Boolean,
    ) {
        val to = key(target)
        val leaving = layers.find { it.key == from }
        if (back) {
            // What was kept under the one that leaves goes at once where one that had arrived covered it: only what is asked for
            // shows when that one goes. What still shows beside one on its way in leaves as well.
            layers.filter { it.key != to && it !== leaving && it.visible.targetState }.forEach { lower ->
                val over = layers[layers.indexOf(lower) + 1].visible
                if (over.isIdle && over.currentState) layers.remove(lower) else lower.visible.targetState = false
            }
            leaving?.visible?.targetState = false
        }
        if (ground(target)) return
        val there = layers.find { it.key == to }
        if (there != null) {
            there.visible.targetState = true
            // Opened again while on its way out: it turns round, and is the top one again.
            if (!back && layers.remove(there)) layers.add(there)
            return
        }
        // Uncovered, it stands there already, under everything that is on its way out; opened, it starts beside the screen, on top.
        val layer = Layer(to, target, MutableTransitionState(back).apply { targetState = true })
        layers.add(if (back) 0 else layers.size, layer)
    }
}

/** How much of the map is still covered while one built anew fades in. Not for a screen reader, which has no use for it. */
internal val MapCover = SemanticsPropertyKey<Unit>("MapCover")

/**
 * The map's place under the screens. In front it is [content] as it is. [covered] by a screen it is **kept**, [Behind]: stopped, and
 * out of reach. It is thrown away while covered when it is [letGo], and when what it showed has been emptied ([emptied] moved: a log
 * out, or "Remove everything"), so that nothing of that is drawn or held by it; the next time it is in front it is built anew. One
 * built anew (after another, or where a screen was before any map, as in an activity made anew behind one) fades in once it has drawn
 * ([content]'s `onDrawn`).
 */
@Composable
internal fun KeptMap(
    covered: Boolean,
    letGo: Boolean,
    emptied: Int,
    content: @Composable (onDrawn: () -> Unit) -> Unit,
) {
    // A plain holder: it changes only along with what recomposes this. Only its number outlives the activity.
    val kept = rememberSaveable(saver = Saver<Place, Int>(save = { it.number }, restore = { Place(emptied, it) })) { Place(emptied) }
    if (covered && kept.builds == 0) kept.coveredFirst = true
    // None is built behind a screen.
    val there = !covered || (kept.there && !letGo && kept.emptied == emptied)
    // Nothing saved under a map that is thrown away, or that has been emptied behind a screen, is for the next one.
    if (!there && (kept.there || kept.emptied != emptied)) {
        kept.number++
        kept.emptied = emptied
    }
    if (there && !kept.there) kept.builds++
    kept.there = there
    if (!covered) kept.emptied = emptied
    if (!there) return
    // What is saved under the map is filed by this key: the first map of an activity made anew has to have the last one's.
    key(kept.number) {
        val cover = remember { Animatable(if (kept.builds > 1 || kept.coveredFirst) 1f else 0f) }
        var drawn by remember { mutableStateOf(false) }
        LaunchedEffect(drawn) { if (drawn) cover.animateTo(0f, Motion.pane()) }
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalVeiled provides (cover.value > 0f)) {
                Behind(covered, Modifier.fillMaxSize()) { content { drawn = true } }
            }
            // A sheet of the page's own colour over the map, which takes no touch: what is under it works from the first frame.
            if (cover.value > 0f) {
                TurLinkForestTheme {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = cover.value }
                            .background(MaterialTheme.colorScheme.background)
                            .semantics { this[MapCover] = Unit },
                    )
                }
            }
        }
    }
}

/** What [KeptMap] knows of its map from one composition to the next. */
private class Place(
    /** What the model's count of emptyings was when the map was last in front. */
    var emptied: Int,
    /** Which map it is. It moves only when one is done with, and is saved with the activity. */
    var number: Int = 0,
) {
    /** A map is composed now. */
    var there = false

    /** How many this activity has built, which is not saved: its first one in front needs no fade. */
    var builds = 0

    /** A screen was in its place before any map was built. */
    var coveredFirst = false
}
