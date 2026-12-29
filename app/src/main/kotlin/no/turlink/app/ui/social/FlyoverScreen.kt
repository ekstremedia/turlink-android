package no.turlink.app.ui.social

import android.annotation.SuppressLint
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import no.turlink.app.BuildConfig
import no.turlink.app.R
import no.turlink.app.flyover.FlyoverClient
import no.turlink.app.flyover.FlyoverPolicy
import no.turlink.app.flyover.FlyoverSettings
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.ui.LocalInFront
import no.turlink.app.ui.SecureWindow
import no.turlink.app.ui.account.accountButton
import no.turlink.app.ui.reach
import no.turlink.app.ui.theme.FramedButton
import no.turlink.app.ui.theme.TurLinkForestTheme

/** What the flyover shows: the person's own trip (a ten-minute view code is asked for) or the trip of a link's code. */
sealed interface FlyoverTarget {
    data class Own(
        val uuid: String,
    ) : FlyoverTarget

    data class Link(
        val code: String,
    ) : FlyoverTarget
}

/** Where the flyover is in getting its page. */
private enum class FlyoverStage { ASKING, LOADING, SHOWN, FAILED }

/**
 * The 3D flyover (R32, decision D32): the web trip page in an embedded web view, as hardened as the platform allows
 * ([FlyoverSettings], [FlyoverPolicy], [FlyoverClient]): script on, no file or content access, no script interface, no cookies, the page
 * kept on our own host by the navigation check and a request filter (`shouldInterceptRequest`: what the platform sends through it, which
 * is not every kind of connection; a WebSocket or WebRTC is not covered, so this is defence in depth and not a network sandbox), and the
 * cache and storage emptied when the screen closes. The app's token is never in this view or its address; an own trip is shown with a
 * ten-minute code that the view model keeps in memory for a rotation only. The page's own buttons (Walk the same trip, GPX, the header's
 * links) do nothing here: a navigation the policy refuses is dropped.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FlyoverScreen(
    target: FlyoverTarget,
    viewCode: suspend (String, Boolean) -> String?,
    onClose: () -> Unit,
) {
    val language = appLanguage()
    val policy = remember { FlyoverPolicy(ApiEndpoint.siteRoot(BuildConfig.API_BASE_URL)) }
    var stage by remember { mutableStateOf(FlyoverStage.ASKING) }
    var attempt by remember { mutableIntStateOf(0) }
    var web by remember { mutableStateOf<WebView?>(null) }
    // The address of the page: made here from the code and held in memory only (nothing saves it, nothing logs it).
    var address by remember { mutableStateOf<String?>(null) }
    val inFront = LocalInFront.current
    // The attempt the address was made for: a screen that comes back in front keeps its page.
    var asked by remember(target) { mutableStateOf<Int?>(null) }

    LaunchedEffect(target, attempt, inFront) {
        // No code is asked for by a screen on its way out.
        if (!inFront || asked == attempt) return@LaunchedEffect
        stage = FlyoverStage.ASKING
        val code =
            when (target) {
                is FlyoverTarget.Link -> target.code
                // The view model keeps the code in memory across a rotation; Retry (a later attempt) asks for a new one.
                is FlyoverTarget.Own -> viewCode(target.uuid, attempt > 0)
            }
        val url = code?.let { policy.pageUrl(it, language) }
        address = url
        stage = if (url == null) FlyoverStage.FAILED else FlyoverStage.LOADING
        asked = attempt
    }
    // Everything the page left behind goes with the screen.
    val latest = rememberUpdatedState(web)
    DisposableEffect(Unit) {
        onDispose { latest.value?.let(FlyoverSettings::teardown) }
    }
    BackHandler { if (web?.canGoBack() == true) web?.goBack() else onClose() }
    SecureWindow()

    TurLinkForestTheme {
        Surface(modifier = Modifier.fillMaxSize().testTag("flyover-screen"), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                IconButton(onClick = onClose, modifier = Modifier.padding(horizontal = 12.dp).testTag("flyover-close")) {
                    Icon(painter = painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.nav_close))
                }
                Box(Modifier.fillMaxSize()) {
                    val url = address
                    if (url != null && stage != FlyoverStage.FAILED) {
                        key(url, attempt) {
                            AndroidView(
                                modifier = Modifier.fillMaxSize().testTag("flyover-web"),
                                update = { it.reach(inFront) },
                                factory = { context ->
                                    WebView(context).also { view ->
                                        FlyoverSettings.apply(view)
                                        view.webViewClient =
                                            FlyoverClient(
                                                policy,
                                                onLoaded = { stage = FlyoverStage.SHOWN },
                                                onFailed = { stage = FlyoverStage.FAILED },
                                                onGone = { dead ->
                                                    // The page's process died: the view is unusable. It is removed and destroyed at once and
                                                    // forgotten, so Back, Retry and Close never ask it anything; Retry makes a new view.
                                                    FlyoverSettings.discard(dead)
                                                    if (web === dead) web = null
                                                    stage = FlyoverStage.FAILED
                                                },
                                            )
                                        web = view
                                        view.loadUrl(url)
                                    }
                                },
                            )
                        }
                    }
                    when (stage) {
                        FlyoverStage.ASKING, FlyoverStage.LOADING ->
                            Text(
                                stringResource(R.string.flyover_loading),
                                modifier = Modifier.align(Alignment.Center).testTag("flyover-loading"),
                            )
                        FlyoverStage.SHOWN -> Unit
                        FlyoverStage.FAILED ->
                            Column(
                                Modifier.align(Alignment.Center).padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    stringResource(R.string.flyover_failed),
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("flyover-failed"),
                                )
                                FramedButton(
                                    onClick = {
                                        web?.let(FlyoverSettings::teardown)
                                        web = null
                                        attempt++
                                    },
                                    modifier = Modifier.accountButton().testTag("flyover-retry"),
                                ) { Text(stringResource(R.string.account_retry)) }
                            }
                    }
                }
            }
        }
    }
}
