package no.turlink.app.ui.map

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.util.lerp
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Motion
import no.turlink.app.weather.CLOUD_PATH
import no.turlink.app.weather.Drawing
import no.turlink.app.weather.Paint
import no.turlink.app.weather.Placed
import no.turlink.app.weather.Shape
import no.turlink.app.weather.drawSymbol
import java.util.concurrent.ConcurrentHashMap

/** The weather's own colours, as the web's `weather.css` has them in both themes. [rain] is also a text's colour. */
@Immutable
internal data class WeatherColours(
    val sun: Color,
    val moon: Color,
    val cloud: Color,
    val rain: Color,
    val snow: Color,
) {
    companion object {
        private val Dark =
            WeatherColours(Color(0xFFFFC162), Color(0xFFD5DFBD), Color(0xFFD8E4DC), Color(0xFF83C9EF), Color(0xFFF1F8FF))
        private val Light =
            WeatherColours(Color(0xFFC97700), Color(0xFF566A8C), Color(0xFF6F8A83), Color(0xFF1C6A96), Color(0xFF2F7FA8))

        val now: WeatherColours
            @Composable get() = if (LocalLook.current.dark) Dark else Light
    }
}

/** A symbol's box is 32 by 32 of its own units. */
private const val BOX = 32f

/** The paths of the drawings, each read once. */
private val paths = ConcurrentHashMap<String, Path>()

internal fun pathOf(data: String): Path = paths.getOrPut(data) { PathParser().parsePathString(data).toPath() }

/** How far another weather's symbol goes out and comes in, of the symbol's own width: 11 of its 32 units (the web's). */
private const val SHIFT = 11f / BOX

/**
 * The symbol of MET's code [sym] at [size], or an empty box of that size for a code with no drawing. Decoration only: it has no
 * semantics, so what it stands in says the weather in words.
 *
 * Where the weather it shows becomes another, as when the map is moved, the old drawing goes out to the left and the new one
 * comes in from the right (R43). One that changes again on the way goes on from where it is. A symbol that is new itself is
 * just there.
 */
@Composable
internal fun WeatherSymbol(
    sym: String?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val drawing = remember(sym) { drawSymbol(sym) }
    val colours = WeatherColours.now
    // Two codes can have one drawing: then nothing is seen to change.
    val last = remember { LastChange(SymbolChange(drawing)) }
    val turn =
        remember(drawing) {
            // Read once, where the change before has got to: this is not composed again as that one goes on.
            Snapshot.withoutReadObservation { last.change.towards(drawing) }.also { last.change = it }
        }
    LaunchedEffect(turn) { turn.run() }
    if (turn.over) {
        Drawn(drawing, colours, modifier.size(size))
    } else {
        Box(modifier.size(size)) {
            turn.going.forEach { old ->
                Drawn(
                    old.drawing,
                    colours,
                    Modifier.matchParentSize().graphicsLayer {
                        val at = turn.way.value
                        translationX = lerp(old.x, -SHIFT, at) * this.size.width
                        alpha = lerp(old.alpha, 0f, at)
                    },
                )
            }
            Drawn(
                drawing,
                colours,
                Modifier.matchParentSize().graphicsLayer {
                    val at = turn.way.value
                    translationX = lerp(turn.fromX, 0f, at) * this.size.width
                    alpha = lerp(turn.fromAlpha, 1f, at)
                },
            )
        }
    }
}

/** The change this symbol made last. */
private class LastChange(
    var change: SymbolChange,
)

/** A drawing on the screen: [x] of the symbol's width to the right of its place, and so much of it seen. */
private class Sliding(
    val drawing: Drawing,
    val x: Float,
    val alpha: Float,
)

/** [drawing] taking the place of those [going], from where each of them was found. With none going there is nothing to move. */
private class SymbolChange(
    val drawing: Drawing?,
    val fromX: Float = 0f,
    val fromAlpha: Float = 1f,
    val going: List<Sliding> = emptyList(),
) {
    val way = Animatable(0f)
    var over by mutableStateOf(going.isEmpty())

    suspend fun run() {
        if (over) return
        way.animateTo(1f, Motion.pane())
        over = true
    }

    /** What is on the screen now, each where it is. */
    private fun seen(): List<Sliding> {
        val own = drawing ?: return emptyList()
        if (over) return listOf(Sliding(own, 0f, 1f))
        val at = way.value
        return going.map { Sliding(it.drawing, lerp(it.x, -SHIFT, at), lerp(it.alpha, 0f, at)) } +
            Sliding(own, lerp(fromX, 0f, at), lerp(fromAlpha, 1f, at))
    }

    /** The change to [next]: what is seen goes out from where it is, and [next] comes, from where it is if it is seen. */
    fun towards(next: Drawing?): SymbolChange {
        if (next == drawing) return this
        val seen = seen()
        // A symbol that is new itself, and one that goes, is just there or not.
        if (next == null || seen.isEmpty()) return SymbolChange(next)
        val found = seen.firstOrNull { it.drawing == next }
        return SymbolChange(
            next,
            fromX = found?.x ?: SHIFT,
            fromAlpha = found?.alpha ?: 0f,
            going = seen.filter { it.drawing != next && it.alpha > 0f },
        )
    }
}

@Composable
private fun Drawn(
    drawing: Drawing?,
    colours: WeatherColours,
    modifier: Modifier,
) {
    // What is cut out is cut from a layer of the symbol's own, not from the pane under it.
    val layer =
        if (drawing?.cut == null) Modifier else Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    Canvas(modifier.then(layer)) {
        if (drawing != null) symbol(drawing, colours)
    }
}

private fun DrawScope.symbol(
    drawing: Drawing,
    colours: WeatherColours,
) {
    val unit = size.width / BOX
    clipRect {
        withTransform({ scale(unit, unit, pivot = Offset.Zero) }) {
            drawing.behind.forEach { shape(it, colours) }
            drawing.cut?.let { cut ->
                val cloud = pathOf(CLOUD_PATH)
                placed(cut.placed) {
                    drawPath(cloud, Color.Black, blendMode = BlendMode.Clear)
                    val margin = Stroke(cut.width.toFloat(), join = StrokeJoin.Round)
                    drawPath(cloud, Color.Black, style = margin, blendMode = BlendMode.Clear)
                }
            }
            drawing.front.forEach { shape(it, colours) }
        }
    }
}

private fun DrawScope.placed(
    placed: Placed?,
    draw: DrawScope.() -> Unit,
) {
    if (placed == null) return draw()
    withTransform({
        translate(placed.x.toFloat(), placed.y.toFloat())
        scale(placed.scale.toFloat(), placed.scale.toFloat(), pivot = Offset.Zero)
    }) { draw() }
}

private fun stroke(width: Float) = Stroke(width, cap = StrokeCap.Round)

private fun DrawScope.shape(
    shape: Shape,
    colours: WeatherColours,
) {
    val circle = shape.circle
    if (circle != null) {
        drawCircle(colours.sun, circle.r.toFloat(), Offset(circle.x.toFloat(), circle.y.toFloat()))
        return
    }
    val path = pathOf(shape.path)
    placed(shape.placed) {
        when (shape.paint) {
            Paint.SUN -> drawPath(path, colours.sun)
            Paint.BOLT -> {
                drawPath(path, colours.sun)
                drawPath(path, colours.sun, style = Stroke(0.8f, join = StrokeJoin.Round))
            }
            Paint.MOON -> drawPath(path, colours.moon)
            Paint.CLOUD -> drawPath(path, colours.cloud)
            Paint.RAYS -> drawPath(path, colours.sun, style = stroke(2f))
            Paint.FOG -> drawPath(path, colours.cloud, style = stroke(2.2f))
            Paint.DROP -> drawPath(path, colours.rain, style = stroke(2.3f))
            Paint.FLAKE -> drawPath(path, colours.snow, style = stroke(1.5f))
        }
    }
}
