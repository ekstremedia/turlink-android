# Mobile features

## Why this file exists

Use this guide to match Android behavior on iOS. Each entry separates the shared
experience from Android implementation details and names the checks behind it.

## How to read it

Start with a feature or the [change log](#log). Expand an entry for its control IDs,
text keys and API routes. Android maps `map.note.welcome` to `map_note_welcome`.
Code paths start in [the app package](../app/src/main/kotlin/no/turlink/app/).

The [TurLink project](https://github.com/ekstremedia/turlink) owns the API, map
and design contracts. R numbers refer to map rules, D numbers to
[Android decisions](decisions.md). Use synthetic examples only.

## The entry template

For a visible change, update the linked topic and prepend a dated PR summary to the log.

```markdown
## Feature name

- **What a person sees and can do** — Actions in order
- **Rules it obeys** — Map rules and API constraints
- **Decisions behind it** — Linked decision numbers
- **Shared across platforms** — Defaults, IDs and text keys
- **Android's own mechanism** — Platform-specific behavior
- **Where the code is** — Source paths
- **How it was checked** — Tests and remaining gaps
```

## Features

- [Map, language and appearance](features/map.md)
- [Accounts, sign-in and settings](features/account.md)
- [Recording, hidden zones and GPX](features/recording.md)
- [Trips and trimming](features/trips.md)
- [Places and photos](features/editor.md)
- [Submitting and managing routes](features/contributions.md)
- [Private walking statistics](features/statistics.md)
- [Marked routes, favourites and offline copies](features/routes.md)
- [Following a route](features/following.md)
- [Friends and activity](features/friends.md)
- [Sharing, links and 3D](features/sharing.md)
- [Weather, warnings and radar](features/warnings.md)
- [Privacy and current limits](features/privacy.md)

## Android only, nothing to copy

- **Stack, app identity and tooling** — [D1](decisions/foundations.md#d1) · [D2](decisions/foundations.md#d2) · [D5](decisions/foundations.md#d5) · [D8](decisions/foundations.md#d8) · [D22](decisions/foundations.md#d22) · [D38](decisions/maps.md#d38) · [D91](decisions/guidance.md#d91)
- **Signing and private release settings** — [D3](decisions/foundations.md#d3) · [D4](decisions/foundations.md#d4) · [D6](decisions/foundations.md#d6)
- **Issue tracking, release records and platform scope** — [D7](decisions/foundations.md#d7) · [D42](decisions/maps.md#d42) · [D76](decisions/weather.md#d76) · [D77](decisions/weather.md#d77) · [D78](decisions/weather.md#d78)

## Log

Earlier PR numbers refer to the original Android development history.

- 2027-01-01 | [#30](https://github.com/ekstremedia/turlink-android/pull/30), [turlink#95](https://github.com/ekstremedia/turlink/issues/95) | On Android phones, tap or drag the centred line (`route-handle`) to fold [guidance and recording](features/following.md#following-a-route) to a title and restore the scroll position on reopening. Pressing the line here and in [Find routes](features/routes.md#marked-routes) leaves the row colour unchanged. My tracks, the chooser and playback keep their place too. Folding playback or returning from another screen leaves the camera still. D89. Covered by FollowPairTest, RouteSelectionTest, TripListsTest, ReviewRoomTest, MapLinkModelTest and Maestro follow.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Section strip](features/routes.md#marked-routes) (`route-part-strip`) previews a section on hold, hover or focus. Tap it to select that part. An arrow or swipe brings an off-screen line into view. Picking a personal walk from the overlap list opens its review with `map-review-choices`, including with Heat on. The first card and a hover keep the camera still. The personal card title (`route-preview-title`) has an info circle. [Review](features/trips.md#trips-and-review) shows date and clock times (`map-review-date`) separately from duration. R39, R41, D122. Covered by RouteViewTest, RoutesOnMapTest, MapRulesTest, RoutePaneTest, RoutePickerPreviewTest, FinderDatesTest, TripsModelTest and TripsCacheContractTest.

- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Route sheets](features/routes.md#marked-routes) on Android share a quiet, draggable `route-handle` with [guidance](features/following.md#following-a-route), recording and playback. Drag down to a single-line title or up for details. Følg ruten (`route-follow`) sits beside the distance. Om turen opens details alone and keeps guidance running. R27, R39, D121. Covered by MapLinkModelTest, FollowPairTest, RoutePaneTest and the route-card and route-part flows.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | Android and web open one route or a personal walk on the first tap. [Review](features/trips.md#trips-and-review) keeps the other choices at `map-review-choices`. Tap empty ground to close. Hold, hover or focus a row to isolate a line, including in Mine and Favoritter. Saved routes share one list. Tracks are solid green. Walking routes use deeper purple under heat on both platforms. R30, R39, R41, D120. Covered by RouteViewTest, RoutePickerPreviewTest and route-personal.

- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Heatmap](features/routes.md#heatmap-and-offline-copies) lines now stay thin on Android and web. Visits change the colour from blue to red. The legend under `map-layer-heatmap` follows the same scale. Both base maps retain their contrast (R30, D119). Covered by HeatLayersTest, HeatColoursTest and an emulator check of parallel walks and crossings.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Map layouts](features/routes.md#marked-routes) keep the map and review controls clear on rotation. Focus follows the heading, page and row. R30, R35 and R39. Android uses the system Back dispatcher and a single native map surface. Checked by RouteFocusTest, MapTrailHitsTest, ReviewRoomTest and the visual walk.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Heatmap](features/routes.md#heatmap-and-offline-copies) adds seven colours and a scale in Layers (R30, R35). Covered by HeatColoursTest, HeatLayersTest and LayerDetailsMenuTest.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Find routes](features/routes.md#marked-routes) has Turruter, Mine and Favoritter, the shared search layout and three phone heights (R39, R51, D118). Lag rute opens the editor. The map follows the search. Covered by FinderLevelTest, FinderCompatibilityTest and the find-routes and favourites-account flows.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Opened routes](features/routes.md#marked-routes) keep the title, highlight the pressed part and show length, ascent, time and a terrain profile (R39, D117). Følg ruten follows that part. Android also accepts older tiles. Covered by RoutePositionsTest, RouteTerrainTest and RouteDetailCardTest.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Route cards](features/routes.md#marked-routes) combine walks, heat and public lines (R30, R39, D116). At overlapping lines, page with arrows or an inside swipe and close to clear. Android uses predictive Back. Covered by RouteViewTest, RouteSelectionTest and the route-card flows.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | [Walking routes](features/map.md#map-controls-and-layers) appear at rest. Turruter (`map-routes`, R25a, R35, R39, D115) controls them independently of paths. Android reads versioned tiles without a list search, including older tiles. Covered by RoutePathsTest, PatientCallsTest, RouteFinderTest, LayerDetailsMenuTest and MapCreditsTest.
- 2027-01-01 | [#27](https://github.com/ekstremedia/turlink-android/pull/27), [turlink#89](https://github.com/ekstremedia/turlink/issues/89) | Fit (`map-fit`, R38) frames the [reviewed walk](features/trips.md#trips-and-review) alone. Resizing the window fits the opened route again and preserves the camera for Back. Covered by MapScreenModelTest and MapLinkModelTest.
- 2026-12-31 | D114, #25, [turlink#84](https://github.com/ekstremedia/turlink/issues/84) | [Places and photos](features/editor.md#places) use a tap or the map centre to place a marker. Choose a type from the icon sheet or fine-tune a photo with the slider. The editor, [route suggestions](features/contributions.md#suggest-and-manage-routes) and dialogs follow the app theme.

- 2026-12-31 | D113, #24, [turlink#77](https://github.com/ekstremedia/turlink/issues/77), [turlink#78](https://github.com/ekstremedia/turlink/issues/78) | [Marked routes](features/routes.md#marked-routes) keep photo groups on the map and show place and report pictures. Choose an audience and attach pictures to a report. The selected name fits below the weather. [Heat](features/routes.md#heatmap-and-offline-copies) stays visible with My tracks.
- 2026-12-31 | D112, #23, [turlink#48](https://github.com/ekstremedia/turlink/issues/48) | [The heatmap](features/routes.md#heatmap-and-offline-copies) keeps each path and colour as you zoom. A tap opens the walk or “Walks here” (`map.layers.heat_walks`, `map-heat-walks`). Point at or focus `map-heat-walk-{uuid}` to highlight the path. All platforms use the rounded R30 region, grouped lines and local hits. Android keeps only owner heat offline. Covered by `TripsModelTest`, `HeatLayersTest` and `TripListsTest`.
- 2026-12-31 | #22, turlink#59 | [Suggest a public copy](features/contributions.md#suggest-and-manage-routes) after saving or from My tracks. Choose the section, [places and photos](features/editor.md#places), see the review decision and withdraw. [Route details](features/routes.md#marked-routes) show the elevation, season, suitability, places and pictures. iOS can use the same account routes and place identifiers. Covered by PublicationTest, UploaderTest, ReviewMenuTest, WalkPicturesTest, RouteHighlightsTest and the record-finish, follow, walk-editor, walk-withdraw and route-showcase Maestro flows.

- 2026-12-30 | turlink#38 | [A map link](features/sharing.md#map-links-and-share-this-view) opens the app at `/kart`, the map's new address, and still at `/map`, also under `/nn`, `/en` and `/es`. Everything the app opens or shares on the site now has the Norwegian address: `/kart`, `/rediger-kart`, `/om`, `/personvern`, `/vilkar`, `/glemt-passord` and `/profil/rediger`. Covered by `AppLinksTest`, `BrowserLinkTest`, `ApiEndpointTest` and `MapLinkModelTest`. iPhone: `ViewLink` has to accept `/kart`, and its own links move the same way.
- 2026-12-30 | D110, turlink#41 | [Choose what a live link shows](features/sharing.md#sharing-a-walk-live), all or none at once, before it is made and while it is shared, and open it in the browser. See how many are watching. A link waits 30 minutes for a phone without contact and tells those who follow. Covered by `LiveSharingTest`, `PlannedRouteTest`, `LiveSharingViewsTest`, `HttpTripApiTest` and the live Maestro flow. iPhone: cannot make a link yet.
- 2026-12-30 | R28 | [A shared link](features/sharing.md#sharing-a-finished-trip) to a trip that is too short to show (`cut.empty`) no longer offers `shared-flyover` or `shared-gpx`, as on the web: `gpx` tells what the share allows, also of a file that would have no point. iOS does the same in [turlink-ios #10](https://github.com/ekstremedia/turlink-ios/pull/10). Covered by `SharedTripUnavailableTest`.
- 2026-12-29 | D107 | [Share live](features/sharing.md#sharing-a-walk-live) from the map by link, with an optional password, or with chosen friends or friends online now. Check the map indicator and stop without ending the recording. Covered by `LiveSharingTest`, `HttpTripApiTest`, `LiveSharingViewsTest` and the live Maestro flow.
- 2026-12-29 | R40, R51 | [Walkers' routes](features/routes.md#marked-routes) are found, drawn and credited. The search sends `source: all`; a row with `community_revision` says `routes.community.walkers` (`route-source-{id}`), is opened in that version without a part, and is drawn from its `walker_path`, as no tile has it. `walker_elsewhere` decides which heading a walker's row is under, never its place in the list. The preview names the walker or `routes.community.anonymous`, with the licence that the notice has. An empty `source_url` means a walker's route: never credit Turrutebasen or Kartverket for it, in the preview, the map credits, a followed route or the favourites. `/map?r={uuid}` from a mail opens and frames that route. iOS has the same rules in [turlink-ios #8](https://github.com/ekstremedia/turlink-ios/pull/8), except for the address from a mail, which opens the website there. Covered by `HttpRoutesApiTest`, `RouteFinderTest`, `RoutePathsTest`, `RoutesJsonTest`, `RoutePaneTest`, `MapCreditsTest`, `FavouritesTest`, `FavouritesViewTest`, `AppLinksTest`, `LinkIntakeTest` and `MapLinkModelTest`. The lines on the map have not been looked at on a device.
- 2026-12-29 | #9 | Registration suggests a username from the full name and checks it with TurLink when supported. A taken name gets a four-digit alternative. Editing or clearing the username keeps that choice. Covered by `RegistrationTest`, `RegistrationFormTest` and `AccountProfileTest`.
- 2026-12-29 | R7, R29, R39, R43 | One lost answer no longer takes [live friends](features/friends.md#live-friends) off the map: the read is tried again after 1 and 2 seconds, and they go if those are lost too. After an unclear answer to Accept the [list of friends](features/friends.md#friends) is read again, and so are the shares in the [share sheet](features/sharing.md#sharing-a-finished-trip) before its buttons are free, both with the web's words for an uncertain outcome. A phone that is turned loses neither a press nor the loading. A shared trip with nothing left between its hidden ends is a [row that cannot be opened](features/trips.md#trips-and-review), and the count of new ones goes. On iOS turning the phone was no problem. The other four are in [turlink-ios #10](https://github.com/ekstremedia/turlink-ios/pull/10). Covered by `LiveFriendsTest`, `FriendsModelTest`, `SharesModelTest`, `TurnedPhoneTest`, `SettingsAndShareTest`, `TripsJsonTest`, `TripsModelSharedTest` and `TripListsTest`.
- 2026-12-29 | D105 | [Native signup](features/account.md#account-and-sign-in) shows the current terms when published and checks each protected registration on the device. Covered by `RegistrationTest` and `RegistrationFormTest`.
- 2026-12-29 | R13–R15, R17, R23, R27 | A [followed route](features/following.md#following-a-route) goes on when the app is opened again, and a login that ends elsewhere stops neither it nor the [recording](features/recording.md#recording-a-walk). After a restart a guest finds only what the account whose login ended by itself was in the middle of, never what a log out or an earlier version left. Log out ends both, also a walk that is only on the phone's storage and a route that starts meanwhile. A [live sharing](features/sharing.md#sharing-a-walk-live) whose login ended is told with the notification for one that ends by itself. Discard and delete are carried out also when the app is closed during a slow upload. Continue or Save takes a waiting Discard back, and neither it nor a waiting Stop touches the next walk. “Stop” to “Still recording?” closes the question at once. A location given in the phone's settings is seen on the way back. The iPhone app already keeps the route and the walk. Covered by `MapScreenModelTest`, `RecordingGraphTest`, `RecorderTest`, `RecordingSessionTest`, `FollowServiceTest`, `LiveSharingTest`, `SealedSessionStoreTest`, `AndroidTripsDepsTest`, `UploadWorkerTest` and `PermissionFlowTest`.
- 2026-12-29 | D109, R13, R19, R23, R24, R27 | A storage so [full](features/recording.md#recording-a-walk) that the database cannot be opened no longer closes the app: not at its start, at a press, from the notification, after a restart of the phone or in a followed route. Delete, Rename, Record and the GPX files say that it could not be done. Log out stops the live sharing and the recording also when the walk's end cannot be written. That end, a deleted account's data and the copies of a deleted trip or a former friend's trips are written down and dealt with later, also at the next start. What has been kept since stays. A deleted account whose data is still on the phone is told so. Covered by `MapStorageTest`, `OwedTest`, `RecordingGraphTest`, `FullStorageServicesTest`, `TurLinkApplicationTest`, `TripsModelStorageTest` and `TripsCacheContractTest`.
- 2026-12-29 | R10a, R11, R15, R44 | [Guest trips and upload](features/recording.md#guest-trips-and-upload): the question about a guest's trips comes for each that was not declined, also for a walk that somebody signed in during, and a yes moves only those. What waits is sent when the map is seen, the network returns or somebody signs in. A batch without an answer is halved, down to 50 points. A walk goes on from the number the server names after a checkpoint, whatever it is. A trip corrected or renamed elsewhere is shown so on the phone that recorded it, also when that was before the update: the whole list is read once. A name given on the phone while the list is on its way stays. The same for iOS is in [turlink-ios #9](https://github.com/ekstremedia/turlink-ios/pull/9) and [turlink-ios #11](https://github.com/ekstremedia/turlink-ios/pull/11). Covered by `LibraryTest`, `RecorderTest`, `UploaderTest`, `UploadWorkerTest`, `LiveSharingTest`, `CutFollowerTest`, `TrimmerTest` and `MapScreenModelTest`.
- 2026-12-29 | R13–R15, R20, R24, R27, R41 | A [full storage](features/recording.md#recording-a-walk) no longer closes the app, on the map or from the notification. A pause that cannot be written is one all the same and loses no walking time. A Discard that cannot be written keeps the walk and says so. A route that finds no room is not followed, and the one followed before goes on. The same for iOS is in [turlink-ios #11](https://github.com/ekstremedia/turlink-ios/pull/11). Covered by `RecorderTest`, `RecordingSessionTest`, `RecordingGraphTest`, `MapScreenModelTest`, `RoomTripsCacheStorageTest` and `TripsModelStorageTest`.
- 2026-12-29 | R28 | [Sharing](features/sharing.md#sharing-a-finished-trip) explains who sees the name and trip before creating a link. Android marks a copied map view sensitive. Covered by `SettingsAndShareTest` and `LinkActionsTest`.
- 2026-12-29 | R7, R35, R43 | What did not load of the [map](features/map.md#map-controls-and-layers) is asked for again at once when the network is back or the map comes in front, and else after 5, 15, 45 and then every 60 seconds. A `404` is not, but it makes the app read the style anew, for a new edition of the map. A part that fails leaves the others alone, names come once their letters do, and nothing is asked of Esri after another map is chosen. Covered by `PatientCallsTest`, `MapClientTest`, `LayerStyleTest`, `ContourTilesTest` and `StyleAddressTest`.
- 2026-12-29 | R19–R21 | [Hidden zones](features/recording.md#hidden-zones) pause uploads when damaged and protect nearby places across the date line. Covered by `PrivacyBoundaryTest`, `ZonesTest`, `BoxesTest` and `LiveSharingTest`.
- 2026-12-29 | R21 | Cleaning a [hidden zone](features/recording.md#hidden-zones) out of past trips now reaches corrected trips and gets through accounts with more trips than the server takes requests for in a minute. The same for iOS is in [turlink-ios #7](https://github.com/ekstremedia/turlink-ios/pull/7). Covered by `LibraryTest`, `HttpTripApiTest`, `MapScreenModelTest` and `SettingsAndShareTest`.
- 2026-12-29 | R8 | [Map layers](features/map.md#map-controls-and-layers) use the offline fallback if a style names an unapproved source. Only Satellite allows Esri imagery. Covered by `StyleAddressTest`.
- 2026-12-29 | R19–R21 | [Hidden zones and upload](features/recording.md#guest-trips-and-upload) now reconcile uncertain batches before renumbering points. Both apps keep empty walks local. Covered by `UploaderTest`, `HttpTripApiTest` and `MigrationTest`.
- 2026-12-29 | #60 | Keep a closed trip review from reopening over the route finder when loading finishes.
- 2026-12-29 | #59 | Read public release notes in Settings without signing in.
- 2026-12-29 | #58 | Browse private walking statistics, choose which trips count and see summaries after saving.
- 2026-12-28 | #57 | Tap Layers once to open or close map options.
- 2026-12-28 | #56 | Kept weather over saved zones, added radar controls and safer Yr links, restored saved lines and illustrated unavailable trips.
- 2026-12-27 | #55 | Dated nearby trips and sorted them newest first.
- 2026-12-27 | #53 | Unified controls and motion, improved small-screen layouts and distinguished walk and route profiles.
- 2026-12-27 | #52 | Added following for branching and disconnected routes and corrected arrows near gaps.
- 2026-12-27 | #51 | Reordered route previews, added walker reports and fixed route framing and language fallback.
- 2026-12-27 | #50 | Fixed false offline errors after inactivity.
- 2026-12-27 | #49 | Aligned map controls and kept route endpoints clear of panels.
- 2026-12-27 | #48 | Paired route guidance with recording, combined notifications and made off-route warnings optional.
- 2026-12-27 | #47 | Added zoom buttons and kept the chosen zoom while following.
- 2026-12-26 | #42 | Added wider search and persistent route previews.
- 2026-12-26 | #40 | Added precipitation radar and tap-outside dismissal for weather and layers.
- 2026-12-26 | #38 | Added short-term rain forecasts and route and map warnings, including saved warnings during a walk.
- 2026-12-25 | #34 | Added weather, favourites, live sharing, activity, map links and account controls. Updated styling and permissions.
- 2026-12-24 | #32 | Added trip trimming and made Stop following reliable.
- 2026-12-24 | #31 | Added offline following for marked routes.
- 2026-12-24 | #30 | Added marked routes to Find.
- 2026-12-24 | #29 | Made regional trip queries consistent around hidden zones.
- 2026-12-24 | #28 | Added password checks, passkey management and signed-in devices.
- 2026-12-24 | #27 | Reduced false arrival alerts before the later change to optional goals.
- 2026-12-24 | #25 | Smoothed elevation, delayed upload warnings and made walk statistics collapsible.
- 2026-12-22 | #19 | Added screen transitions, full-screen recording status and safer permission handling.
- 2026-12-22 | #18 | Made map credits collapsible.
- 2026-12-22 | #17 | Added combined map gestures, compass reset and heading follow.
- 2026-12-22 | #16 | Improved account errors, camera retention, height readings, language, settings, track lists and sharing.
- 2026-12-20 | #14 | Added a welcome note on the map after sign-in or registration.
