# App foundations

[All decisions](../decisions.md) · [Mobile features](../mobile-features.md)

## Build and application

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d1"></a>D1 | **Native Android**<br>2026-12-17 | Kotlin, Compose, MapLibre Native and Room keep background GPS and map rendering on the platform. Only the 3D viewer needs a WebView. |
| <a id="d2"></a>D2 | **Application identity**<br>2026-12-17 | Both builds use `no.turlink.app` to share verified links. Their signatures prevent installing one over the other. |
| <a id="d3"></a>D3 | **Release signing**<br>2026-12-17 | A dedicated upload key stays outside Git. Refuse a release without it so testers never receive a debug signature. |
| <a id="d4"></a>D4 | **Tester distribution**<br>2026-12-17 | Use the Firebase CLI to avoid a runtime analytics dependency. On 2026-12-29 the maintainer moved settings outside Git for public distribution. Parse named values as data so a checkout cannot execute configuration as shell code. |
| <a id="d5"></a>D5 | **Emulator isolation**<br>2026-12-17 | Use a dedicated API 36 Google APIs image. UI flows can erase local data and require a controllable test device. |
| <a id="d6"></a>D6 | **Version codes**<br>2026-12-17 | Increment the greater of the local and published codes. A local counter alone can produce an uninstallable downgrade. |
| <a id="d7"></a>D7 | **Issue ownership**<br>2026-12-17 | Track cross-platform work centrally to keep discussions about shared contracts together. See D76–D78. |
| <a id="d8"></a>D8 | **Offline preview**<br>2026-12-17 | The original map preview used synthetic geometry to exercise rendering without third-party requests. D24 replaces it. |

## Account and navigation

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d9"></a>D9 | **Credentials**<br>2026-12-18 | Credential Manager handles passkeys. Android Keystore protects the stored session against disclosure from a copied file. |
| <a id="d10"></a>D10 | **HTTP client**<br>2026-12-18 | OkHttp supports PATCH and shares the map library's network stack. A second client framework would duplicate dependencies. |
| <a id="d11"></a>D11 | **Navigation**<br>2026-12-18 | One activity holds a small screen state and shared account model. Separate screen models could disagree about the session. |
| <a id="d12"></a>D12 | **Control IDs**<br>2026-12-18 | Compose tags use the map contract's stable IDs. Translated labels change across devices and make poor selectors. |
| <a id="d13"></a>D13 | **Account preferences**<br>2026-12-18 | Store sharing defaults on the account so other clients see them. Keep device preferences such as language local. |
| <a id="d14"></a>D14 | **Session boundaries**<br>2026-12-18 | Sign-out retains local walks. A revoked token requests another login. Confirmed account deletion removes that account's data. See D37 for upload order. |
| <a id="d15"></a>D15 | **Session writes**<br>2026-12-18 | Serialize changes to stored credentials and discard late writes. Otherwise a slow save can resurrect a signed-out session. |

## Recording and sync

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d16"></a>D16 | **Walk storage**<br>2026-12-18 | Room migrations preserve recordings. Separate originals from upload rows to make a hidden point harder to send accidentally. |
| <a id="d17"></a>D17 | **Background sync**<br>2026-12-18 | The service sends batches during a walk. Unique WorkManager jobs retry when the selected network returns, avoiding a job per walk. |
| <a id="d18"></a>D18 | **Shared fixtures**<br>2026-12-18 | Kotlin trip calculations use copies of the Rust core's cases. Compare with `scripts/sync-core-cases.sh --check` to avoid testing against locally generated answers. |
| <a id="d19"></a>D19 | **Batch ordering**<br>2026-12-18 | Process discards before walks, oldest first, with one uploader and at most 500 points per batch. Sequence numbers make retries predictable. |
| <a id="d20"></a>D20 | **Recording order**<br>2026-12-18 | Serialize fixes and commands through one recorder so pause and recovery have a single order. Count steps outside hidden zones only. |
| <a id="d21"></a>D21 | **Guest walks**<br>2026-12-18 | Guests keep three finished walks. Ask before making space or moving walks to an account, preserving the owner's choice. |
| <a id="d22"></a>D22 | **Recorder ownership**<br>2026-12-18 | The recording graph wires storage, recording, the library and sync independently of Compose. Leaving a screen must not stop a walk. |
| <a id="d23"></a>D23 | **Recorder shutdown**<br>2026-12-18 | A stopped recorder rejects new commands immediately. Release it before creating another to prevent a second writer. |
