# Places and photos

[All mobile features](../mobile-features.md) · [Shared map rules](https://github.com/ekstremedia/turlink/blob/main/docs/map-screen.md#android-contributions-from-finished-walks)

## Places

- **What a person sees and can do** — Open **Places and photos** after saving, or use the pencil on your own finished walk in **My tracks**. Add a place by touching and holding the map. Choose a type, name and note. Open the place to move or delete it. Add photos to the walk or a saved place. Review and upload the selected pictures one at a time.
- **Rules it obeys** — R19–R21, R41, R45. Use the complete synced walk and leave its line alone. **Only me** hides a place from everyone else. **Show even near hidden ends** is off for a new place and resets when the marker moves. Neither choice overrides a hidden zone. Photos stay private even on shared walks. A route suggestion includes only selected copies.
- **Decisions behind it** — [D111](../decisions/guidance.md#d111)
- **Shared across platforms** — A walk allows 50 places and 30 photos. A name allows 120 characters, a note 500. The 15 place types match the website. A camera position within 100 m of the path gives the initial pin. Without GPS, match capture time to an actual fix inside a continuous minute, never across a pause. Keep unmatched pictures unplaced or slide along the walk to set a pin. Open a thumbnail to move or clear a pin or delete the photo. Pictures added to a place follow it, including off the line. Removing the place leaves its pictures in the album without pins.
- **Android's own mechanism** — The system picker grants access to selected files. The app downsizes one upright image at a time to at most 2048 pixels on its longest side. It sends fresh JPEG pixels with available capture time and camera location separately. Check the original position or matched fix and the visible pin against local hidden zones before upload. Check camera GPS and the pin again before public submission. After an uncertain write, read the album and markers again. The account-bound screen keeps the selection and draft in memory during rotation and drops them on exit.
- **Where the code is** — `Screen.Contributions`, `contributions/editor/`, `contributions/ContributionModel.kt`
- **How it was checked** — `WalkPicturesTest` covers placement, camera time, gaps, hidden zones, privacy flags, marker attachments and older server responses. On a disposable emulator, run `WALK_EDITOR_ONLY=1 scripts/e2e-trim.sh` against the paired local site to create and delete a private place, then suggest a synthetic walk, check the status and withdraw it. Set `WALK_EDITOR_PHOTOS=1` as well to test unpinning, moving, deleting and submitting a picture of a viewpoint. Check the picker, image orientation and rotation separately on a phone.

<details>
<summary>IDs, keys and API routes</summary>

**Controls** — `walk-editor`, `walk-place-add`, `walk-place-map`, `walk-place-kind-{kind}`, `walk-place-{id}`, `walk-place-photos-{id}`, `walk-photo-add`, `walk-photo-{id}`, `walk-photo-slider`, `walk-photo-upload`. See the shared map rules for all controls.

**Text** — `walk_editor_*` in all four languages.

**API** — `PUT` and `DELETE trips/{uuid}/places/{place}` change one marker. `POST route-photos/for/trip/{uuid}` sends a private picture. A marker upload carries `place_id`, its exact coordinates, the trip revision and `method=manual`. `PUT` and `DELETE route-photos/{id}` update a pin and remove a picture.

</details>
