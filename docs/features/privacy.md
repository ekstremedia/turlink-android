# Privacy and current limits

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Privacy across features

- **What a person sees and can do** — Record locally, control uploads and remove device data. Logout hides the account’s trips and leaves device zones intact.
- **Rules it obeys** — R9, R10, R19, R20, R21, R23, R24, R28, R29. Never log location, secrets or links. Do not back up credentials or tracks. No telemetry. Only Satellite requests Esri imagery.
- **Decisions behind it** — [D10](../decisions/foundations.md#d10) · [D14](../decisions/foundations.md#d14) · [D15](../decisions/foundations.md#d15) · [D16](../decisions/foundations.md#d16) · [D24](../decisions/maps.md#d24) · [D25](../decisions/maps.md#d25) · [D26](../decisions/maps.md#d26) · [D29](../decisions/maps.md#d29) · [D31](../decisions/maps.md#d31) · [D36](../decisions/maps.md#d36) · [D72](../decisions/weather.md#d72)
- **Shared across platforms** — Cut hidden points before upload. Keep coordinates out of notifications. Treat share codes as bearer secrets.
- **Android's own mechanism** — Exclude all app storage, including device-protected folders, from cloud backups and Android device transfers. Secure windows and a protected session store guard private data.
- **Where the code is** — `account/SessionStore.kt` `ui/SecureWindow.kt` `map/StyleAddress.kt`
- **How it was checked** — `CredentialHygieneTest` `PrivacyBoundaryTest` `ErasureTest`. Check lock-screen redaction and network traffic.

## What is not built

- **What a person sees and can do** — Add GPX tracks and the review pencil show “Not ready yet”. Drawing and password resets open the site.
- **Rules it obeys** — R40. Keep unavailable actions explicit. Offline following does not guarantee a downloaded base map.
- **Decisions behind it** — [D18](../decisions/foundations.md#d18) · [D24](../decisions/maps.md#d24) · [D25](../decisions/maps.md#d25) · [D27](../decisions/maps.md#d27) · [D35](../decisions/maps.md#d35) · [D36](../decisions/maps.md#d36) · [D69](../decisions/weather.md#d69) · [D78](../decisions/weather.md#d78)
- **Shared across platforms** — Use one short notice. The editor, terrain view and push notifications are unavailable in this build.
- **Android's own mechanism** — The native map needs a style on first load. Kotlin ports use the shared core’s test cases.
- **Where the code is** — `ui/map/MapScreenModel.kt` `ui/map/MapScreen.kt`
- **How it was checked** — `MapScreenModelTest`. Recheck these gaps when platform support changes.

<details>
<summary>IDs and keys</summary>

**Controls** — `map-note-not-ready`

**Text** — `map.note.not_ready`

</details>
