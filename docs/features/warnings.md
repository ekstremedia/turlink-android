# Weather, warnings and radar

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Weather and rain

- **What a person sees and can do** — Tap the weather chip for the next two hours of rain and a seven-day forecast. Tap outside to close.
- **Rules it obeys** — R23, R38, R43, R46, R54. Map forecasts may overlap saved zones. Unreadable or damaged zones suppress requests, including requests waiting to leave. Withhold Yr coordinates and route-start forecasts unless the whole cell clears every zone.
- **Decisions behind it** — [D68](../decisions/weather.md#d68) · [D79](../decisions/weather.md#d79) · [D83](../decisions/weather.md#d83) · [D84](../decisions/weather.md#d84) · [D97](../decisions/guidance.md#d97)
- **Shared across platforms** — Use an anonymous two-decimal cell. Mark older forecasts with their update time. Drop them after six hours. Credit MET Norway.
- **Android's own mechanism** — The device remembers cell identifiers and zone changes outside backups.
- **Where the code is** — `weather/` `ui/map/WeatherChip.kt` `ui/map/WeatherPanel.kt`
- **How it was checked** — `RainCasesTest` `WeatherLoadTest` `WeatherClientTest`. Check motion, battery and TalkBack.

<details>
<summary>IDs and keys · API routes · behavior</summary>

Wait 400 ms after map movement. Refresh the forecast after five minutes. Update the rain countdown every minute.
Recheck the zone boundary when opening Yr.

**Controls** — `map-weather`, `map-weather-box`, `map-weather-close`, `map-weather-place`, `map-weather-sun`,
`map-weather-nowcast`, `map-weather-nowcast-words`, `map-weather-days`, `map-weather-title`, `map-weather-reading`,
`map-weather-hours`, `map-weather-rain`, `map-weather-wind`, `map-weather-none`, `map-weather-old`,
`map-weather-updated`, `map-weather-yr`, `route-preview-wait`

**Text** — `weather.*`, `routes.follow.wait*`

**References** — `weather-rain-cases.json`

**API** — `GET /api/weather`, `GET /api/weather/rain`

</details>

## Danger warnings

- **What a person sees and can do** — From zoom 8, open local warnings from the chip, map or route. Switch between today and the next two days.
- **Rules it obeys** — R23, R25a, R52. Download area data without sending a location. Keep a copy during a walk. Distinguish stale, missing and unavailable results from no warnings.
- **Decisions behind it** — [D80](../decisions/weather.md#d80) · [D81](../decisions/weather.md#d81) · [D82](../decisions/weather.md#d82)
- **Shared across platforms** — Show the highest level first. Count avalanches from level 3 on the chip. Require complete current coverage before declaring a route clear.
- **Android's own mechanism** — MapLibre draws the regions. TalkBack uses each source’s language.
- **Where the code is** — `warnings/` `ui/warnings/` `ui/map/RouteWarnings.kt`
- **How it was checked** — `WarningsCasesTest` `MapWarningsTest` `WarningDialogTest`. Check TalkBack on a phone.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `route-warned`, `route-warned-toggle`, `route-warning`, `route-warnings`, `route-warnings-toggle`,
`route-warnings-state`, `map-weather`, `map-weather-warnings`, `map-weather-warning`, `map-weather-warning-foot`,
`map-warning`, `map-warning-sheet-day-{0,1,2}`, `map-warning-all`, `map-warning-region-{number}`,
`map-warning-area-{number}`, `map-warning-weather-{id}`, `map-warning-here-{source}-{number}`, `map-warning-level`,
`map-warning-text`, `map-warning-varsom`, `map-warning-met`, `map-warning-{weather,flood,landslide,avalanche}`,
`map-warning-unavailable`, `map-warning-unknown`, `map-warning-no-text`, `map-warning-gone`, `map-warning-lapsed`,
`map-warning-mapless`, `map-warning-changed`, `map-warning-old`, `map-warning-emergency`,
`map-layer-{avalanche,flood,landslide}`, `map-warning-day-{0,1,2}`, `map-warning-list`, `map-warnings-note`,
`map-warnings-read`, `map-warnings-none`, `map-warnings-fetching`, `map-credits-warnings`

**Text** — `warnings.*`, `warnings.route.*`, `map.warnings.*`

**References** — `map.avalanche`, `map.flood`, `map.landslide`

**API** — `GET /api/warnings`, `GET /api/warnings/shapes/{hash}`, `GET /api/warnings/texts/{source}/{lang}`

</details>

## Precipitation radar

- **What a person sees and can do** — Replay the last hour, pause or scrub. Hide stops playback and polling. The cloud restores the newest frame paused. Power removes the shortcut.
- **Rules it obeys** — R35, R42, R43, R46, R54. Keep the open or hidden choice on this device. Requests include no location or token. Apply the weather privacy check to Yr links.
- **Decisions behind it** — [D84](../decisions/weather.md#d84) · [D85](../decisions/weather.md#d85) · [D97](../decisions/guidance.md#d97)
- **Shared across platforms** — Use 300 ms frames, 500 ms with reduced motion and 1 s on the latest frame. Mark data stale after 20 minutes and drop after 40.
- **Android's own mechanism** — Decode and blend palette frames off the main thread.
- **Where the code is** — `radar/` `ui/map/MapRadar.kt` `ui/map/RadarStrip.kt`
- **How it was checked** — `RadarCasesTest` `RadarPictureTest` `RadarPlayerTest`. Measure battery and check TalkBack.

<details>
<summary>IDs and keys · API routes · behavior</summary>

When hidden, restore the cloud after relaunch. Power, server disablement and local erasure clear this choice.

**Controls** — `map-layer-radar`, `map-weather-radar`, `map-radar`, `map-radar-notes`, `map-radar-key`,
`map-radar-play`, `map-radar-at`, `map-radar-time`, `map-radar-zoom`, `map-radar-off`, `map-radar-yr`,
`map-radar-toggle`, `map-radar-hide`, `map-credits-radar`, `map-note-radar-unavailable`

**Text** — `map.radar.*`, `radar.*`, `weather.box.radar*`

**References** — `radar-cases.json`

**API** — `GET /api/radar`, `GET /api/radar/{time}.png`

</details>
