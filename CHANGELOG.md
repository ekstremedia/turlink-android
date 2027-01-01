# TurLink Android changelog

See the [feature guide](docs/mobile-features.md) for behavior and the earlier history.
Record Google Play dates and versions only after public availability is confirmed.

## Unreleased

- 2027-01-01 · [turlink#95](https://github.com/ekstremedia/turlink/issues/95) · Tap or pull down the line above a route or recording to see more of the map. The row stays the same colour when pressed, and reopening the panel preserves your scroll position, also in My tracks and the list of routes at a crossing. The map stays where you left it when you fold the playback controls or come back from another screen.
- 2027-01-01 · [turlink#89](https://github.com/ekstremedia/turlink/issues/89) · Choose a walk from the overlap list to open its review directly. The arrows bring each route back into view after a pan. Hold a section in the strip to see its line and tap to choose it. The info circle beside a walk’s name opens the review, with the date and recorded start and finish times.

- 2027-01-01 · [turlink#89](https://github.com/ekstremedia/turlink/issues/89) · Tap a route to see it on the map with Follow beside the distance. Drag the handle down to the title for more map space, or up for details. The same handle works while following or recording.
- 2027-01-01 · [turlink#89](https://github.com/ekstremedia/turlink/issues/89) · Tap a solid green track to review your walk, even over a public route. Hold a row to see where it goes. Favourites shows saved routes together by name. Walking routes turn a deeper purple under the heatmap so they stand out from the coloured walks.

- 2027-01-01 · [turlink#89](https://github.com/ekstremedia/turlink/issues/89) · The heatmap now uses thin blue-to-red lines so you can tell nearby walks apart and see the terrain underneath.

- 2027-01-01 · [turlink#89](https://github.com/ekstremedia/turlink/issues/89) · See walking routes as the map opens. Tap a line to compare walks and routes, then open the section you want to follow. Its distance, climb, time and profile help you choose. Find routes now separates public routes, your walks and favourites. The map follows a name search, and the heatmap has a scale in Layers. Close clears the choice and Back returns one step. Fit and rotation keep the open walk or route in view.
- 2027-01-01 · [What your own build can do](docs/dev-environment.md#what-your-own-build-can-do) · The source is public. Explain what a build of your own can reach, and what only the maintainer can sign and publish.
- 2027-01-01 · [Review and merge](CONTRIBUTING.md#review-and-merge) · Run the full test suite on every pull request before it can merge, and check its description and changelog, as the web project does. An update that did not compile had reached `main`. Tester builds now start from a branch.

- 2026-12-31 · [turlink#84](https://github.com/ekstremedia/turlink/issues/84) · Tap a saved walk’s map to place a marker or move a photo. Choose a type by icon and keep the map in view while filling in the form. The editor and route suggestions now use the app’s theme so fields and buttons stay legible in dark mode.

- 2026-12-31 · [turlink#77](https://github.com/ekstremedia/turlink/issues/77) · Tap photos, places and published reports on a route. Include up to three pictures in a report and choose who can see it. A selected route hides unrelated lines until cleared, and My tracks no longer covers the heatmap colours.
- 2026-12-31 · [turlink#78](https://github.com/ekstremedia/turlink/issues/78) · Place the selected route below the weather so that long names leave room for the forecast and the clear button.

- 2026-12-31 · [turlink#48](https://github.com/ekstremedia/turlink/issues/48), [D112](docs/decisions/guidance.md#d112) · The heatmap now follows the walks as you zoom. Tap a line to open the walk or choose one where several meet.
- 2026-12-31 · [turlink#59](https://github.com/ekstremedia/turlink/issues/59) · Add places and photos to saved walks and submit a separate public route from your phone. Check review decisions and withdraw a submission. See photos, places, seasons and elevation before choosing a route. This lets walkers contribute and use detailed routes without opening the web editor.

- 2026-12-30 · turlink#38, [Sharing](docs/features/sharing.md#map-links-and-share-this-view) · Links to the map open the app at its new address, `/kart`, as well as at the old `/map`. Links the app opens or shares use the site's Norwegian addresses.
- 2026-12-30 · turlink#41, [D110](docs/decisions/guidance.md#d110) · Choose what a live link shows, change it while you share, open it in the browser and see how many are watching. The link also survives half an hour without contact, so that a tunnel or a valley does not end it for those who follow.
- 2026-12-30 · [Sharing](docs/features/sharing.md#sharing-a-finished-trip) · A link to a trip that is too short to show no longer offers it in 3D or as GPX, where there is nothing to see.
- 2026-12-29 · [D107](docs/decisions/guidance.md#d107) · Share a recording by link, with an optional password, or with the friends online when you confirm. The map shows when others can follow you so you can stop sharing without ending your walk.
- 2026-12-29 · [Routes](docs/features/routes.md#marked-routes) · Find the routes that walkers publish. They stand first in the list and are drawn on the map with their own line. The button in the mail about your route opens it in the app. Every such route names the walker and the licence, and Kartverket is no longer credited for it.

- 2026-12-29 · #9 · Registration suggests a username from your full name to save typing. TurLink can add four digits if it’s taken. Change or clear the suggestion at any time.
- 2026-12-29 · R7, R29, R39, R43 · Keep friends on the live map through a lost answer. After an unclear answer to Accept or in the share sheet, read the list again and say that the outcome is uncertain, so that nobody makes a second link without knowing. Turning the phone no longer stops the share sheet or loses an answer. A friend's trip that is too short to show is listed, and its “new” count goes away.

- 2026-12-29 · [Account](docs/features/account.md#account-and-sign-in) · Keep signup in the app. Read and accept the latest terms when published. The phone performs TurLink’s security check to discourage automated signups.
- 2026-12-29 · R13–R15, R23, R27 · Keep the route you follow when you open the app again, and keep recording when your login ends elsewhere, so nothing of a walk is lost on the way. Log out still ends both, and nobody who uses the phone after you finds them.
- 2026-12-29 · R23, R38 · Get a notification when your login ends elsewhere while you share a walk live, so you know when friends no longer see you.
- 2026-12-29 · R13, R14, R24 · Carry out Discard, Delete and “Stop” to “Still recording?” even on a weak network or when the app is closed right after. Discard stops the recording at once. Continue or Save takes a waiting Discard back, and it never touches your next walk.
- 2026-12-29 · R10a, R15 · Ask about moving a walk recorded while logged out also when you had answered before, and when you logged in during the walk. A no is remembered for the trips it was about. After a restart that walk is taken up again although you have logged in.
- 2026-12-29 · R11 · Send a finished trip when you open the app, when the network comes back and when you log in, and get long trips through on a weak signal in smaller parts.
- 2026-12-29 · R11, R38 · Keep a walk shared live on a slow connection and while older trips are being sent, however long that takes. Stop sharing waits for one request at most.
- 2026-12-29 · R44 · Show a trip you corrected or renamed on another device as it is there, also without a network and when you changed it before this update. The recording on the phone is not changed.
- 2026-12-29 · R13–R15, R20, R24, R27, R41 · With the phone's storage full, say that it could not be saved instead of closing the app. Pause still stops the recording, and Discard says when the walk could not be deleted.
- 2026-12-29 · R13, R19, R23, R24, R27, R31 · Open the map and take a press also when the storage is so full that nothing can be read. Delete, Rename and Record say when it could not be done. Log out stops the sharing and the recording all the same, and what could not be deleted from the phone is deleted when there is room, also after a restart.
- 2026-12-29 · R17 · Show your position as soon as you come back from allowing it in the phone's settings.
- 2026-12-29 · [Sharing](docs/features/sharing.md) · Explain who can see your name and trip before you make a link. Treat copied map views as sensitive because they can pinpoint a place.
- 2026-12-29 · [Map](docs/features/map.md#map-controls-and-layers) · Ask again for pieces of the map, names, contour lines and the style that did not load, without moving the map. A part of the map that fails does not keep the others waiting. Read the style anew when a new edition of the map has replaced the old one.
- 2026-12-29 · R19–R21 · Keep recordings on the phone and pause uploads if a hidden zone is damaged. Protect nearby places across the date line and block cleanup until the zone is usable.
- 2026-12-29 · [Map privacy](docs/features/map.md#map-controls-and-layers) · Check map styles before loading them so only Satellite can request Esri imagery. Exclude every app folder from cloud backups and device transfers.
- 2026-12-29 · R21 · Remove a hidden area from every uploaded trip, however many there are, and also from what was taken out of a trip corrected on the web. Show how many trips are checked, and say so if it stops early.
- 2026-12-29 · [Build setup](docs/dev-environment.md) · Verify new Gradle downloads against the published checksum before running the build.

- 2026-12-30 · #1 · Update AndroidX Core to 1.20.0, MapLibre Native to 13.8.1 and KSP to 2.3.16 for their fixes, among them a map that could stay blank after returning from the background.
- 2026-12-30 · #2 · Update org.json, which only the unit tests use, to 20261213 for its parsing fixes.

- 2026-12-29 · [Contributing](CONTRIBUTING.md) · Add issue forms and private reporting guidance. Review OkHttp updates separately for MapLibre compatibility.

- 2026-12-29 · [Emulator checks](scripts/__tests__/emulator.test.mjs) · Check the simulated boot state once, allow a busy runner more time, and explain how to find the small test map.

- 2026-12-29 · [Local setup](docs/dev-environment.md) · Check build prerequisites without Firebase, use the selected local port, and check DEX register limits in CI. Emulator commands check the device name to protect other working copies.

- 2026-12-29 · R14, R19–R21 · Apply new hidden zones even when an upload reply was lost. Stopping after standing still keeps the visible part of the walk. A fully hidden walk stays on the phone without sending its end time.

- 2026-12-29 · #60 · Keep late trip loads from reopening a closed review. Separate private tester notes from public build records and simplify contributor setup.
- 2026-12-29 · #59 · Let anyone read public release notes in Settings. Load them on demand to keep map startup fast.
- 2026-12-29 · #58 · Add a private walking calendar and saved-trip summaries so people can track progress and choose which walks count.

## Earlier work

- 2026-12-28 · #57 · Show layer choices with a single tap without changing the map.
- 2026-12-28 · #56 · Keep weather available over saved zones and remember radar controls on this device.
- 2026-12-27 · #55 · Sort nearby walks by date to make the newest saved walk easier to find.
