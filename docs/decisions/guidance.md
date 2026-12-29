# Guidance and recent changes

[All decisions](../decisions.md) · [Mobile features](../mobile-features.md)

## Route guidance and layout

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d86"></a>D86 | **Wider search**<br>2026-12-26 | Zoom out around the view centre to show what a wider search covers. Keep the selected line visible when its panel closes. |
| <a id="d87"></a>D87 | **Tracking zoom**<br>2026-12-26 | Move to street scale when tracking starts, then preserve manual zoom so the walker can see a wider area. |
| <a id="d88"></a>D88 | **Zoom controls**<br>2026-12-27 | Keep zoom beside Layers and Share with usable touch targets. A hidden zoom control makes one-handed use harder. |
| <a id="d89"></a>D89 | **Walking and following**<br>2026-12-27 | Keep the route and recorded walk independent in a split bar. Show distance to the route and allow explicit goals. Detours make an inferred destination unreliable. |
| <a id="d90"></a>D90 | **Combined notification**<br>2026-12-27 | Show one notification with recording controls and route status when both services run. Omit names and locations on the lock screen. |
| <a id="d91"></a>D91 | **DEX size**<br>2026-12-27 | Reject app methods above 240 DEX registers. A large Compose function crossed the toolchain's 255-register boundary and failed verification on device. |
| <a id="d92"></a>D92 | **Map spacing**<br>2026-12-27 | Align overlays to shared edges. Let a sheet displace controls and reposition credits so small screens retain readable labels. |
| <a id="d93"></a>D93 | **Route preview**<br>2026-12-27 | Lead with identifying details and relevant warnings. Put reports and secondary facts within reach while keeping the route visible. |
| <a id="d94"></a>D94 | **Branching routes**<br>2026-12-27 | Track distance to the nearest actual segment. Never bridge disconnected lines or infer a goal at a fork. |
| <a id="d95"></a>D95 | **Shared components**<br>2026-12-27 | Use common buttons, fields, dialogs and motion timings. Animate local changes without resizing entire lists over the map. |
| <a id="d96"></a>D96 | **Nearby trips**<br>2026-12-27 | Filter by visible points within 10 km, then sort by recording date. Distance alone puts old walks ahead of recent ones. |

## Recent changes

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d97"></a>D97 | **Weather privacy**<br>2026-12-28 | TurLink receives a rounded map centre even over saved zones. Recheck protection before opening Yr or querying a route start. Restore radar locally and paused to avoid automatic playback. |
| <a id="d98"></a>D98 | **Unavailable trips**<br>2026-12-28 | Render one local contour illustration for every unavailable link. It needs no trip data or additional request. |
| <a id="d99"></a>D99 | **Layer selection**<br>2026-12-28 | A single tap toggles the panel. Selecting a base map is a separate action to avoid accidental imagery downloads. |
| <a id="d100"></a>D100 | **Private walking statistics**<br>2026-12-29 | The maintainer chose server totals so devices agree even with simplified tracks. Use one adjustable chart instead of tiny hourly targets. Load months on demand and keep offline copies outside backups, separate for each account. |
| <a id="d101"></a>D101 | **Public release notes**<br>2026-12-29 | The maintainer keeps tester notes private. Settings requests published updates on demand without credentials, so guests see current notes without adding startup work or bundling a stale list. |
| <a id="d102"></a>D102 | **Hidden zones after a lost reply**<br>2026-12-29 | The Android team requests a new upload epoch before changing uncertain queue positions. Reading a sequence number alone leaves a delayed batch free to arrive. Recheck the zones in the transaction that saves the epoch, pending deletes and hidden ranges. Keeping the ranges lets the recorder find the last visible point even when the person later removes a stretch of standing still. |
| <a id="d103"></a>D103 | **Map style resources**<br>2026-12-29 | The Android team checks each style before caching it. Passing arbitrary source addresses to MapLibre could send map requests outside the chosen site. Only Satellite may use the exact Esri imagery template. Unsupported styles use the existing offline fallback. |
| <a id="d104"></a>D104 | **Damaged hidden zones**<br>2026-12-29 | The Android team treats an invalid centre, radius or computed circle as unknown. Keep new fixes private and hold the upload queue until the zone is repaired. Treating a damaged zone as empty could reveal a private place. Treating it as the entire world during cleanup could erase shared history. |
| <a id="d105"></a>D105 | **Native signup**<br>2026-12-29 | The maintainer kept signup in the app so people can create an account without switching to a web form. Android reads the current terms and performs the site's ALTCHA check locally on submission. The Android team chose the official Java v2 client with cancellation, a time limit and a fixed work budget. Version 2.0.1 supports Android 9. Later versions call `java.util.HexFormat`, which requires Android 14. Do not upgrade until the client works across supported Android versions. |
| <a id="d106"></a>D106 | **A username at signup**<br>2026-12-29 | The maintainer chose a suggestion from the full name, joined without separators. The Android team checks it once when the person leaves the name field, so typing sends no partial names. TurLink can suggest four extra digits if the name is taken. Waiting for this optional check would block people who already know what username they want. Keep their edits, including an empty field. |
| <a id="d107"></a>D107 | **A live audience for one recording**<br>2026-12-29 | The Android team kept the existing recorder proof, lease and Stop for links as well as friends. A single explicit audience prevents a former link silently remaining open when switching to friends. Online friends are fixed at confirmation so nobody gains access later. Share the trail and position together, without identity or previews. Keeping link codes and passwords in memory means a restarted app must stop and recreate the link to send it again. Saving them in the trip would expose them in backups or exports. |
| <a id="d108"></a>D108 | **An ended login keeps the walk and the route**<br>2026-12-29 | The Android team follows the iPhone app: only another account or Log out ends a recording or a followed route. Log out ends them itself, before the token goes, so the end of the walk is sent with it. Telling a refused token from a log out where the owner changes was rejected, because the screen may be closed when it happens. After a restart with nobody signed in, the running walk or followed route of the account whose login ended is taken up again. The phone keeps that account's number until somebody logs in or out. Taking up any account's walk was rejected, because a guest could then find one that somebody who logged out had left. A Discard or Stop that waits for the upload belongs to the walk it was pressed for. Continue and Save take a Discard back, because losing a walk is worse than keeping one. |
