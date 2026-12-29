# Forecasts and platform support

[All decisions](../decisions.md) · [Mobile features](../mobile-features.md)

## Weather, sharing and recovery

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d68"></a>D68 | **Local forecast**<br>2026-12-25 | Use the map centre and bundled symbols for a compact forecast. D97 distinguishes TurLink requests from external weather links. |
| <a id="d69"></a>D69 | **Map links**<br>2026-12-25 | Share the view as a site URL and validate incoming fragments. Leave unsupported site tools in the browser. |
| <a id="d70"></a>D70 | **Live friends**<br>2026-12-25 | Refresh shared positions only while the map or Friends screen is visible. Avoid idle background polling. Since 2026-12-29 every client tries a lost answer again after 1 s and 2 s. The Android team keeps what is shown during those two tries, because clearing at once emptied the map and closed the card at each weak moment. The lease still ends it: when the tries are slow to fail, somebody who has stopped sharing can stay for up to 30 s after the last good answer was asked for. |
| <a id="d71"></a>D71 | **Explicit follow**<br>2026-12-25 | Ask before following a walk from a link. Opening a URL must never start location tracking by itself. |
| <a id="d72"></a>D72 | **Live sharing**<br>2026-12-25 | Start sharing only with explicit consent for each walk. Hold a wake lock while sharing or while a stop request awaits confirmation. |
| <a id="d73"></a>D73 | **Recent activity**<br>2026-12-25 | Fetch activity only on the Friends screen so background work follows actual demand. |
| <a id="d74"></a>D74 | **Failed saves**<br>2026-12-25 | Read back the account after a lost save response. Dismissing permission help cancels the pending action to prevent a surprise restart. |
| <a id="d75"></a>D75 | **Device erasure**<br>2026-12-25 | Block storage initialization during erasure so workers cannot recreate cleared data. Scope unfinished-walk restrictions to the active owner. |

## Platforms and forecasts

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d76"></a>D76 | **Feature parity**<br>2026-12-25 | Maintain one platform table in the server project's documentation. Independent copies drift as clients ship changes. |
| <a id="d77"></a>D77 | **Release records**<br>2026-12-25 | Platform labels indicate outstanding work. Record successful production tester uploads as GitHub releases to distinguish shipped builds from merged code. |
| <a id="d78"></a>D78 | **Platform scope**<br>2026-12-25 | Distinguish intentionally platform-specific features from unfinished work. Confirm scope before duplicating a feature on another client. |
| <a id="d79"></a>D79 | **Rain outlook**<br>2026-12-26 | Show the next two hours of precipitation in the forecast. Keep it on demand to avoid waking the device for notifications. |
| <a id="d80"></a>D80 | **Danger warnings**<br>2026-12-26 | Use shared fixtures for point and route intersections so warning levels agree across clients. Keep the source forecast accessible. |
| <a id="d81"></a>D81 | **Warning overlays**<br>2026-12-26 | Separate avalanche, flood and landslide layers. Draw them below paths and labels so walkers can still read the map. |
| <a id="d82"></a>D82 | **Offline warnings**<br>2026-12-26 | Refresh and keep relevant warnings during recording and following. A cached forecast must retain its age when coverage drops. |
| <a id="d83"></a>D83 | **Forecast motion**<br>2026-12-26 | Expand from the weather chip to preserve context. Respect the system's reduced motion preference. |
| <a id="d84"></a>D84 | **Panel dismissal**<br>2026-12-26 | An outside tap dismisses the panel and performs the intended map action. Requiring a second tap made controls feel unresponsive. |
| <a id="d85"></a>D85 | **Precipitation radar**<br>2026-12-26 | Animate recent frames on demand and let the walker scrub time. D97 covers pausing, hiding and restoring the controls. |
