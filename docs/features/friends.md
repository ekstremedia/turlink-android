# Friends and activity

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Friends

- **What a person sees and can do** — Search by exact username. Review incoming and outgoing requests, remove friends, block or unblock.
- **Rules it obeys** — R7, R10, R26, R29. Use the same refusal for an unknown, blocked or own username. Remove cached shared data when a friendship ends, or as soon as a full storage allows it ([D109](../decisions/guidance.md#d109)). After an Accept without a clear answer, or a `404` to it, read the list again before the next press and say that the change could not be confirmed. The server answers a second Accept with the friendship.
- **Decisions behind it** — [D14](../decisions/foundations.md#d14) · [D15](../decisions/foundations.md#d15) · [D31](../decisions/maps.md#d31) · [D36](../decisions/maps.md#d36) · [D37](../decisions/maps.md#d37)
- **Shared across platforms** — Explain that new friends can see existing all-friends shares. Cap badges at 9+. Include the name in each action label.
- **Android's own mechanism** — TalkBack moves focus to status after an action. A press runs in `SocialViewModel`'s scope, so its answer is not lost when the phone is turned.
- **Where the code is** — `Screen.Friends` `social/FriendsModel.kt` `ui/social/FriendsScreen.kt`
- **How it was checked** — `FriendsModelTest` `TurnedPhoneTest` `BadgesTest` `scripts/e2e-sharing.sh`. Check removal while offline.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `friends-page`, `friends-explain`, `friends-add-field`, `friends-add`, `friends-error`,
`friends-notice`, `friends-requests-in`, `friends-requests-out`, `friends-list`, `friends-blocked`, `friends-empty`,
`friend-accept-{id}`, `friend-decline-{id}`, `friend-cancel-{id}`, `friend-remove-{id}`, `friend-block-{id}`,
`friend-unblock-{id}`, `friend-confirm`, `friend-confirm-yes`, `friend-confirm-no`, `friends-title`, `friends-back`,
`friends-loading`, `friends-load-failed`, `friends-retry`, `map-friends`, `map-friends-badge`, `map-find-badge`

**Text** — `api.error.friend_unavailable`, `friends.explain`, `friends.uncertain`

**API** — `GET /api/friends`, `POST /api/friends`, `POST /api/friends/{id}/accept`, `DELETE /api/friends/{id}`,
`GET /api/blocks`, `POST /api/blocks`, `DELETE /api/blocks/{id}`, `GET /api/me`

</details>

## Recent activity

- **What a person sees and can do** — Friends lists recent requests, acceptances and shared trips newest first. Mark individual entries read.
- **Rules it obeys** — R7, R43. Fetch on Friends only while it is in the foreground. Skip unknown event types.
- **Decisions behind it** — [D73](../decisions/weather.md#d73)
- **Shared across platforms** — Limit the list to 200. Announce unread items together once.
- **Android's own mechanism** — A lifecycle observer gates requests. A polite live region groups announcements.
- **Where the code is** — `social/RecentActivity.kt` `ui/social/ActivitySection.kt`
- **How it was checked** — `RecentActivityTest` `ActivitySectionTest`. Check server integration and TalkBack.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `friends-activity`, `activity-announcement`, `activity-read-{id}`, `friends-activity-retry`,
`friends-activity-more`

**Text** — `friends.activity`, `friends.activity_request`, `friends.activity_accepted`, `friends.activity_share`,
`friends.activity_mark`, `friends.activity_read`, `friends.activity_more`, `friends.activity_failed`,
`friends.activity_new`, `friends.retry`

**API** — `GET /api/activity?before=`, `POST /api/activity/{id}/read`

</details>

## Live friends

- **What a person sees and can do** — Show or hide a friend on the map. Tap their marker for the trail, age of the fix or a missing-position message.
- **Rules it obeys** — R43, R46. Poll every 10 s only while the map or Friends is visible. Stop when access ends. After a lost answer or a `5xx` try again after 1 s and 2 s. Friends, the trail and the open card stay meanwhile, never past the lease, and go if those are lost too. Any other refusal clears at once.
- **Decisions behind it** — [D70](../decisions/weather.md#d70)
- **Shared across platforms** — Use a teal marker with a dashed border and “Last seen” from 45 s. Provide the same action in the list.
- **Android's own mechanism** — MapLibre draws the marker and line. `live-friend-marker` is a web ID.
- **Where the code is** — `social/LiveFriends.kt` `ui/map/FriendLayers.kt`
- **How it was checked** — `LiveFriendsTest` `LiveJsonTest` `FriendFadeTest`. Check a complete live session on hardware.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `live-walks`, `live-show`, `live-hide`, `live-retry`, `live-friend-marker`, `live-friend-card`

**Text** — `friends.live_walks`, `friends.live_show`, `friends.live_recenter`, `friends.live_hide`,
`friends.live_deferred`, `friends.live_missing`, `friends.live_failed`, `map.live.age`, `map.live.stale`

**References** — `--friend-line`

**API** — `GET /api/live`, `GET /api/live/{uuid}`, `GET /api/live/{uuid}/changes`

</details>
