# TurLink Android changelog

See the [feature guide](docs/mobile-features.md) for behavior and the earlier history.
Record Google Play dates and versions only after public availability is confirmed.

## Unreleased

- 2026-12-29 · [D107](docs/decisions/guidance.md#d107) · Share a recording by link, with an optional password, or with the friends online when you confirm. The map shows when others can follow you so you can stop sharing without ending your walk.

- 2026-12-29 · #9 · Registration suggests a username from your full name to save typing. TurLink can add four digits if it’s taken. Change or clear the suggestion at any time.
- 2026-12-29 · R7, R29, R39, R43 · Keep friends on the live map through a lost answer. After an unclear answer to Accept or in the share sheet, read the list again and say that the outcome is uncertain, so that nobody makes a second link without knowing. Turning the phone no longer stops the share sheet or loses an answer. A friend's trip that is too short to show is listed, and its “new” count goes away.

- 2026-12-29 · [Account](docs/features/account.md#account-and-sign-in) · Keep signup in the app. Read and accept the latest terms when published. The phone performs TurLink’s security check to discourage automated signups.

- 2026-12-29 · [Sharing](docs/features/sharing.md) · Explain who can see your name and trip before you make a link. Treat copied map views as sensitive because they can pinpoint a place.
- 2026-12-29 · R19–R21 · Keep recordings on the phone and pause uploads if a hidden zone is damaged. Protect nearby places across the date line and block cleanup until the zone is usable.
- 2026-12-29 · [Map privacy](docs/features/map.md#map-controls-and-layers) · Check map styles before loading them so only Satellite can request Esri imagery. Exclude every app folder from cloud backups and device transfers.
- 2026-12-29 · [Build setup](docs/dev-environment.md) · Verify new Gradle downloads against the published checksum before running the build.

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
