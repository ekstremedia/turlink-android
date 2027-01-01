package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import no.turlink.app.R
import no.turlink.app.favourites.FavouritesState
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.LatLon
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.FinderGroups
import no.turlink.app.trips.FinderStatus
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.collectHere
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.warnings.SheetView
import no.turlink.app.ui.warnings.along
import no.turlink.app.ui.warnings.rememberWarningWords

/** What the finder shows. */
internal data class FinderShown(
    val tab: FinderTab,
    val sharedTrips: Int,
    val routes: RouteFinderState,
    val followed: FollowedRoute?,
    val groups: FinderGroups?,
    val query: String,
    val status: FinderStatus,
    val sharedKnown: Boolean,
    val favourites: FavouritesState,
)

/** Keep tab state above each layout. A large tablet can show both the original list and the open details. */
@Composable
internal fun finderPanel(
    model: MapScreenModel,
    ui: MapUi,
    at: LatLon?,
    routeWords: RouteWords,
    signedIn: Boolean,
    actions: PaneActions,
    showcase: RouteShowcase?,
    waiting: String?,
    backSlide: Modifier,
    drag: SheetDrag,
): @Composable (FinderShown, Dp, Modifier, PaddingValues) -> Unit {
    val configuration = LocalConfiguration.current
    val language = AppLocale.of(configuration).tag
    val wide = configuration.finderBeside()
    val warningWords = rememberWarningWords()
    // What the previewed route runs into (R52), in words, for its preview in either view of the finder.
    val along by model.warnings.along.collectHere()
    val alongSaid = remember(along, warningWords) { along?.let(warningWords::along) }
    // Keep each tab at its own row across resizing, a card, or a visit to a walk.
    val rowFocus = rememberRouteRowFocus(ui.routesView.step)
    val publicScroll = rememberLazyListState()
    val myScroll = rememberLazyListState()
    val savedScroll = rememberLazyListState()
    val focusSearch = {
        if (configuration.sideBySide(ui.routesView)) model.cards.back(wide)
        if (!wide) model.finderLevel(FinderLevel.FULL)
    }
    return { shown, high, place, around ->
        val here = remember(at) { at?.let { LonLatPoint(it.lon, it.lat) } }
        val looked = shown.routes.open
        // A star is actionable once this account’s favourites are known.
        val star =
            looked
                ?.preview
                ?.takeIf { shown.favourites.list != null }
                ?.let { preview ->
                    PaneStar(shown.favourites.has(preview.summary)) {
                        // What it is at the press, not at the last drawing: two quick presses are a save and its removal.
                        model.star(
                            preview,
                            !model.favourites.state.value
                                .has(preview.summary),
                        )
                    }
                }
        val stepped = looked != null || shown.tab == FinderTab.PUBLIC
        val routes: @Composable (RouteFinderState) -> Unit = { state ->
            RoutePane(
                state = state,
                followed = shown.followed,
                position = here,
                words = routeWords,
                actions = routeActions(model, actions.onFollowRoute, showcase, ui.routesView, routeWords, wide, focusSearch),
                scroll = publicScroll,
                report = remember(signedIn) { ReportSlot(model.reports, signedIn, actions.onOpenAccount) },
                favourites = shown.favourites,
                wait = waiting,
                warnings = alongSaid,
                onWarning = { model.warnings.sheet.open(SheetView.One(it.item), day = it.day) },
            )
        }
        FinderPane(
            rowFocus = rowFocus,
            around = around,
            tab = shown.tab,
            sharedTrips = shown.sharedTrips,
            height = high,
            level = ui.finderLevel.takeIf { !wide && ui.routesView.step == RouteView.Step.LIST },
            resize = model::finderLevel,
            drag = drag,
            summary =
                when (shown.tab) {
                    FinderTab.PUBLIC -> routeHint(shown.routes, routeWords, false) + " · " + routeWords.chosen(shown.routes.activities)
                    FinderTab.MINE -> stringResource(R.string.map_finder_tab_mine)
                    FinderTab.FAVOURITES -> stringResource(R.string.routes_favourite_heading)
                },
            onTab = model::setFinderTab,
            onClose = model::dismissFinder,
            modifier = place.then(backSlide),
            star = star,
            detail =
                looked?.takeIf { stepped }?.let { route ->
                    DetailHead(
                        name = route.preview?.summary?.let(routeWords::title) ?: routeWords.title(route.pick),
                        level = ui.routesView.level,
                        resize = if (wide) null else model.cards::resize,
                        drag = drag,
                    )
                },
            head =
                if (stepped && ui.routesView.fromList && ui.routesView.current == null) {
                    routeHead(shown.routes, routeWords) { model.cards.back(wide) }
                } else {
                    null
                },
            public = { routes(shown.routes) },
            mine = {
                // Kept over a look at a favourite, so that Back finds the list where it was.
                val scroll = if (shown.tab == FinderTab.MINE) myScroll else savedScroll
                val kept = looked
                AnimatedContent(
                    targetState = kept,
                    modifier = Modifier.fillMaxSize(),
                    contentKey = { it != null },
                    transitionSpec = { stepping(if (targetState != null) 1 else -1) },
                    label = "a favourite",
                ) { open ->
                    Leaving((open != null) != (kept != null), Modifier.fillMaxSize()) {
                        if (open != null) {
                            routes(shown.routes.copy(open = open, choices = null))
                        } else {
                            // The rows of an account that is gone have no way out: another list stands there in the same frame.
                            key(model.emptied.collectHere().value) {
                                MineAndShared(
                                    groups = shown.groups,
                                    query = shown.query,
                                    status = shown.status,
                                    sharedKnown = shown.sharedKnown,
                                    signedIn = signedIn,
                                    languageTag = language,
                                    onQuery = model::setQuery,
                                    onOpen = { row -> model.openReview(row.uuid) },
                                    onMine = { model.setMine(true) },
                                    onSignIn = actions.onOpenAccount,
                                    onAdd = actions.onGpx,
                                    onFocus = focusSearch,
                                    favourites =
                                        FavouritesUi(
                                            state = shown.favourites,
                                            words = routeWords,
                                            position = here,
                                            onOpen = { row ->
                                                row.favourite.opens?.let { model.cards.favourite(it.id, row.title) }
                                            },
                                            onRemove = model::removeFavourite,
                                            onRetry = model::retryFavourites,
                                        ).takeIf { shown.tab == FinderTab.FAVOURITES },
                                    scroll = scroll,
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

private fun routeActions(
    model: MapScreenModel,
    onFollow: () -> Unit,
    showcase: RouteShowcase?,
    view: RouteView,
    words: RouteWords,
    wide: Boolean,
    onFocus: () -> Unit,
): RouteActions =
    with(model.routes.finder) {
        RouteActions(
            headingShown = true,
            compact = !wide && !view.full,
            phoneSheet = !wide,
            onShowMore = { if (!wide) model.cards.expand(true) },
            pages =
                if (view.step == RouteView.Step.OPEN && view.pages.size > 1) {
                    { RoutePages(view, words, model.cards::page, model.cards::pick) }
                } else {
                    null
                },
            showcase = showcase,
            onType = ::type,
            onFocus = onFocus,
            onSubmit = ::submit,
            onToggle = {
                if (view.step == RouteView.Step.OPEN) model.cards.back(wide)
                toggle(it)
            },
            onEvery = {
                if (view.step == RouteView.Step.OPEN) model.cards.back(wide)
                everyActivity()
            },
            onSelect = model.cards::select,
            onPart = ::choosePart,
            onRetry = ::retry,
            onRest = ::fetchRest,
            onWiden = ::widen,
            onSearchEvery = ::searchEveryActivity,
            onNearEnd = ::nearEnd,
            onFollow = onFollow,
        )
    }

/** Both card placements use the same content and current favourite state. */
@Composable
internal fun cardContent(
    model: MapScreenModel,
    found: RouteFinderState,
    favourites: FavouritesState,
    routeWords: RouteWords,
    showcase: RouteShowcase?,
    backSlide: Modifier,
    onBodyHeight: (Int) -> Unit,
): @Composable (RouteView, Modifier) -> Unit =
    { view, place ->
        val controls = model.cards
        if (view.step == RouteView.Step.PICK) {
            RoutePicker(view, routeWords, controls::page, controls::close, place.then(backSlide))
        } else {
            val card = found.card
            val star =
                card?.preview?.takeIf { favourites.list != null }?.let { preview ->
                    PaneStar(favourites.has(preview.summary)) {
                        model.star(
                            preview,
                            !model.favourites.state.value
                                .has(preview.summary),
                        )
                    }
                }
            RouteCard(
                view,
                card,
                routeWords,
                star,
                showcase,
                controls::open,
                controls::close,
                controls::page,
                controls::pick,
                place.then(backSlide),
                onBodyHeight = onBodyHeight,
                onPart = { index ->
                    controls.open()
                    model.routes.finder.choosePart(index)
                },
            )
        }
    }
