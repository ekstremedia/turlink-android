# Map controls and editing

[All decisions](../decisions.md) · [Mobile features](../mobile-features.md)

## Using the map

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d44"></a>D44 | **Camera continuity**<br>2026-12-22 | Preserve the camera while navigating and omit empty profiles. D99 replaces the original Layers shortcut. |
| <a id="d45"></a>D45 | **Elevation reference**<br>2026-12-22 | Use mean sea level when available, otherwise convert ellipsoid height locally. Terrain tiles describe the ground and require connectivity. |
| <a id="d46"></a>D46 | **Language selection**<br>2026-12-22 | Use the first supported device language, with Bokmål as fallback. Persist an explicit app language across relaunches. |
| <a id="d47"></a>D47 | **Settings and sharing**<br>2026-12-22 | Show each current value in a row and reveal options on demand. This leaves room for long translations. |
| <a id="d48"></a>D48 | **My tracks**<br>2026-12-22 | Give saved walks a searchable list with per-track visibility. A single map switch cannot isolate a walk. |
| <a id="d49"></a>D49 | **Gestures**<br>2026-12-22 | Allow pinch, tilt and rotation together. A compass restores north. Recheck gesture thresholds when upgrading MapLibre. |
| <a id="d50"></a>D50 | **Attribution**<br>2026-12-22 | Credits collapse into a persistent information button. Esri remains visible on Satellite even after acknowledgement. |
| <a id="d51"></a>D51 | **Map lifetime**<br>2026-12-22 | Keep the map behind secondary screens to preserve the camera and avoid a blank reload. Pause hidden work. |
| <a id="d52"></a>D52 | **Height smoothing**<br>2026-12-23 | Use the same smoothed heights for totals and charts. Filter isolated pressure spikes before saving to avoid false climbs. |
| <a id="d53"></a>D53 | **Sync status**<br>2026-12-23 | Wait ten minutes online before warning about a pending trip. Normal batch delays need no user intervention. |
| <a id="d54"></a>D54 | **Recording card**<br>2026-12-23 | Let the walker collapse the figures for this walk, keeping the map visible without changing future walks. |
| <a id="d55"></a>D55 | **Arrival detection**<br>2026-12-24 | The earlier progress model checked the traversed path to avoid arriving at the start of a loop. D89 replaces automatic arrival in the interface. |

## Search and editing

| ID | Decision | Reason and trade-off |
| --- | --- | --- |
| <a id="d56"></a>D56 | **Sensitive actions**<br>2026-12-24 | Confirm email changes and older sessions with a password where required. Show recognizable device names so sessions can be revoked individually. |
| <a id="d57"></a>D57 | **Private bounds**<br>2026-12-24 | Round large trip queries outward to the same grid everywhere. Suppress small queries near hidden zones to avoid sending a distinctive box. |
| <a id="d58"></a>D58 | **Route discovery**<br>2026-12-24 | Start with marked routes in the visible area. Public catalogue search uses the viewport even near hidden zones. Personal trip queries follow D57. |
| <a id="d59"></a>D59 | **Marked routes**<br>2026-12-24 | Save geometry before starting so a marked route works offline. D89 and D94 replace the initial direction and branching limits. |
| <a id="d60"></a>D60 | **Trimming**<br>2026-12-24 | Trim the server track while retaining the original recording on the device. Refresh account changes to reconcile edits from another device. |
| <a id="d61"></a>D61 | **Permission timing**<br>2026-12-24 | Only Record asks for physical activity. Resume location requests when the system setting is restored without prompting unrelated actions. |
| <a id="d62"></a>D62 | **Visual identity**<br>2026-12-24 | Bundle DM Sans, Manrope and vector icons so typography and controls work offline. Start in the system theme. |
| <a id="d63"></a>D63 | **Map detail**<br>2026-12-24 | Generate contours from terrain tiles on the device. Default contours off to limit power use. D99 defines access to layer options. |
| <a id="d64"></a>D64 | **Account layout**<br>2026-12-24 | Keep profile actions together and save settings in place. Password changes open the site without putting credentials in a URL. |
| <a id="d65"></a>D65 | **Map layout**<br>2026-12-25 | Keep the walk's essential figures close to the recording control. Move less frequent actions into sheets. See D89 and D92 for current layout. |
| <a id="d66"></a>D66 | **Route scale**<br>2026-12-25 | Keep marked paths visible through the 10 km scale and hide them at 20 km to limit clutter. |
| <a id="d67"></a>D67 | **Favourites**<br>2026-12-25 | Serialize favourite changes so a delayed response cannot undo a newer choice. Guest favourites stay local until sign-in. |
