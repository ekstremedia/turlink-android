package no.turlink.app.ui.account

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.ui.theme.AroundWords
import no.turlink.app.ui.theme.BrandMark
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.wordsAtEnd
import kotlin.math.max
import kotlin.math.roundToInt

/** Where the landscape photograph lies on a page, as the site lays it (`quiet.css`, `profile.css`, `account.css`). */
internal enum class Land {
    /** Log in: the photograph rises out of the page's colour below the form. */
    Login,

    /** Register, edit and delete: the photograph fills the page behind a panel. */
    Panel,

    /** The profile: a band at the top, which the person stands at the foot of. */
    Band,
}

/**
 * A page of the account area: the landscape ([photo], laid as [land] says) and over it [content], which scrolls with its sides
 * as far in as the site's (`--side`). [floating] stays where it is over both, for a line that is said.
 */
@Composable
internal fun AccountFrame(
    land: Land,
    photo: ImageBitmap?,
    scroll: ScrollState,
    floating: @Composable BoxScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            LandBackdrop(land, photo, scroll, Modifier.fillMaxSize())
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val side = (maxWidth * SIDE_SHARE).coerceIn(22.dp, 110.dp)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = side),
                    content = content,
                )
                floating()
            }
        }
    }
}

private const val SIDE_SHARE = 0.064f

/**
 * The photograph [id], decoded off the main thread and once for all the account's pages, which slide over each other; null for
 * the frames until it is there.
 */
@Composable
internal fun rememberLandPhoto(
    @DrawableRes id: Int,
): ImageBitmap? {
    val resources = LocalResources.current
    val photo by produceState<ImageBitmap?>(null, id) {
        value =
            withContext(Dispatchers.IO) {
                // Ready for the screen here too, so that its first frame does not wait for that.
                ImageBitmap.imageResource(resources, id).also { it.prepareToDraw() }
            }
    }
    return photo
}

/**
 * The photograph of the theme (dusk or morning) with the page's colour veiled over it. It is drawn as part of the page and scrolls
 * with it: the login's and the panel's reach to the page's end, however long the form makes it. It eases in once it is read.
 */
@Composable
private fun LandBackdrop(
    land: Land,
    photo: ImageBitmap?,
    scroll: ScrollState,
    modifier: Modifier = Modifier,
) {
    val base = MaterialTheme.colorScheme.background
    val dark = LocalLook.current.dark
    val status = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    val there by animateFloatAsState(if (photo != null) 1f else 0f, Motion.pane(), label = "land")
    Canvas(modifier.graphicsLayer { alpha = there }) {
        if (photo == null) return@Canvas
        val rest = scroll.maxValue.takeUnless { it == Int.MAX_VALUE } ?: 0
        translate(top = -scroll.value.toFloat()) {
            val page = Size(size.width, size.height + rest)
            when (land) {
                Land.Login -> login(photo, base, page, status, dark)
                Land.Panel -> panel(photo, base, page)
                Land.Band -> band(photo, base, Size(size.width, status + BAND.toPx()), dark)
            }
        }
    }
}

private val BAND = 196.dp

/** `quiet.css` and `login.css`: the page's colour to [top], thinning to nothing, and closed again at the foot. */
private fun DrawScope.login(
    photo: ImageBitmap,
    base: Color,
    page: Size,
    status: Float,
    dark: Boolean,
) {
    val wide = size.width >= WideFrom.toPx()
    val top = status + (if (wide) 330 else 250).dp.toPx()
    if (page.height <= top) return
    cover(photo, top, page, across = 0.82f)
    val clear = status + (if (wide) 700 else 590).dp.toPx()
    val half = status + (if (wide) 500 else 430).dp.toPx()
    drawRect(
        brush =
            Brush.verticalGradient(
                0f to base,
                (half - top) / (clear - top) to base.copy(alpha = 0.86f),
                1f to Color.Transparent,
                startY = top,
                endY = clear,
            ),
        // From a pixel above: the photograph starts between two pixels, and its first row would show as a line.
        topLeft = Offset(0f, top - 1f),
        size = Size(page.width, clear - top + 1f),
    )
    val foot = page.height - top
    val middle = if (wide) 0.05f else 0.07f
    val end = if (wide) 0.14f else 0.24f
    drawRect(
        brush =
            Brush.verticalGradient(
                0f to Color.Transparent,
                (end - middle) / end to base.copy(alpha = if (dark) 0.62f else 0.84f),
                1f to base.copy(alpha = 0.96f),
                startY = page.height - page.height * end,
                endY = page.height,
            ),
        topLeft = Offset(0f, page.height - minOf(foot, page.height * end)),
        size = Size(page.width, minOf(foot, page.height * end)),
    )
}

/** `account.css`: the whole page, veiled most at its head and its foot. */
private fun DrawScope.panel(
    photo: ImageBitmap,
    base: Color,
    page: Size,
) {
    cover(photo, 0f, page, across = 0.77f)
    drawRect(
        brush =
            Brush.verticalGradient(
                0f to base.copy(alpha = 0.85f),
                0.33f to base.copy(alpha = 0.22f),
                0.71f to base.copy(alpha = 0.22f),
                1f to base.copy(alpha = 0.8f),
                startY = 0f,
                endY = page.height,
            ),
        size = page,
    )
}

/** `profile.css`: a band that fades into the page, with the sunset behind the header's link held back. */
private fun DrawScope.band(
    photo: ImageBitmap,
    base: Color,
    band: Size,
    dark: Boolean,
) {
    val width = max(1000.dp.toPx(), band.width * 1.6f)
    val height = width * photo.height / photo.width
    clipRect(right = band.width, bottom = band.height) {
        drawImage(
            image = photo,
            dstOffset = IntOffset(((band.width - width) * 0.852f).roundToInt(), ((band.height - height) * 0.224f).roundToInt()),
            dstSize = IntSize(width.roundToInt(), height.roundToInt()),
        )
    }
    val top = base.copy(alpha = if (dark) 0.66f else 0.34f)
    drawRect(
        brush =
            Brush.verticalGradient(
                0f to top,
                0.20f to top,
                0.37f to base.copy(alpha = 0.14f),
                0.50f to base.copy(alpha = 0.46f),
                0.70f to base.copy(alpha = 0.80f),
                1f to base,
                startY = 0f,
                endY = band.height,
            ),
        // A pixel past the band's end: the band ends between two pixels, and the photograph's last row would show as a line.
        size = Size(band.width, band.height + 1f),
    )
    drawRect(
        brush =
            Brush.horizontalGradient(
                0f to base.copy(alpha = if (dark) 0.50f else 0.62f),
                0.62f to Color.Transparent,
                startX = 0f,
                endX = band.width,
            ),
        size = band,
    )
}

/** CSS's `cover` below [top]: the photograph fills the area, [across] of what it overhangs cut away on the left. */
private fun DrawScope.cover(
    photo: ImageBitmap,
    top: Float,
    page: Size,
    across: Float,
) {
    val height = page.height - top
    val scale = max(page.width / photo.width, height / photo.height)
    val drawn = Size(photo.width * scale, photo.height * scale)
    clipRect(top = top, right = page.width, bottom = page.height) {
        drawImage(
            image = photo,
            dstOffset = IntOffset(((page.width - drawn.width) * across).roundToInt(), (top + (height - drawn.height) / 2).roundToInt()),
            dstSize = IntSize(drawn.width.roundToInt(), drawn.height.roundToInt()),
        )
    }
}

/** The way back of a page. Its arrow stands on the page's side, and the room for a finger, and round the arrow in its drawing, outside it. */
@Composable
internal fun BackArrow(
    tag: String,
    onBack: () -> Unit,
) = IconButton(onClick = onBack, modifier = Modifier.offset(x = -(AroundWords + 4.dp)).testTag(tag)) {
    Icon(painter = painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.account_back))
}

/**
 * The head of an account page, as the site's quiet pages have it: the brand, and one [link] at the end. The login and the panels
 * have the way back before it ([onBack]). It wraps when the words are too large for one line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountHeader(
    onBack: (() -> Unit)? = null,
    link: @Composable () -> Unit = {},
) {
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 68.dp)) {
            if (onBack != null) {
                BackArrow("account-back", onBack)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.offset(x = if (onBack != null) (-12).dp else 0.dp),
            ) {
                BrandMark()
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge, fontSize = 23.sp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 68.dp)) { link() }
    }
}

/** The one link of an [AccountHeader]. */
@Composable
internal fun HeaderLink(
    text: String,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.wordsAtEnd().testTag(tag)) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

/** The panel of the site's account screens (`.account-panel`): the form on a surface over the photograph. */
@Composable
private fun AccountPanel(
    modifier: Modifier = Modifier,
    width: Dp = 460.dp,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.padding(top = 4.dp, bottom = 32.dp).widthIn(max = width).fillMaxWidth(),
    ) {
        Box(Modifier.padding(20.dp)) { content() }
    }
}

/**
 * A form of the site's account screens: the [header], and under it the panel with [content] in a column. [tag] is the screen's
 * root, header and all.
 */
@Composable
internal fun AccountForm(
    tag: String,
    header: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        header()
        AccountPanel {
            Column(verticalArrangement = Arrangement.spacedBy(FormGap)) { content() }
        }
    }
}

/** Whether the window is as wide as where the site's account pages change their layout (700 px there, 700 dp here). */
@Composable
internal fun isWideWindow(): Boolean =
    with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.width
            .toDp()
    } >= WideFrom

/** The width from which a page is laid out wide. */
internal val WideFrom = 700.dp

/** The person's avatar in letters: the first of the first word and of the last, as the site's profile makes them. */
internal fun initialsOf(name: String): String {
    val words = name.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return ""
    val picked = if (words.size == 1) words else listOf(words.first(), words.last())
    // By code point: a letter outside the basic plane is two Chars, and half of one is no letter.
    return picked.joinToString("") { String(Character.toChars(it.codePointAt(0))) }.uppercase()
}
