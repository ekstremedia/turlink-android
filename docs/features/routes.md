# Marked routes, favourites and offline copies

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Marked routes

- **What a person sees and can do** — Find opens Routes first. Search a wider area repeats until a match or limit. Close the preview to retain the line, tap its name to reopen. Routes that walkers have published stand first and say so.
- **Rules it obeys** — Route catalogue. Pause catalogue traffic during recording and pauses. Search by rounded viewport. Never retry reports automatically or send a pin in a hidden zone.
- **Decisions behind it** — [D58](../decisions/controls.md#d58) · [D66](../decisions/controls.md#d66) · [D86](../decisions/guidance.md#d86) · [D93](../decisions/guidance.md#d93)
- **Shared across platforms** — Show reports with hazards first. Hide paths at the 20 km scale. Credit Turrutebasen © Kartverket, processed by TurLink (CC BY 4.0), but only for the catalogue's own routes. A walker's route names the walker or “Anonymous”, and its licence.
- **Android's own mechanism** — MapLibre filters route layers. Walkers' lines are a source of their own over the tiles. The date picker and report categories use native controls.
- **Where the code is** — `routes/` `ui/map/RoutePane.kt` `ui/map/RouteReport.kt`
- **How it was checked** — `RouteFinderTest` `RouteGateTest` `RouteSelectionTest` `RoutePathsTest` `RoutePaneTest` `MapCreditsTest`. Measure dense routes on a phone, and look at walkers' lines there.

<details>
<summary>IDs and keys · API routes · behavior</summary>

The account is only used for submitting a report. A failed reports request must never read as an empty list. Keep
the selected route visible until explicitly cleared.

**Walkers' routes** — Search with `source: all`. The answer has walkers' routes in the area, walkers' elsewhere
(`walker_elsewhere`), then the catalogue's in the area and elsewhere, so a heading stands wherever that changes. Ask for
a walker's route by its `community_revision` and never by the answer's `revision` or a `part`. Draw its `walker_path`: no
tile has it. An empty `source_url` in a notice means that a walker has made the route; `TurLink` as its `attribution`
means that they are not named. Only the two known licence addresses are links.

**Controls** — `route-tabs`, `route-tab-public`, `route-tab-mine`, `route-tab-badge`, `route-public`,
`map-finder-mine-view`, `route-search`, `route-activities`, `route-chips`, `route-all`, `route-activity-{activity}`,
`route-shade`, `route-line`, `route-line-state`, `route-area`, `route-results`, `route-row-{id}`, `route-elsewhere`,
`route-inside`, `route-source-{id}`, `route-author`, `route-description`, `route-access`, `route-original`,
`route-changes`, `route-licence`, `route-stopped`, `route-rest`, `route-retry`, `route-widen`, `route-every-activity`, `route-credit`,
`route-selected-open`, `route-selected-clear`, `route-details`, `route-details-length`, `route-details-segments`,
`route-details-road`, `route-details-added`, `route-details-source`, `route-details-updated`, `route-chooser`,
`route-choice-{id}`, `route-preview`, `route-preview-title`, `route-preview-going`, `route-preview-start`,
`route-back`, `route-parts`, `route-part-{number}`, `route-parts-all`, `route-zoom-in`, `route-messages`,
`route-messages-toggle`, `route-message-{number}`, `route-report-signin`, `route-report-open`,
`route-report-category`, `route-report-observed`, `route-report-message`, `route-report-pin`, `route-report-submit`,
`route-report-cancel`, `route-report-error`, `route-report-sent`, `route-report-category-{kind}`,
`route-report-observed-dialog`, `route-report-observed-ok`

**Text** — `routes.*`, `catalogue.follow.*`, `map.finder.tab_public`, `map.finder.tab_mine`,
`routes.selection.clear`, `routes.details.*`, `routes.community.*`, `routes.preview.no_messages`,
`routes.preview.walker`, `routes.area.view`, `routes.area.middle`

**API** — `POST /api/routes/search`, `GET /api/routes/{id}`, `GET /api/routes/{id}/line`,
`GET /api/routes/{id}/reports`, `GET /api/routes/map`, `POST /api/route-reports`

</details>

## Favourite routes

- **What a person sees and can do** — Star a route or outing. Favourites appear first under Mine and shared.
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

- **What a person sees and can do** — Signed-in users can show their finished walks and optionally the parts friends shared. Tap a line to open the usual review. Where walks meet, choose by name, date and distance. Point at a line to see its details. Point at a row or move keyboard focus to highlight its path.
- **Rules it obeys** — R10, R19, R23, R24, R30, R41. Default off. Never request heat while recording or paused. Round the centre and span on a 0.25° grid even without hidden zones. Lower the request zoom until the whole region fits 64 tiles per side.
- **Decisions behind it** — [D29](../decisions/maps.md#d29) · [D31](../decisions/maps.md#d31) · [D35](../decisions/maps.md#d35) · [D37](../decisions/maps.md#d37) · [D57](../decisions/controls.md#d57) · [D111](../decisions/guidance.md#d111)
- **Shared across platforms** — Draw separate lines or dots. One walk is purple, four orange and twelve yellow. Zoom preserves paths and counts. A footprint opens its walk. Elsewhere heat takes priority over My tracks. Dismiss the chooser with the cross, Back, Escape or a press outside it.
- **Android's own mechanism** — MapLibre hit testing uses only local indices. The picker disappears with the layer, answer or account. Room keeps up to 300 track lines, 12 trips and eight owner-only heat regions per account. Replies over 1 MiB stay in memory. Guests have no cache.
- **Where the code is** — `trips/TripsModel.kt` `trips/Boxes.kt` `ui/map/HeatLayers.kt` `ui/map/HeatWalks.kt` `data/db/`
- **How it was checked** — `TripsCacheContractTest` `TripsCacheErasureTest` `BoxesTest` `TripsJsonTest` `TripsModelTest` `HeatLayersTest` `TripListsTest`.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `map-layer-heatmap`, `map-heat-friends`, `map-heat-signin`, `map-heat-signin-note`, `map-heat-note`, `map-heat-walks`, `map-heat-walks-close`, `map-heat-walk-{uuid}`

**Text** — `map.layers.heatmap`, `map.layers.heat_walks`, `map.layers.heat_friends`, `map.layers.heat_too_wide`, `map.layers.heat_failed`,
`map.guest.sign_in_for`

**API** — `GET /api/trips/heat?lines=1&bbox=…&z=…` with optional `friends=1`, `GET /api/trips/lines`, `GET /api/trips/{uuid}?max_points=`

</details>
