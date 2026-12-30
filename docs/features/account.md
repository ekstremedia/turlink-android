# Accounts, sign-in and settings

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Account and sign-in

- **What a person sees and can do** — Register or sign in, manage profile, devices and passkeys, export before deleting or log out.
- **Rules it obeys** — R9, R10, R23, R24. On logout, allow up to 10 s for sync, then lock local trips to their owner. An account-deleted response erases that owner’s data. With the storage full it says that not everything was removed and tries again when there is room ([D109](../decisions/guidance.md#d109)).
- **Decisions behind it** — [D9](../decisions/foundations.md#d9) · [D10](../decisions/foundations.md#d10) · [D11](../decisions/foundations.md#d11) · [D12](../decisions/foundations.md#d12) · [D14](../decisions/foundations.md#d14) · [D15](../decisions/foundations.md#d15) · [D37](../decisions/maps.md#d37) · [D39](../decisions/maps.md#d39) · [D40](../decisions/maps.md#d40) · [D41](../decisions/maps.md#d41) · [D43](../decisions/maps.md#d43) · [D56](../decisions/controls.md#d56) · [D62](../decisions/controls.md#d62) · [D64](../decisions/controls.md#d64) · [D74](../decisions/weather.md#d74) · [D105](../decisions/guidance.md#d105) · [D106](../decisions/guidance.md#d106)
- **Shared across platforms** — Autofill only at sign-in. Confirm sensitive changes with a password. Show errors by their fields. Ignore replies for a previous session.
- **Android's own mechanism** — Credential Manager handles passkeys. Keystore protects the saved session and sensitive screens block capture.
- **Where the code is** — `Screen.Account` `account/` `ui/account/`
- **How it was checked** — `RegistrationTest` `RegistrationFormTest` `AccountViewModelTest` `SessionStoreTest` `AccountPageTest`. Verify passkeys and autofill on a signed device.

<details>
<summary>IDs and keys · API routes · behavior</summary>

Use the device name at sign-in. Allow 8 s to connect, 15 s to read and 25 s total. Adding a passkey
more than 10 minutes after sign-in requires password confirmation.

Above the signup fields, explain that TurLink checks the suggestion and others can find the account by username.
At signup, leaving `account-field-name` suggests a username if `account-field-username` is empty and untouched.
Use the whole name without separators. For example, “Åse Nord” suggests `aasenord`. Keep only lowercase ASCII
letters and digits, up to 24 characters. Leave results shorter than three characters blank.

When `GET /api/auth/terms` advertises `username_suggestions`, ask `POST /api/auth/username` once with just
the candidate and a fresh ALTCHA proof. TurLink can return the same name or add four random digits to its
first 20 characters if taken. Keep the local candidate on older servers or when the lookup fails.
Ignore late answers after edits, a deliberate clear, submission or leaving signup. Registration still
checks availability and gets its own proof.

On the profile, **Edit** changes the display name, username and email independently. Changing the email
requires the current password. No signup suggestion changes an existing account.

On opening registration, read `GET /api/auth/terms`. With a published version, show the dated agreement
and the site's terms and privacy pages in the selected language. The links do not grant consent.
Enable signup only after acceptance. A language or version change clears the choice.
Submit the accepted `terms_version` and `terms_locale` together, or omit both when no version is active.

When `altcha_required` is true, each press fetches a fresh `GET /api/auth/altcha` and performs a bounded
check on the phone before sending `altcha` with the registration. If the check fails, keep the form open
and let the person try again. A missing flag on an older site means no check. Failed reads block signup.
Do not save the password, proof or agreement. A refusal refreshes the site's requirements.

**Controls** — `account-terms`, `account-privacy`, `account-terms-accept`, `account-terms-retry`, `account-login`, `account-register`, `account-profile`, `account-edit`, `account-passkeys`,
`account-submit`, `account-login-passkey`, `account-register-open`, `account-login-open`, `account-edit-open`,
`account-passkeys-open`, `account-logout`, `account-delete`, `account-delete-page`, `account-delete-confirm`,
`account-export-before-delete`, `account-back`, `account-passkey-{id}`, `account-passkey-add`,
`account-passkey-rename-{id}`, `account-passkey-remove-{id}`, `account-sign-ins-open`, `account-sign-ins`,
`account-sign-in-{id}`, `account-sign-in-end-{id}`, `account-sign-ins-all`, `account-sign-ins-end-others`,
`account-forgot`, `account-passkey-password`, `profile-friends`, `account-password-change`, `account-passkey-offer`,
`account-passkey-offer-later`, `account-passkey-offer-add`, `{id}-error`, `account-field-*`

**Text** — `legal.accept`, `account.error.terms`, `account.error.altcha`, `account.*`, `nav.*`, `account.error.*`, `api.error.*`

**API** — `GET /api/auth/terms`, `GET /api/auth/altcha`, `POST /api/auth/username`, `POST /api/auth/login`, `POST /api/auth/register`, `POST /api/auth/passkey/options`,
`POST /api/auth/passkey`, `DELETE /api/auth/token`, `GET /api/me`, `PATCH /api/me`, `DELETE /api/me`,
`GET /api/passkeys`, `POST /api/passkeys/options`, `POST /api/passkeys`, `PATCH /api/passkeys/{id}`,
`DELETE /api/passkeys/{id}`, `GET /api/sign-ins`, `DELETE /api/sign-ins/{id}`, `DELETE /api/sign-ins`,
`HEAD /glemt-passord` (the site's page)

</details>

## Welcome after sign-in

- **What a person sees and can do** — Password sign-in, a passkey or registration returns to the map with a welcome message.
- **Rules it obeys** — Start the five-second timer when the map is visible. Restoring a session must not replay the greeting.
- **Decisions behind it** — [D11](../decisions/foundations.md#d11) · [D40](../decisions/maps.md#d40) · [D41](../decisions/maps.md#d41)
- **Shared across platforms** — Use `map-note-welcome` and `map.note.welcome` with the first word of the trimmed name or the username.
- **Android's own mechanism** — The app compares session states across process recreation.
- **Where the code is** — `ui/TurLinkApp.kt` `ui/map/MapScreenModel.kt` `account/Account.kt`
- **How it was checked** — `SessionWelcomeTest` `AccountFirstNameTest` `.maestro/account.yaml`. Check real passkeys and TalkBack.

<details>
<summary>IDs and keys · API routes · behavior</summary>

Use “Velkommen, {name}”, “Velkomen, {name}”, “Welcome, {name}” and “Te damos la bienvenida, {name}”. Registration
uses this greeting instead of `account.notice.registered`.

**Controls** — `map-note-saved`

**API** — `GET /api/auth/terms`, `GET /api/auth/altcha`, `POST /api/auth/username`, `POST /api/auth/login`, `POST /api/auth/passkey`, `POST /api/auth/register`

</details>

## Settings and device erasure

- **What a person sees and can do** — Open a row to change its value. Remove everything stops recording and clears local data while preserving language.
- **Rules it obeys** — R22, R23, R25, R26, R35. Account preferences sync automatically. Keep sensors, upload policy and zones local. Block new writes during erasure.
- **Decisions behind it** — [D13](../decisions/foundations.md#d13) · [D14](../decisions/foundations.md#d14) · [D15](../decisions/foundations.md#d15) · [D25](../decisions/maps.md#d25) · [D26](../decisions/maps.md#d26) · [D28](../decisions/maps.md#d28) · [D47](../decisions/controls.md#d47) · [D72](../decisions/weather.md#d72) · [D75](../decisions/weather.md#d75)
- **Shared across platforms** — Default to live upload on any network, five-second sampling, all six sensors and screen on. Offer 2, 5 or 10 s intervals.
- **Android's own mechanism** — Android opens system battery settings. Device preferences and account data have separate stores.
- **Where the code is** — `Screen.Settings` `ui/settings/` `recording/DeviceSettingsStore.kt`
- **How it was checked** — `SettingsPresetsTest` `ErasureTest` `.maestro/remove-everything.yaml`. Check manufacturer battery controls.

<details>
<summary>IDs and keys · API routes · behavior</summary>

Hide 0, 200, 500 or 1,000 m at each end. Offer expiry after 1, 7, 30, 90 or 365 days or never. Preserve other saved
values. My tracks starts on and the heatmap off.

**Controls** — `map-settings`, `map-settings-title`, `map-setting-language`, `map-setting-share-hide-ends`,
`map-setting-share-hide-ends-{metres}`, `map-setting-share-gpx`, `map-setting-share-days`,
`map-setting-share-days-{days}`, `map-setting-share-days-never`, `map-setting-friend-requests`,
`map-setting-upload`, `map-setting-upload-live`, `map-setting-upload-after`, `map-setting-network`,
`map-setting-network-any`, `map-setting-network-wifi`, `map-setting-interval`, `map-setting-interval-{seconds}`,
`map-setting-sensor-{pressure,steps,battery,net,compass,satellites}`, `map-setting-screen`, `map-setting-layer`,
`map-setting-theme`, `map-battery-open`, `map-remove-all`, `map-remove-all-confirm`, `map-remove-all-cancel`,
`map-credits-open`, `map-credits`, `version-footer`, `map-setting-sensors`, `map-sensors`, `map-zones-open`,
`map-zones`, `map-setting-help`, `map-recording-help`

**API** — `GET /api/me`, `PATCH /api/me`

</details>

## What's new

- **What a person sees and can do** — Open **What's new** under About in Settings, above Credits. Read public updates newest first, including the date, platform, version and bullet points. Back returns to Settings.
- **Rules it obeys** — Request `GET /api/changelog/{locale}` only on opening the page. Guests can read it. Show an empty state for an empty list and Retry for an unavailable or malformed response.
- **Decisions behind it** — [D101](../decisions/guidance.md#d101) keeps tester instructions private.
- **Shared across platforms** — `map-changelog-open`, `map-changelog`, `map-changelog-title`, `map-changelog-retry`, `changelog_*` and `account_retry`.
- **Android's own mechanism** — The API client requests the selected language without a session token.
- **Where the code is** — `ui/settings/ChangelogScreen.kt` and `ui/settings/Release.kt`.
- **How it was checked** — `ChangelogTest`, `SettingsAndShareTest` and `scripts/walk.py --part changelog`.
