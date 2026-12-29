# Sharing, links and 3D

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Sharing a walk live

- **What a person sees and can do** — Choose friends for this recording, replace the audience or stop sharing independently. Show uncertain and pending states until confirmed.
- **Rules it obeys** — R38. Renew every 20 s within a 60 s lease. Stop after eight hours or a zone change. Never resume automatically.
- **Decisions behind it** — [D72](../decisions/weather.md#d72)
- **Shared across platforms** — Start with no selection. Explain that hidden zones apply but both ends can be visible. Retry Stop without sending location.
- **Android's own mechanism** — The recording service holds a partial wake lock only while necessary for sharing.
- **Where the code is** — `sync/LiveSharing.kt` `recording/service/SharingAwake.kt`
- **How it was checked** — `LiveSharingTest` `SharingAwakeTest` `RecordingNotificationsTest`. Measure battery and test server expiry.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `map-live-share`, `map-live-stop`, `live-audience`, `live-all`, `live-friend-{id}`, `live-confirm`,
`live-stop`, `map-live-note`, `map-live-note-close`, `map-live-earlier`, `map-fullscreen-live`

**Text** — `map.live.stopping_earlier`, `map.trips.rename_shared`, `map.live.share`, `map.live.sharing`,
`map.live.unverified`, `map.live.stop`, `map.live.stopping`, `friends.live_consent`, `friends.live_hide_ends`,
`friends.live_until`, `friends.live_pending`, `friends.live_unavailable`, `friends.live_all`,
`friends.live_replace`, `friends.live_confirm`, `friends.changed`, `friends.live_never`, `friends.live_zones`,
`friends.live_upload`, `map.live.close`, `map.live.ended_*`, `map.notify.share_ended.*`

**API** — `GET /api/trips/{uuid}/live`, `PUT /api/trips/{uuid}/live`, `POST /api/trips/{uuid}/live/lease`,
`DELETE /api/trips/{uuid}/live`

</details>

## Sharing a finished trip

- **What a person sees and can do** — Choose a link or friends, set expiry and trimming, allow GPX or revoke access. Guests can open a link. Dead links show one message and a contour heart.
- **Rules it obeys** — R9, R22, R26, R28, R29, R44. Hide 200 m at both ends by default. Check the origin and 22 alphanumeric characters. Never persist or log the code.
- **Decisions behind it** — [D2](../decisions/foundations.md#d2) · [D12](../decisions/foundations.md#d12) · [D36](../decisions/maps.md#d36) · [D47](../decisions/controls.md#d47) · [D98](../decisions/guidance.md#d98)
- **Shared across platforms** — Before creating a link, explain that anyone with it can see the owner's name and trip and forward it. Copy only on request. Clear after 60 s. Read shared trips without credentials. Discard the code on leaving.
- **Android's own mechanism** — Verified App Links accept only the site’s localized paths. Mark clipboard content sensitive.
- **Where the code is** — `Screen.Share` `Screen.SharedLink` `social/SharesModel.kt` `links/LinkIntake.kt` `ui/social/`
- **How it was checked** — `SettingsAndShareTest` `SharesModelTest` `AppLinksTest` `SharedTripUnavailableTest`. Verify signed links and clipboard expiry.

<details>
<summary>IDs and keys · API routes · behavior</summary>

A link code contains exactly 22 characters from `A-Za-z0-9`. Support the default path and the `/nn`, `/en` and `/es`
prefixes.

**Controls** — `share-sheet`, `share-title`, `share-back`, `share-loading`, `share-load-failed`, `share-retry`,
`share-way`, `share-way-link`, `share-way-friends`, `share-link-intro`, `share-friends-intro`, `share-expiry`,
`share-hide`, `share-friends-hide`, `share-edit-hide-{id}`, `share-expiry-{days|never}`, `share-hide-{metres}`,
`share-gpx`, `share-make`, `share-notice`, `share-error`, `share-made`, `share-url`, `share-copy`,
`share-copy-status`, `share-copy-note`, `share-send`, `share-send-{id}`, `share-row-{id}`, `share-none`,
`share-links-title`, `share-links`, `share-withdraw-{id}`, `share-friends`, `share-friends-*`, `share-friend-*`,
`share-change-{id}`, `share-edit-*`, `map-trip-share-{uuid}`, `shared-page`, `shared-owner`, `shared-hidden-note`,
`shared-too-short`, `shared-unavailable`, `shared-walk-same`, `shared-gpx`, `shared-loading`, `shared-failed`,
`shared-retry`, `shared-back`, `shared-title`, `shared-distance`, `shared-ascent`, `shared-time`, `shared-route`,
`shared-profile`, `shared-simplified`, `shared-flyover`

**Text** — `share.sheet.*`, `share.page.*`, `api.error.friend_unavailable`, `api.error.share_no_gpx`

**API** — `GET /api/trips/{uuid}/shares`, `POST /api/trips/{uuid}/shares`, `PATCH /api/trips/{uuid}/shares/{id}`,
`DELETE /api/trips/{uuid}/shares/{id}`, `GET /api/shared/{code}`, `GET /api/shared/{code}/gpx`,
`GET /api/trips/shared`, `POST /api/trips/shared/seen`

</details>

## Map links and Share this view

- **What a person sees and can do** — Share the visible center, zoom, bearing, layers and selected public route. Confirm before following a walk from a link.
- **Rules it obeys** — R20, R40, R46. Exclude private trips, share codes, tilt and the user’s location as a distinct field. Cancel pending actions on dismissal.
- **Decisions behind it** — [D36](../decisions/maps.md#d36) · [D69](../decisions/weather.md#d69) · [D71](../decisions/weather.md#d71) · [D74](../decisions/weather.md#d74)
- **Shared across platforms** — Opening a link temporarily overrides the view. Drawing and the GPX tool open the website.
- **Android's own mechanism** — An intent filter accepts map paths. Use the system share sheet and external browser. If the share sheet is unavailable, mark the clipboard copy sensitive and try to clear it after a minute if unchanged.
- **Where the code is** — `links/ViewLink.kt` `ui/map/MapLink.kt` `links/Browser.kt`
- **How it was checked** — `ViewLinkTest` `MapLinkTest` `LinkActionsTest` `BrowserLinkTest`. Check verified links on a signed phone.

<details>
<summary>IDs and keys</summary>

**Controls** — `map-view-share`, `map-menu-gpx`, `map-draw`, `map-note-share-copied`, `map-note-share-failed`,
`map-link-walk`, `map-link-walk-name`, `map-link-walk-follow`, `map-link-walk-not-now`

**Text** — `map.tools.share`, `map.tools.share_copied`, `map.tools.share_failed`, `nav.gpx`,
`map.link.walk.{title,unnamed,body,replaces,location,follow,not_now}`

</details>

## 3D flyover

- **What a person sees and can do** — Open a trip in 3D, retry if loading fails and close to return.
- **Rules it obeys** — R28, R32. A private trip uses a ten-minute view code. Only the site’s own page may load.
- **Decisions behind it** — [D36](../decisions/maps.md#d36)
- **Shared across platforms** — Keep session headers, cookies, device sensors and location out of the viewer.
- **Android's own mechanism** — Restrict the WebView origin. Disable mixed content, file and content access, cookies and JavaScript bridges.
- **Where the code is** — `Screen.Flyover` `flyover/FlyoverPolicy.kt` `ui/social/FlyoverScreen.kt`
- **How it was checked** — `FlyoverPolicyTest` `FlyoverClientTest` `ViewCodeKeeperTest`. Check GPU rendering on device.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `flyover-screen`, `flyover-web`, `flyover-close`, `flyover-loading`, `flyover-failed`,
`flyover-retry`, `shared-flyover`, `map-trip-page-{uuid}`

**Text** — `flyover.loading`, `flyover.failed`, `share.page.flyover`, `map.trips.open_page`

**References** — `/t/{code}`

**API** — `POST /api/trips/{uuid}/view`

</details>
