# Maps and sharing

[All decisions](../decisions.md) · [Mobile features](../mobile-features.md)

## Maps and offline routes

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d24"></a>D24 | **Map sources**<br>2026-12-19 | Load TurLink styles and resolve relative assets against the site. Fall back to an empty local style. Only selected Satellite uses Esri, with its ambient cache disabled. |
| <a id="d25"></a>D25 | **Optional sensors**<br>2026-12-19 | Collect pressure, steps, battery, network, compass and satellite readings only when enabled and recording. Release listeners on pause. |
| <a id="d26"></a>D26 | **Screen-off recording**<br>2026-12-19 | A location foreground service owns the recording and notification. Rely on location delivery for wakeups except during live sharing (D72). |
| <a id="d27"></a>D27 | **Map state**<br>2026-12-19 | A shared map model owns commands and permission prompts. The map opens immediately so guests can start without creating an account. |
| <a id="d28"></a>D28 | **Service recovery**<br>2026-12-19 | Keep recovery and notification commands in a testable session state machine. A permission reply alone must never start an unrequested walk. |
| <a id="d29"></a>D29 | **Route calculations**<br>2026-12-19 | Port the shared distance and progress rules and compare against core fixtures. Keep privacy checks on the device before requesting a trip area. |
| <a id="d30"></a>D30 | **Browsing trips**<br>2026-12-19 | Separate browse calls from uploads. A single trips model selects which data the map needs and ignores stale requests. |
| <a id="d31"></a>D31 | **Offline ownership**<br>2026-12-19 | Key route copies and simplified tracks by account. A single unscoped cache would expose one user's walks to the next. |
| <a id="d32"></a>D32 | **Following**<br>2026-12-19 | Use a separate location service and a saved route so following works offline without starting a recording. D35 covers service restarts. |
| <a id="d33"></a>D33 | **Track display**<br>2026-12-19 | Draw visible stretches as separate lines, breaking at pauses and hidden zones. Joining the ends can reveal a private path. |
| <a id="d34"></a>D34 | **Review and export**<br>2026-12-19 | Follow uses the same permission steps as Record. Export the original GPX when available so a simplified preview cannot replace the walk. |
| <a id="d35"></a>D35 | **Follow recovery**<br>2026-12-19 | Persist the followed route and restore it after a sticky service restart only when ownership and permissions still match. Stop clears the flag. |

## Sharing and sign-in

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d36"></a>D36 | **Share links**<br>2026-12-19 | Accept only validated site links. Keep bearer codes in memory, mark explicit clipboard copies sensitive and use one unavailable state. Isolate flyover content from cookies, files and native bridges. |
| <a id="d37"></a>D37 | **Signing out**<br>2026-12-19 | Attempt a final sync before forgetting the session. Failed uploads stay local. Remove stale shared copies when a friendship ends. |
| <a id="d38"></a>D38 | **Build compatibility**<br>2026-12-19 | Update Android Gradle Plugin, wrapper, Kotlin, KSP and the Compose BOM together to avoid incompatible intermediate builds. |
| <a id="d39"></a>D39 | **Credential association**<br>2026-12-19 | Point the manifest's asset statement to the site's association file. App Link routing alone cannot establish a credential relationship. |
| <a id="d40"></a>D40 | **Autofill scope**<br>2026-12-19 | Only the sign-in form requests saved credentials. Other editors retain accessibility while avoiding unexpected password suggestions. |
| <a id="d41"></a>D41 | **Welcome**<br>2026-12-20 | A new session returns to the map with a brief greeting. Registration and passkey login use the same transition. |
| <a id="d42"></a>D42 | **Mobile feature log**<br>2026-12-20 | Update [docs/mobile-features.md](../mobile-features.md) with visible changes. A shared guide keeps behavior, IDs and iOS checks together. |
| <a id="d43"></a>D43 | **Account isolation**<br>2026-12-22 | Explain account closure and bind every delayed response to the session that requested it. A late refusal must not affect another account. |
