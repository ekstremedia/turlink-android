# Sharing, links and 3D

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Sharing a walk live

- **What a person sees and can do** — Sign in, enable uploads while recording and tap **Share live** on the map. While following a route, use the recording sheet. Pick individual friends, all friends, friends online now, or a link with an optional password. For a link, choose what it shows: walked trail, last position, walk figures, graphs, display name, username, a map in link previews and the planned route. Nothing is chosen at first. **Select all** and **Select none** set them together. While sharing, change an open link under the same address, open it in the browser, and see how many are watching. The map says **Sharing live** once confirmed. **Stop sharing** ends access while recording continues.
- **Rules it obeys** — R19–R21, R28, R38. Nothing is shared until confirmation. Explain that the trail from the start and latest position can show both ends, outside hidden zones. Changing a zone ends sharing for that walk. Renew within the 60-second lease even in a pause. Stop after eight hours, or on sign-out. A link waits 30 minutes for a phone that lost contact, tells those who follow and goes on under the same address. Then sharing ends and the recording goes on. Friends lose the walk within the minute. Keep the warning visible when a Stop needs a connection.
- **Decisions behind it** — [D72](../decisions/weather.md#d72) and [D107](../decisions/guidance.md#d107), and [D110](../decisions/guidance.md#d110) for what a link shows.
- **Shared across platforms** — The server takes a snapshot of accepted friends who checked for live walks within 30 seconds of confirmation. Later arrivals get no access. Closing the map leaves existing grants alone. If nobody qualifies, the old audience stays. Recheck the server before each renewal. Replace friend selections directly, but stop before switching between friends and a link, and before changing a link with a password. A link needs the trail, the position, the figures or the graphs. The picture needs the trail and no password.
- **Android's own mechanism** — A confirmed link shows only what was chosen. The planned route is offered for the person's own trip or a marked route, without the stretches a hidden zone reaches, and a new route needs a new choice. If the answer to a change is lost, hold the points and ask the server what stands. Share the link on request or copy it as sensitive text. Send a password separately. The access mode and the choices survive process death, never the code or the route. Saving an open link brings its code back. One with a password must be stopped and made again. A live walk can start before GPS. Its first visible upload establishes its start. Ordinary empty walks stay local. The recording service holds a partial wake lock only while necessary. A long upload of older walks stands back for a renewal and for Stop.
- **Where the code is** — `sync/LiveSharing.kt`, `sync/LiveLinkParts.kt`, `sync/SyncBeat.kt`, `sync/HttpTripApi.kt`, `ui/social/LiveSharingViews.kt`, `ui/social/LiveLinkViews.kt`, `recording/service/SharingAwake.kt`.
- **How it was checked** — `LiveSharingTest`, `PlannedRouteTest`, `LongUploadTest`, `HttpTripApiTest`, `WalkStoreContractTest`, `LiveSharingViewsTest`, `LinkActionsTest` and `.maestro/live-sharing.yaml`. Check screen-off lease renewal and battery use on hardware.

<details>
<summary>IDs and keys · API routes · behavior</summary>

When the login ends elsewhere, the walk goes on and nothing renews its sharing. Say that it is being stopped until the
lease has run out by its margin, and then that it ended, in the app and with `map.notify.share_ended.*`. The Stop is
sent at the account's next sign-in.

**Controls** — `map-live-share`, `map-live-stop`, `live-audience`, `live-way`, `live-way-link`, `live-way-friends`,
`live-all`, `live-online`, `live-friend-{id}`, `live-confirm`, `live-stop`, `map-live-note`, `map-live-note-close`,
`map-live-earlier`, `map-fullscreen-live`, `live-public`, `live-public-protected`, `live-public-password`,
`live-public-confirm`, `live-public-copy`, `live-public-share`, `live-public-open`, `live-public-notice`, `live-public-all`,
`live-public-none`, `live-public-path`, `live-public-position`, `live-public-stats`, `live-public-graphs`,
`live-public-name`, `live-public-username`, `live-public-card`, `live-public-route`, `live-public-preview`,
`live-public-shown`, `live-public-now`, `live-public-settings`, `live-public-save`, `live-public-viewers`

**Text** — `map.live.*`, `map.trips.rename_shared`, `friends.live_*`, `friends.public_*`, `friends.changed`,
`map.notify.share_ended.*`, `share.sheet.*`

**API** — `GET /api/trips/{uuid}/live`, `PUT /api/trips/{uuid}/live` (selected, all or online),
`PUT /api/trips/{uuid}/live/public` or `PUT /api/trips/{uuid}/live/public/protected` (the chosen mask,
`wait_for_contact` and `public_route`),
`POST /api/trips/{uuid}/live/lease`, `DELETE /api/trips/{uuid}/live`.
A separate protected route prevents an older server ignoring a password. Never fall back to an open link.
A 22-character base64url code goes only in the fragment of the site's `/w` page. The picture's address, `/w/{preview}`, opens the picture alone.

</details>

## Sharing a finished trip

- **What a person sees and can do** — Choose a link or friends, set expiry and trimming, allow GPX or revoke access. Guests can open a link. Dead links show one message and a contour heart. A trip that is too short to show between its hidden ends says so, and offers neither the walk, 3D nor GPX.
- **Rules it obeys** — R9, R22, R26, R28, R29, R44. Hide 200 m at both ends by default. Check the origin and 22 alphanumeric characters. Never persist or log the code. After an answer that was lost, a `5xx` or one that cannot be read, read the shares again before the buttons are free and say that the change could not be confirmed. If that read is lost too, offer only to read again: a second press could make a second link.
- **Decisions behind it** — [D2](../decisions/foundations.md#d2) · [D12](../decisions/foundations.md#d12) · [D36](../decisions/maps.md#d36) · [D47](../decisions/controls.md#d47) · [D98](../decisions/guidance.md#d98)
- **Shared across platforms** — Before creating a link, explain that anyone with it can see the owner's name and trip and forward it. Copy only on request. Clear after 60 s. Read shared trips without credentials. Discard the code on leaving.
- **Android's own mechanism** — Verified App Links accept only the site’s localized paths. Mark clipboard content sensitive. A press runs in `SocialViewModel`'s scope and outlives a turned phone. A sheet that was turned while it loaded loads again.
- **Where the code is** — `Screen.Share` `Screen.SharedLink` `social/SharesModel.kt` `links/LinkIntake.kt` `ui/social/`
- **How it was checked** — `SettingsAndShareTest` `SharesModelTest` `TurnedPhoneTest` `AppLinksTest` `SharedTripUnavailableTest`. Verify signed links and clipboard expiry.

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

- **What a person sees and can do** — Share the visible center, zoom, bearing, layers and selected public route. Confirm before following a walk from a link. The button in the mail about a published route opens that route.
- **Rules it obeys** — R20, R40, R46. Exclude private trips, share codes, tilt and the user’s location as a distinct field. Cancel pending actions on dismissal.
- **Decisions behind it** — [D36](../decisions/maps.md#d36) · [D69](../decisions/weather.md#d69) · [D71](../decisions/weather.md#d71) · [D74](../decisions/weather.md#d74)
- **Shared across platforms** — Opening a link temporarily overrides the view. Drawing and the GPX tool open the website. `/kart?r={uuid}` (or `/map?r={uuid}`, the address before the move) names one route without a view: open its preview and frame it, and let a view, a walk or `find` in the fragment go first. During a recording, say that nothing is searched and leave the map alone.
- **Android's own mechanism** — An intent filter accepts map paths. Use the system share sheet and external browser. If the share sheet is unavailable, mark the clipboard copy sensitive and try to clear it after a minute if unchanged.
- **Where the code is** — `links/ViewLink.kt` `ui/map/MapLink.kt` `links/Browser.kt`
- **How it was checked** — `ViewLinkTest` `AppLinksTest` `MapLinkModelTest` `MapLinkTest` `LinkActionsTest` `BrowserLinkTest`. Check verified links on a signed phone.

<details>
<summary>IDs and keys</summary>

**Controls** — `map-view-share`, `map-menu-gpx`, `map-draw`, `map-note-share-copied`, `map-note-share-failed`,
`map-link-walk`, `map-link-walk-name`, `map-link-walk-follow`, `map-link-walk-not-now`, `map-note-link-route`

**Text** — `map.tools.share`, `map.tools.share_copied`, `map.tools.share_failed`, `nav.gpx`,
`map.link.walk.{title,unnamed,body,replaces,location,follow,not_now}`, `routes.state.recording`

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
