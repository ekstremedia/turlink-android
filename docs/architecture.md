# From GPS fix to saved trip

A walk can last longer than the screen, the map or the process that started it.
The recorder and the upload queue have separate lifetimes.

1. A [foreground service](../app/src/main/kotlin/no/turlink/app/recording/service/)
   feeds location updates to [Recorder](../app/src/main/kotlin/no/turlink/app/recording/Recorder.kt).
   Commands and fixes pass through one queue so a pause cannot race a write.
2. [Room](../app/src/main/kotlin/no/turlink/app/data/db/) stores the original for personal
   GPX export. [Hidden zones](../app/src/main/kotlin/no/turlink/app/recording/Zones.kt)
   exclude private stretches from the upload queue. Gaps start a new segment.
3. [Uploader](../app/src/main/kotlin/no/turlink/app/sync/Uploader.kt) sends numbered batches
   in order. WorkManager can retry when connectivity returns. Guests keep walks locally.
4. The [map](../app/src/main/kotlin/no/turlink/app/ui/map/) observes state. A separate
   [follow service](../app/src/main/kotlin/no/turlink/app/follow/) tracks progress against
   a saved route even when the map is closed.

## What leaves the device

Map requests reveal the area being viewed. Forecasts use the map centre rounded to
two decimals, including over a hidden zone. Satellite requests imagery directly from
Esri only while selected. Satellite tiles are excluded from the ambient cache.

The app stores full recordings and hidden zones in its private Room database for
offline recording and GPX export. These records rely on Android's storage protection.
The app separately encrypts sign-in credentials with a Keystore key. Both cloud backup
and device transfer rules exclude the database. Signing out keeps walks on the device.
Use **Remove everything from this device** to erase local recordings and zones.

The registration form reads its requirements from TurLink. When requested, the
[ALTCHA client](../app/src/main/kotlin/no/turlink/app/account/Registration.kt) performs
the security check on the phone. When the site offers username suggestions,
leaving the name field can send a username derived from the full name to TurLink
before signup. The request includes only the candidate and a one-use proof.
Registration gets a separate proof. No tracking service or third-party account is involved.

Live sharing requires a choice for each walk. Treat a share URL like a password.
The [3D viewer](../app/src/main/kotlin/no/turlink/app/flyover/) restricts web content to
the configured site. See [decisions](decisions.md) for the privacy boundaries.

## Shared calculations

The Android app calculates ascent, profiles and route progress in Kotlin.
[Shared test cases](../app/src/test/core-cases/) check the results against the Rust core.
The same folder has some of the server's real answers and the addresses in its mails. Hand such
an answer to the app's own reader or model with `serverAnswer` rather than writing it by hand.
Set `TURLINK_WEB` to the [server checkout](https://github.com/ekstremedia/turlink)
and run `scripts/sync-core-cases.sh --check` and `node scripts/sync-web-icons.mjs --check`
to compare fixtures and icons. Omit `--check` to refresh them after an upstream change.
`make verify` compares them too, and says so when it finds no checkout to compare with.
