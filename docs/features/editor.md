# Places and photos

[All mobile features](../mobile-features.md) · [Shared map rules](https://github.com/ekstremedia/turlink/blob/main/docs/map-screen.md#android-contributions-from-finished-walks)

## Places

- **What a person sees and can do** — Open **Places and photos** after saving, or use the pencil on your own finished walk in **My tracks**. Each place has a row with its icon, name and pictures. Tap the map to add or move a place. Open the type row to choose an icon in a sheet. Scroll through the name, note and sharing options while the map and **Save** stay visible. **Save** becomes available after placement.
  - Drag, pinch or double tap to explore. **Use the middle of the map** gives TalkBack users a placement action. Editing the marker or its type preserves the view. **Show the whole walk** fits the line again. If the walk has a measurable line, a tap or the centre action snaps the photo to the closest point on it. Adjust it with the slider or remove the pin. A place photo stays attached and has no placement controls.
  - Show the picture, map, placement method and distance, then the slider. Keep the camera position and time notice by **Upload photo**. Show progress and **Skip** for multiple selections. Open an uploaded picture to save changes or remove it.
- **Rules it obeys** — R19–R21, R41, R45. Use the complete synced walk and leave its line alone. Offer **Show even near hidden ends** only for a placed, shared marker whose shorter straight-line distance to either end is below the account’s hidden margin. Use stored `edge_m` until the marker moves. Moving or choosing **Only me** clears the exception. Check local hidden zones before saving even a private marker. Photos stay private even on shared walks. A route suggestion includes only selected copies.
- **Decisions behind it** — [D111](../decisions/guidance.md#d111), [D114](../decisions/guidance.md#d114)
- **Shared across platforms** — A walk allows 50 places and 30 photos. A name allows 120 characters, a note 500. Use the same 15 types, order, icons and colours as the web picker. A camera position within 100 m of the path gives the initial pin. Without GPS, match capture time to an actual fix inside a continuous minute, never across a pause. Leave unmatched pictures unplaced until the user chooses a pin. Pictures added to a place follow it, including off the line. Removing the place leaves its pictures in the album without pins.
- **Android's own mechanism** — MapLibre confirms single taps in the editor. Preview maps keep their read-only behavior. A short landscape window puts the form beside the map. The system picker grants access to selected files. The app downsizes one upright image at a time to at most 2048 pixels on its longest side. It sends fresh JPEG pixels with available capture time and camera location separately. Check the original position or matched fix and the visible pin against local hidden zones before upload. Check camera GPS and the pin again before public submission. After an uncertain write, read the album and markers again. The account-bound screen keeps the selection and draft in memory during rotation and drops them on exit.
- **Where the code is** — `Screen.Contributions`, `contributions/editor/`, `contributions/ContributionModel.kt`
- **How it was checked** — `WalkPicturesTest` covers placement, camera time, gaps, hidden zones, privacy flags, marker attachments and older server responses. `PlaceDraftTest` covers the sharing margin, resets and hidden zones. `PhotoPlacementTest` checks snapping and gaps. `PlaceKindTest` checks the selected type and sheet dismissal. On a disposable emulator, run `WALK_EDITOR_ONLY=1 scripts/e2e-trim.sh` against the paired local site to create and delete a private place, then suggest a synthetic walk, check the status and withdraw it. Set `WALK_EDITOR_PHOTOS=1` as well to test unpinning, moving, deleting and submitting a picture of a viewpoint. Follow the [visual checks](../agent-testing.md#saved-walks-and-public-suggestions) for gestures, the picker, rotation and accessibility.

<details>
<summary>IDs, keys and API routes</summary>

**Controls** — `walk-editor`, `walk-place-add`, `walk-place-map`, `walk-photo-map`, `walk-map-center`, `walk-map-fit`, `walk-place-kind`, `walk-place-kind-{kind}`, `walk-place-{id}`, `walk-place-photos-{id}`, `walk-photo-add`, `walk-photo-{id}`, `walk-photo-slider`, `walk-photo-upload`. See the shared map rules for all controls.

**Text** — `walk_editor_*` in all four languages.

**API** — Read the current `settings.share_hide_ends_m` from `GET me`. `PUT` and `DELETE trips/{uuid}/places/{place}` change one marker. `POST route-photos/for/trip/{uuid}` sends a private picture. A marker upload carries `place_id`, its exact coordinates, the trip revision and `method=manual`. `PUT` and `DELETE route-photos/{id}` update a pin and remove a picture.

</details>
