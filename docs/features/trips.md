# Trips and trimming

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Trips and review

- **What a person sees and can do** — My tracks lists local and synced walks newest first. Search, toggle lines, replay a trip or manage your own recording. Tap a personal line to review it and tap empty ground to close it. Open the other choices at a crossing from the heading. Fit keeps the reviewed walk between its heading and playback controls. Fold those controls to the progress text with the phone handle.
- **Rules it obeys** — R10, R19, R24, R31, R38, R39, R40, R41, R44. Mine shows dates and nearby walks within 10 km, newest first. Mark shares seen after loading, by what the answer says is new and not by the rows that could be made of it. A friend's trip with nothing left between its hidden ends has no start: list it dimmed with `map.finder.unavailable`, called by its sharer when it has no name.
- **Decisions behind it** — [D29](../decisions/maps.md#d29) · [D30](../decisions/maps.md#d30) · [D33](../decisions/maps.md#d33) · [D34](../decisions/maps.md#d34) · [D36](../decisions/maps.md#d36) · [D44](../decisions/controls.md#d44) · [D48](../decisions/controls.md#d48) · [D52](../decisions/controls.md#d52) · [D96](../decisions/guidance.md#d96)
- **Shared across platforms** — Keep a saved trip visible while its line loads. Use the finder row for accessible review. Only owners can rename or delete.
- **Android's own mechanism** — Opening the finder closes the review even while its trip loads. A Compose slider exposes progress. MapLibre has no separate `map-marker-{uuid}` accessibility node.
- **Where the code is** — `trips/TripsModel.kt` `ui/map/MapFinder.kt` `ui/map/MapReview.kt`
- **How it was checked** — `TripsModelTest` `TripsModelSharedTest` `TripsJsonTest` `TripListsTest` `MapLinkModelTest` `FinderDatesTest` `DeviceTracksTest`. Measure large account performance.

<details>
<summary>IDs and keys · API routes</summary>

**Personal walk details** — An info circle shares the comparison card’s title action. Choosing a personal walk from the
short list opens review immediately. Its choice count returns to the same row. A full review shows the
date and start time in the walk’s original UTC offset. Include the recorded end when available, using the
trimmed times for a trimmed walk. A trip across midnight shows both dates. Duration still excludes pauses.
See [D122](../decisions/guidance.md#d122).

**Controls** — `map-fit`, `map-mine`, `map-mine-search`, `map-mine-list`, `map-mine-close`, `map-tracks`, `map-tracks-count`,
`map-trip-show-{uuid}`, `map-mine-empty`, `map-mine-none-found`, `map-mine-loading`, `map-mine-failed`,
`map-mine-guest`, `map-mine-signin`, `map-finder`, `map-finder-search`, `map-finder-list`, `map-finder-nearby`,
`map-finder-to-mine`, `map-finder-shared`, `map-finder-close`, `map-finder-signin`, `map-finder-empty`,
`map-finder-none-nearby`, `map-finder-none-shared`, `map-finder-shared-failed`, `map-finder-guest`,
`map-finder-add`, `map-trip-{uuid}`, `map-trip-drawing-{uuid}`, `map-review`,
`map-review-title`, `map-review-date`, `map-review-choices`, `route-handle`, `map-review-close`, `map-review-distance`, `map-review-ascent`, `map-review-time`,
`map-review-profile`, `map-review-handle`, `map-review-play`, `map-review-progress`, `map-review-follow`,
`map-review-edit`, `map-review-record`, `map-review-controller`, `map-review-owner`, `map-review-loading`,
`map-review-failed`, `map-trip-menu-{uuid}`, `map-trip-gpx-{uuid}`, `map-trip-rename-{uuid}`,
`map-trip-delete-{uuid}`, `map-trip-delete-yes`, `map-trip-delete-cancel`, `map-trip-rename`,
`map-trip-rename-field`, `map-trip-rename-save`, `map-trip-rename-cancel`, `map-note-review-failed`,
`map-note-rename-failed`

**References** — `next_cursor`

**API** — `GET /api/trips`, `GET /api/trips/lines`, `GET /api/trips/{uuid}?max_points=`, `PATCH /api/trips/{uuid}`,
`DELETE /api/trips/{uuid}`, `GET /api/trips/shared?limit=100`, `POST /api/trips/shared/seen`

</details>

## Trimming a trip

- **What a person sees and can do** — Drag two handles to trim a synced trip. Confirm the kept range or cancel. Offer a cut after a drive or 10 minutes stationary at the end.
- **Rules it obeys** — R19, R24, R38, R44, R45. Trim the server track, keep local originals intact and suppress suggestions inside hidden zones.
- **Decisions behind it** — [D60](../decisions/controls.md#d60)
- **Shared across platforms** — Use speed over time or height over distance without timestamps. Show discarded ends dashed and keep handles in view.
- **Android's own mechanism** — Accessible Compose sliders drive a background calculation.
- **Where the code is** — `trips/Trimmer.kt` `recording/Cuts.kt` `ui/map/TrimPanel.kt`
- **How it was checked** — `TrimTest` `TrimAxisTest` `TrimPanelTest` `scripts/e2e-trim.sh`. Check screen readers and long trips.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `map-trip-trim-{uuid}`, `map-trip-trim-waiting-{uuid}`, `map-trim`, `trim`, `trim-handle-{from,to}`,
`trim-{from,to}-{back,on}`, `trim-lost-{from,to}`, `trim-kept-{distance,time,ascent}`, `map-trim-cancel`,
`map-trim-save`, `map-trim-confirm`, `map-trim-confirm-yes`, `map-trim-problem`, `map-trim-retry`, `map-note-trim`,
`map-note-trim-open`, `trim-profile`, `map-trim-confirm-no`, `map-trim-kept-here`, `map-note-trim-close`

**Text** — `trim.*`, `map.trips.trim*`, `map.note.ends_in_*`, `api.error.trip_trim_too_short`

**References** — `trim.json`

**API** — `GET /api/trips/{uuid}?fields=seq,speed`, `POST /api/trips/{uuid}/trim`, `GET /api/trips?since=`,
`GET /api/trips/{uuid}`

</details>
