# Marked routes, favourites and offline copies

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Marked routes

- **What a person sees and can do** — Find reopens the last of Turruter, Mine and Favoritter. Drag the handle through three heights or tap to expand. Panning reduces the list on a phone. Searching opens it fully and filters the map. Search a wider area repeats until a match or limit. Tap a single route to fit and open it. Tap a personal track to review the walk. Tap empty ground to close either. Hold a list row, hover or focus it to see just its line where the map has its geometry. Back restores the previous view. Close clears the selection. Routes that walkers have published stand first and say so. Their previews include ascent, estimated time, date, season and suitability where the walker shared them. Drag the elevation chart to find the matching spot. Open a place from its row or map sign and see its note and pictures. Swipe photos or zoom to one on the map.
- **Rules it obeys** — Route catalogue. Only the open public list may search the map area. Stop every search while recording, paused or following. A deliberate request for public photos from a followed route is available during either. Search by rounded viewport. Never retry reports automatically or send a pin in a hidden zone.
- **Decisions behind it** — [D58](../decisions/controls.md#d58) · [D66](../decisions/controls.md#d66) · [D86](../decisions/guidance.md#d86) · [D93](../decisions/guidance.md#d93) · [D111](../decisions/guidance.md#d111) · [D113](../decisions/guidance.md#d113) · [D118](../decisions/guidance.md#d118)
- **Shared across platforms** — Show reports with hazards first. Hide paths at the 20 km scale. Credit Turrutebasen © Kartverket, processed by TurLink (CC BY 4.0), but only for the catalogue's own routes. A walker's route names the walker or “Anonymous”, and its licence.
- **Android's own mechanism** — MapLibre filters route layers. Walkers' lines are a source of their own over the tiles. The date picker and report categories use native controls. Thumbnails and full images are only decoded for visible items. Android uses its built-in decoder where it can and loads libavif if needed. No photo files are cached.
- **Where the code is** — `routes/` `ui/map/RoutePane.kt` `ui/map/RouteReport.kt` `ui/map/RouteShowcase.kt` `ui/map/RouteProfile.kt` `ui/map/RouteGallery.kt` `ui/map/RouteFollowDetails.kt`
- **How it was checked** — `RouteFinderTest` `RouteGateTest` `RouteSelectionTest` `RoutePathsTest` `RoutePaneTest` `MapCreditsTest` `RouteHighlightsTest` `RoutePinPicturesTest` `PhotoGroupsTest` `RouteReportingTest` `HttpReportsApiTest` and the `route-showcase` and `route-photos-and-reports` Maestro flows. Measure dense routes on a phone, and look at walkers' lines there.

<details>
<summary>IDs and keys · API routes · behavior</summary>

The account is only used for submitting a report. A failed reports request must never read as an empty list. Only a visible card or its details owns a selection.

**Walkers' routes** — Search with `source: all` and `paths: true`. On older servers retry the first page without the optional flag after a validation failure. Never load all walker geometry while the list is closed. The answer has walkers' routes in the area, walkers' elsewhere
(`walker_elsewhere`), then the catalogue's in the area and elsewhere, so a heading stands wherever that changes. Ask for
a walker's route by its `community_revision` and never by the answer's `revision` or a `part`. Draw its `walker_path`: no
tile has it. An empty `source_url` in a notice means that a walker has made the route; `TurLink` as its `attribution`
means that they are not named. Only the two known licence addresses are links.

**Route parts** — The card and the opened route keep the same heading. The tile’s zero-based `part` selects
the geometry. Display `position` when supplied, otherwise the section plus one. Omit the strip when there is no safe order.
Hold, hover or focus a segment in `route-part-strip` to preview it without moving the camera.
Tap to choose the section in either the card or details. A segment’s display number follows geographic order.
Resolve it to the original preview index, even when the two orders disagree. “Hele ruten” stays below the strip.
For small segments, choose “Hele ruten” and use the full-width section rows. “Vis alle” expands the list past eight.
On older tiles, show the name first. The preview supplies length. Without a tile section, open the whole route
and let the walker choose a part. “Følg ruten” uses the selected geometry. The whole-route action restores the full route.
More expands the facts. Own walks keep the existing review controls. See [D117](../decisions/guidance.md#d117).

**Elevation** — Read the contour archive at zoom 12, with at most 128 intervals and eight tiles, two at
a time. A missing or over-budget profile leaves the other details usable. Walking time uses 4 km/h plus
10 minutes per 100 m of ascent, rounded to ten minutes. The source and markings belong in the full view.

**Public preview** — Only show approved photos fetched without account credentials, for the displayed route revision.
Match a place photo by both `place_kind` and the exact published coordinates. A regular route picture in the
same spot stays in the full gallery. The profile uses distance, even if the first measured height is after the start.
For an out-and-back the pointer follows the line in reverse on the way back. A stale gallery cannot change the route.

**Selection** — Fetch the public gallery when a preview opens, even on a short phone. Tap a cover to open
a photo or a strip of nearby photos. Keep up to four covers under 744 dp and seven on wider screens.
Hover, focus or choose **Show on map** to highlight a picture. Place pins open their own notes and pictures.
Only open details show the report and place pins. Other lines fade and remain tappable.

**Layout and accessibility** — On a phone, drag `route-handle` down to the title, star and close button.
A long title ends in an ellipsis and stays available in full to a screen reader. Tap to restore the summary.
The selected distance and “Følg ruten” (`route-follow`) share a row when space allows. Large type stacks them.
Warnings stay above Follow. Tap again or drag up for the full details. A drag follows the finger without a
press highlight on the 48 dp target. `RouteSelectionTest` checks a held press. The comparison card, chooser,
My tracks, playback and guidance use the same handle, and each keeps its place in a list or text when it opens again.
Folding the playback controls and returning from another screen leave the map where it is. A new window size fits
the route again. See [D121](../decisions/guidance.md#d121).

At 744 dp or more, the list uses a
392 dp column. A low landscape phone uses 320 dp. From 1112 dp the opened list row and the list can
stand side by side. Large text wraps the tabs. Opening a route moves keyboard focus to the name. Back
returns it to the original row or to the native map, whose single drawing surface has one description.
The new page announces itself. Android handles Escape like Back and dismisses the keyboard first.
Check `RouteFocusTest`, `ReviewRoomTest` and the [visual walk](../agent-testing.md).

**One card** — Use the lines within 18 dp and at most 3 dp farther away than the nearest. Count a walk only
once across heat and tracks. Own walks come first, then shared walks and public routes. With more than five
hits, open the short list immediately. Otherwise a personal track opens review even across a public route.
Its choice count opens the other lines at that spot. Keep grouped heat visits and overlapping public routes
together on the card. Tap the page count for the short list. The first card leaves the map still. The arrows wrap.
An arrow or a swipe within the card fits that page’s walk, route or section above or beside
the card if it would otherwise be out of view. Panning while the preview loads cancels the pending fit.
Choosing a personal walk from the short list opens its review directly, including a walk from the heatmap.
The count and Back both return to the list with that walk marked. A swipe from the edge previews Back. Android keeps both the pending request
and the loaded preview for the first tap, so opening the current page makes no second preview request.
A cancelled gesture leaves the camera and selection alone. See [D116](../decisions/guidance.md#d116) and [D120](../decisions/guidance.md#d120).

**Reports** — “Report a trail condition” opens a dialog. The choices are “Show it to other walkers” and
“Only TurLink”. Privacy always goes to TurLink alone. Back from marking a spot returns to the draft.
Read up to three files with Android’s picker. Re-encode them without metadata, check the camera positions
and pin against current hidden zones before each write, and keep the draft in memory for this account.
On a manual retry reuse any reserved IDs until rejected. A public report’s thumbnail expands in the panel
or its map dialog. Fetch public pictures without an account. Keep report photos separate from the route gallery.

**Following** — Keep the route facts with the geometry selected when Follow started, including after a restart.
A saved copy from an older build still works without these details. The route sheet can show the description,
public places, elevation profile and credit offline. Only a press for photos asks for images. Dismissing a
picture leaves guidance and recording alone. Older saved copies can still open the finder preview while idle.

**Public detail controls** — `route-details-ascent`, `route-details-time`, `route-season`, `route-suitable`,
`route-profile`, `route-profile-readout`, `route-profile-handle`, `route-places`, `route-places-toggle`,
`route-place-open`, `route-place-locate`, `route-place-dialog`, `route-place-zoom`, `route-place-close`,
`open-route-photos`, `photo-carousel`, `route-photo-open-{id}`, `route-photo-gallery`, `route-photo-locate`,
`route-photo-previous`, `route-photo-next`, `route-photo-close`, `route-photo-retry`, `map-follow-details`,
`map-follow-details-toggle`. Shared wording comes from `routes.community.*`, `routes.preview.*`, `trip.story.*`
and `community.photos.*`, with Android resources in `route_preview.xml` and `walk_editor.xml`.

**Controls** — `route-tabs`, `route-tab-public`, `route-tab-mine`, `route-tab-favourites`, `route-tab-badge`, `route-public`,
`map-finder-mine-view`, `route-search`, `route-activities`, `route-chips`, `route-all`, `route-activity-{activity}`,
`route-shade`, `route-line`, `route-line-state`, `route-area`, `route-results`, `route-row-{id}`, `route-elsewhere`,
`route-inside`, `route-source-{id}`, `route-author`, `route-description`, `route-access`, `route-original`,
`route-changes`, `route-licence`, `route-stopped`, `route-rest`, `route-retry`, `route-widen`, `route-every-activity`, `route-credit`,
`route-card`, `route-pages`, `route-previous`, `route-next`, `route-pick`, `route-choice-{index}`, `route-handle`, `route-details`, `route-details-length`, `route-details-segments`,
`route-details-road`, `route-details-added`, `route-details-source`, `route-details-updated`, `route-chooser`,
`route-choice-{id}`, `route-preview`, `route-preview-title`, `route-preview-going`, `route-preview-start`,
`route-back`, `route-more`, `route-part-strip`, `route-whole`, `route-parts`, `route-part-{number}`, `route-parts-all`, `route-zoom-in`, `route-messages`,
`route-messages-toggle`, `route-message-{number}`, `route-report-signin`, `route-report-open`,
`route-report-category`, `route-report-observed`, `route-report-message`, `route-report-pin`, `route-report-submit`,
`route-report-cancel`, `route-report-error`, `route-report-sent`, `route-report-category-{kind}`,
`route-report-observed-dialog`, `route-report-observed-ok`, `route-photo-marker`, `route-photo-strip`,
`route-photo-pin`, `route-report-dialog`, `route-report-audience-walkers`, `route-report-audience-turlink`,
`route-report-photos`, `route-report-remove-{index}`, `route-report-photo-{id}`, `route-report-detail`,
`route-report-detail-close`

**Text** — `routes.*`, `catalogue.follow.*`, `map.finder.tab_public`, `map.finder.tab_mine`,
`routes.selection.clear`, `routes.details.*`, `routes.community.*`, `routes.preview.no_messages`,
`routes.preview.walker`, `routes.area.view`, `routes.area.middle`

**API** — `POST /api/routes/search`, `GET /api/routes/{id}`, `GET /api/routes/{id}/line`,
`GET /api/routes/{id}/reports`, `GET /api/routes/map`, `POST /api/route-reports`,
`POST /api/route-reports/photos`, `GET /api/routes/report-photos/{id}/{size}`,
`GET /api/routes/{id}/photos?revision=`, `GET /api/routes/photos/{photo}/{size}`

</details>

## Favourite routes

- **What a person sees and can do** — Star a route or outing. Favoritter lists all sources together, most recently saved first. Each row leads with the route name. Search also matches its number. A guest keeps them on this device (“på denne enheten”).
- **Rules it obeys** — R10a, R23, R39, R51. Limit each account to 500. Serialize changes and wait while recording or paused.
- **Decisions behind it** — [D67](../decisions/controls.md#d67)
- **Shared across platforms** — Ask before transferring guest favourites. Remove the local copies only after confirmation from the server. A walker's route says so in its row, and the credit under the list is the catalogue's alone. Once a walker has taken a route back, a guest's phone keeps only its id.
- **Android's own mechanism** — Guest stars live in preferences excluded from backups. Account results stay in memory.
- **Where the code is** — `favourites/` `ui/map/FavouriteRows.kt`
- **How it was checked** — `FavouritesTest` `HttpFavouritesApiTest` `MapFavouritesTest`. Check focus on return with TalkBack.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `route-favourite`, `map-finder-favourites`, `route-kept-{id}`, `route-source-{id}`, `route-lost-{id}`,
`route-remove-{id}`, `route-favourites-unread`, `route-favourites-retry`, `route-favourites-guest`,
`map-note-favourite`, `map-note-adopt-favourites`, `map-adopt`, `map-adopt-yes`, `map-adopt-no`

**Text** — `routes.favourite.*`, `map.adopt.*`, `map.settings.remove_all_favourites`, `api.error.favourites_full`,
`routes.favourite.full`, `map.adopt.full`

**API** — `GET /api/favourites`, `POST /api/favourites`, `PUT /api/favourites/{id}`, `DELETE /api/favourites/{id}`

</details>

## Heatmap and offline copies

- **What a person sees and can do** — Signed-in users can show their finished walks and optionally the parts friends shared. Tap a single personal walk to review it. Where walks meet, page by name, date and distance. Point at a line to see its details. Point at a row or move keyboard focus to highlight its path.
- **Rules it obeys** — R10, R19, R23, R24, R30, R41. Default off. Never request heat while recording or paused. Round the centre and span on a 0.25° grid even without hidden zones. Lower the request zoom until the whole region fits 64 tiles per side.
- **Decisions behind it** — [D29](../decisions/maps.md#d29) · [D31](../decisions/maps.md#d31) · [D35](../decisions/maps.md#d35) · [D37](../decisions/maps.md#d37) · [D57](../decisions/controls.md#d57) · [D112](../decisions/guidance.md#d112) · [D119](../decisions/guidance.md#d119)
- **Shared across platforms** — Draw separate lines or dots above My tracks. Use the curves as returned by the server. On Android and web, use the same seven colours from sky blue through violet to red for 1, 2, 3, 4, 6, 8 and 12 or more walks. Only zoom changes line width. Keep the terrain and labels visible, with no glow or outline around the lines. Unselected routes use a deeper purple (`#552044`) under heat and return to `#8a2f6b` when heat is off. Opacity stays at 90% for named routes and 78% for paths. Personal tracks are solid green. The scale in Layers shows how the colours correspond to trip counts. Zoom preserves paths and counts. Heat and My tracks share the same pages.
- **Android's own mechanism** — MapLibre hit testing uses only local indices. Changing account or hiding the source clears its selection. A failed refresh or a pan to a different area keeps the pressed page. Room keeps up to 300 track lines, 12 trips and eight owner-only heat regions per account. Replies over 1 MiB stay in memory. Guests have no cache.
- **Where the code is** — `trips/TripsModel.kt` `trips/Boxes.kt` `ui/map/HeatPaint.kt` `ui/map/HeatLayers.kt` `ui/map/HeatWalks.kt` `data/db/`
- **How it was checked** — `TripsCacheContractTest` `TripsCacheErasureTest` `BoxesTest` `TripsJsonTest` `TripsModelTest` `HeatLayersTest` `HeatColoursTest` `MapTrailHitsTest` `TripListsTest`.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `map-layer-heatmap`, `map-heat-friends`, `map-heat-signin`, `map-heat-signin-note`, `map-heat-note`, `route-card`, `route-pick`, `route-choice-{index}`

**Text** — `map.layers.heatmap`, `map.layers.heat_friends`, `map.layers.heat_too_wide`, `map.layers.heat_failed`,
`map.guest.sign_in_for`

**API** — `GET /api/trips/heat?lines=1&bbox=…&z=…` with optional `friends=1`, `GET /api/trips/lines`, `GET /api/trips/{uuid}?max_points=`

</details>
