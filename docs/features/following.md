# Route guidance

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Following a route

- **What a person sees and can do** — Open the purple route and blue recording from separate halves of the bar. Tap or drag the phone handle (`route-handle`) to fold either menu to its title and restore it. Following and recording continue. Choose an optional goal. Walk either direction without an arrival prompt.
- **Rules it obeys** — R9, R27, R36, R38, R40, R41. Keep the route on device before starting. Warn only by request after two fixes beyond 50 m. Return within 40 m. Show missing position after 30 s.
- **Decisions behind it** — [D18](../decisions/foundations.md#d18) · [D29](../decisions/maps.md#d29) · [D32](../decisions/maps.md#d32) · [D34](../decisions/maps.md#d34) · [D35](../decisions/maps.md#d35) · [D36](../decisions/maps.md#d36) · [D55](../decisions/controls.md#d55) · [D59](../decisions/controls.md#d59) · [D89](../decisions/guidance.md#d89) · [D90](../decisions/guidance.md#d90)
- **Shared across platforms** — Keep one sheet open. Reaching a goal clears it. Show metre distances below 1 km, then kilometres to one decimal.
- **Android's own mechanism** — A second foreground location service follows independently. Combine notifications while recording and keep lock-screen text private.
- **Where the code is** — `follow/FollowService.kt` `trips/Guide.kt` `trips/Follow.kt`
- **How it was checked** — `GuideTest` `FollowSessionTest` `FollowPairTest`. Check screen-off behavior and restart restrictions.

<details>
<summary>IDs and keys · behavior</summary>

Keep the route purple and the recording blue. Show exact metres under 100 m, then tens of metres below 1 km. Clear a
goal when reached. The sheet for either activity closes the other.

“Om turen” (`map-follow-about`) opens the full route details or the saved walk review without a list.
For a public route, use the followed part only if the publication still matches the saved revision. Close returns
to guidance. Hide the action while recording and for link walks. See [D121](../decisions/guidance.md#d121).

On Android phones the centred line (`route-handle`, “Endre høyden på panelet” / “Resize panel”) stays above the scrolling content, as on the
[route sheets](routes.md#marked-routes). Tap or pull down to leave the title visible. Tap or pull up to restore the
controls at the same scroll position. The goal, alerts and recording continue. Side cards have no handle. Covered by
`FollowPairTest` and `.maestro/follow.yaml`.

Following outlives the screen. Opening the app again shows the route that is still followed, for the guest or account
that chose it. Another account or Log out ends it. A login that ends elsewhere does not, also when the system starts the
service again ([D108](../decisions/guidance.md#d108)). Start no route while Log out sends what is queued, and look once
more for one when it has.

**Controls** — `map-pair`, `map-pair-route`, `map-pair-walk`, `map-follow-state`, `map-pair-numbers`,
`map-route-sheet`, `map-goal-start`, `map-goal-end`, `map-goal-clear`, `map-follow-tell`, `map-follow-whole`,
`map-follow-stop`, `map-follow-about`, `map-walk-sheet`, `map-height-now`, `map-review-follow`,
`map-note-follow-back`, `map-note-follow-failed`, `shared-walk-same`

**Text** — `map.follow.*`, `map.walk.*`

**References** — `follow.json`, `guide.json`

</details>

## Following a marked route

- **What a person sees and can do** — Follow a whole route or one part offline. Branches use the nearest line, with no goal, end labels or distance remaining.
- **Rules it obeys** — R27. Load public geometry before starting. Reject closed, oversized or entirely ferry routes. Ask again if the version changed.
- **Decisions behind it** — [D59](../decisions/controls.md#d59) · [D89](../decisions/guidance.md#d89) · [D94](../decisions/guidance.md#d94)
- **Shared across platforms** — On simple routes label the ends, then add arrows only after goal selection. Keep Kartverket attribution visible on every route of the catalogue, and the walker's name and licence on a walker's.
- **Android's own mechanism** — The follow service keeps geometry in the local database until following stops.
- **Where the code is** — `routes/RouteLines.kt` `follow/FollowSession.kt` `trips/Ways.kt`
- **How it was checked** — `WaysTest` `RouteLinesTest` `FollowSessionTest`. Check loops and disconnected sections outdoors.

<details>
<summary>IDs and keys · API routes · behavior</summary>

Use `follow_lines` to recognize branching geometry. Keep the credit “© Kartverket (Turrutebasen, CC BY 4.0,
processed by TurLink)” visible while drawing the route. Of a walker's route the credit is “Kari Eksempel, walker
(CC BY 4.0)” instead (`map-credits-walker`), and the notice is kept with the route on the device. One kept by an older
build, with a way it ends and no source date, says only that it is from walkers.

**Controls** — `route-follow`, `route-follow-note`, `route-follow-state`, `route-following`, `map-credits-routes`,
`map-credits-walker`, `map-credits-day`

**Text** — `routes.follow.*`, `routes.mark.*`, `map.follow.*`, `routes.follow.note_app`

**References** — `ways.json`, `follow_lines`, `follow`

**API** — `GET /api/routes/{id}/geometry`

</details>
