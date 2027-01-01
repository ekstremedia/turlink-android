# Map, language and appearance

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## First start and language

- **What a person sees and can do** — The map opens without sign-in. Refusing location leaves it usable. Allow resumes only the action requested.
- **Rules it obeys** — R9, R17, R25. Ask once on first launch. Require a precise fix for recording.
- **Decisions behind it** — [D11](../decisions/foundations.md#d11) · [D13](../decisions/foundations.md#d13) · [D14](../decisions/foundations.md#d14) · [D27](../decisions/maps.md#d27) · [D28](../decisions/maps.md#d28) · [D46](../decisions/controls.md#d46)
- **Shared across platforms** — Use the first supported device language (nb, nn, en, es), then Bokmål. Keep an explicit choice across restarts and local erasure.
- **Android's own mechanism** — AppCompat manages per-app locales. Android handles the permission prompt.
- **Where the code is** — `Screen.Map` `i18n/AppLocale.kt` `map/LocationAccess.kt`
- **How it was checked** — `AppLocaleTest` `LocationAccessTest` `.maestro/first-start-location.yaml`. Check older phones.

<details>
<summary>IDs and keys · behavior</summary>

Display language names in their own language. Keep the tags `nb`, `nn`, `en` and `es`.

**Controls** — `map-screen`, `map-permission-note`, `map-permission-allow`, `map-permission-settings`,
`map-permission-close`, `map-setting-language`, `map-setting-language-{tag}`

</details>

## Appearance

- **What a person sees and can do** — Choose System, Light or Dark. System is the default.
- **Rules it obeys** — R25. Use the shared design tokens and one primary action per panel.
- **Decisions behind it** — [D62](../decisions/controls.md#d62) · [D95](../decisions/guidance.md#d95)
- **Shared across platforms** — DM Sans for text and numbers, Manrope for headings and the name. Use the same icons and mark in both themes.
- **Android's own mechanism** — Fonts and vector drawables ship in the app, including a monochrome launcher layer.
- **Where the code is** — `ui/theme/` `res/font/`
- **How it was checked** — `LookTest` `LargeTextTest` `OneLookTest`. Check themed launchers on hardware.

<details>
<summary>Design references</summary>

**Tokens and icons** — `resources/icons.json`, `BrandMark`, `resources/css/tokens.css`, `menu`, `locate`,
`locate-fixed`, `plus`, `minus`, `scan`, `maximize-2`, `minimize-2`, `layers`, `mountain-snow`, `globe`, `flame`,
`search`, `pencil`, `info`, `route`, `eye`, `eye-off`, `ellipsis`, `pause`, `users`, `user-round`, `log-in`,
`user-plus`, `sliders-horizontal`, `log-out`, `#c4271c`

</details>

## Map controls and layers

- **What a person sees and can do** — Walking routes appear after the base map loads. In Layers, Routes shows the activity and switches those lines on or off. Tap Layers to open or close options. Choose Outdoor or Satellite there. Locate follows, then rotates with the phone. Drag to release.
- **Rules it obeys** — R7, R8, R9, R10, R20, R25a, R34, R35, R38, R39, R40, R41, R42, R43. Keep the chosen zoom. Show credits even in full screen. Fetch Esri imagery only on Satellite and never cache it.
- **Decisions behind it** — [D12](../decisions/foundations.md#d12) · [D24](../decisions/maps.md#d24) · [D27](../decisions/maps.md#d27) · [D33](../decisions/maps.md#d33) · [D44](../decisions/controls.md#d44) · [D48](../decisions/controls.md#d48) · [D49](../decisions/controls.md#d49) · [D50](../decisions/controls.md#d50) · [D51](../decisions/controls.md#d51) · [D63](../decisions/controls.md#d63) · [D65](../decisions/controls.md#d65) · [D71](../decisions/weather.md#d71) · [D84](../decisions/weather.md#d84) · [D87](../decisions/guidance.md#d87) · [D88](../decisions/guidance.md#d88) · [D92](../decisions/guidance.md#d92) · [D99](../decisions/guidance.md#d99) · [D103](../decisions/guidance.md#d103)
- **Shared across platforms** — Outdoor by default, contours off. Keep controls 12 dp from the edges and move zoom into Layers on short screens. Tap the compass to reset tilt and bearing.
- **Android's own mechanism** — [D115](../decisions/guidance.md#d115) starts route tiles separately from search. Only a user press changes `settings.map.routes`, distinct from base map `paths`. The switch defaults on. Tiled lines disappear while recording, paused or following. Check style resources before passing them to MapLibre. Unsupported styles leave the local map and recording available. On-device contour tracing uses terrain tiles. Keep Esri attribution visible after OK. MapLibre gives up a tile at its first failed answer, so `PatientCalls` asks again when `MapRetry` says. It holds back the four newest failures of each archive and of the photographs, because each takes one of the 20 requests MapLibre allows itself. For the others, and for the finder's routes, `askAgain` has MapLibre look one zoom out for two frames, which asks for the failed tiles alone and leaves the map drawn. When lost letters have come it looks out until the tiles there are loaded, so that the tiles without names are made anew. It waits until the map is in front, and a round is done again when the map drew nothing or the tiles were too slow for the names, but the names are looked for three times at the most, because each look draws the map coarser for a moment and fetches the photographs in view again. There is one `PatientCalls` for the app, because the 20 requests are the process's and MapLibre cancels none of a map that was thrown away. Symbols are left to MapLibre.
- **Where the code is** — `Screen.Map` `ui/map/MapScreen.kt` `ui/map/MapCanvas.kt` `map/`
- **How it was checked** — `MapStylesTest` `StyleAddressTest` `PatientCallsTest` `MapClientTest` `LayerStyleTest` `MapTurnTest`. Check compass, gestures and TalkBack on a phone.

<details>
<summary>IDs and keys · behavior</summary>

Read the location permission again whenever the app comes back in front. If it was given in the phone's settings, close
the permission note and show the position. Start nothing by itself, except “Walk the same trip” that was already waiting.

Use a 744 dp breakpoint for the side panel. Below 510 dp of height, omit the finish graph so Save stays visible.
Start rotation at 3° or 10° during a pinch. Snap within 7° of north, flatten below 5° and cap tilt at 60°. Save
signed-in layer choices with the account and guest choices on the device. Keep the full-screen recording indicator
red when active, amber when paused and hollow while waiting.

**Controls** — `map-screen`, `map-canvas`, `map-header`, `map-brand`, `map-locate`, `map-accuracy`, `map-friends`,
`map-friends-badge`, `map-menu`, `map-menu-dialog`, `map-menu-login`, `map-menu-profile`, `map-menu-settings`,
`map-menu-about`, `map-menu-logout`, `map-language-{tag}`, `map-theme`, `map-dock`, `map-find`, `map-find-badge`,
`map-record`, `map-draw`, `map-controller`, `map-numbers`, `map-status`, `map-time`, `map-distance`, `map-ascent`,
`map-pause`, `map-finish`, `map-tools`, `map-layers`, `map-zoom-in`, `map-zoom-out`, `map-view-share`, `map-fit`,
`map-fullscreen`, `map-mine-open`, `map-layers-zoom-in`, `map-layers-zoom-out`, `map-compass`, `map-fullscreen-dot`,
`map-layers-menu`, `map-routes`, `map-layer-outdoor`, `map-layer-satellite`, `map-scale`, `map-credits-box`, `map-credits-ok`,
`map-credits-button`, `map-credits-esri`, `map-tiles-retry`, `map-note-not-ready`, `map-layer-paths`,
`map-layer-contours`, `map-layer-huts`, `map-layer-peaks`

**Text** — `map.status.waiting`, `map.status.recording`, `map.status.paused`, `map.credits.label`, `map.credits.ok`,
`map.credits.outdoor`, `map.credits.satellite`, `map.credits.esri`, `map.layers.open`, `map.layers.outdoor`,
`map.layers.satellite`, `map.tools.north`, `map.locate.facing`, `map.layers.{details,paths,contours,huts,peaks}`

**References** — `#c4271c`, `#ffc162`, `settings.map`

</details>

## Motion within a screen

- **What a person sees and can do** — Rows close the gap when removed. Feedback and replacement panels fade in place.
- **Rules it obeys** — R43. Outgoing items immediately lose focus and input. Remove account data immediately on logout.
- **Decisions behind it** — [D95](../decisions/guidance.md#d95)
- **Shared across platforms** — Allow 180 ms for small updates and 250 ms for panels. Respect reduced motion.
- **Android's own mechanism** — Compose keeps outgoing content while MapLibre animates layer opacity.
- **Where the code is** — `ui/theme/ComeAndGo.kt` `ui/map/EasedLayers.kt`
- **How it was checked** — `ComeAndGoTest` `EasedLayersTest`. Check TalkBack during transitions.

## Screens over the map

- **What a person sees and can do** — A page slides in from the right. Back reveals the previous page at the same map position.
- **Rules it obeys** — R23, R43. Covered maps stop rendering and taking input. Clear account state on logout. Keep device zones.
- **Decisions behind it** — [D26](../decisions/maps.md#d26) · [D36](../decisions/maps.md#d36) · [D44](../decisions/controls.md#d44) · [D51](../decisions/controls.md#d51)
- **Shared across platforms** — Use 320 ms for a slide, 250 ms for a fade and no transition with reduced motion.
- **Android's own mechanism** — Pause the underlying MapView. Release it for the 3D viewer.
- **Where the code is** — `ui/Stage.kt` `ui/InFront.kt` `ui/map/PermissionFlow.kt`
- **How it was checked** — `StageTest` `AccountSlidesTest` `SettingsSlidesTest`. Check GPU memory on hardware. A repeat erase from the same page can miss the map refresh.
