# Recording, hidden zones and GPX

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Recording a walk

- **What a person sees and can do** — Record, pause, continue, save, export or discard. After 30 minutes paused or within 50 m, prompt once. Never stop automatically.
- **Rules it obeys** — R11–R19, R23, R24, R34, R36, R37, R44. Write each fix locally first. Drop accuracy worse than 150 m. Resume in a new segment and ask after gaps over 30 minutes.
- **Decisions behind it** — [D16](../decisions/foundations.md#d16) · [D18](../decisions/foundations.md#d18) · [D20](../decisions/foundations.md#d20) · [D22](../decisions/foundations.md#d22) · [D23](../decisions/foundations.md#d23) · [D25](../decisions/maps.md#d25) · [D26](../decisions/maps.md#d26) · [D28](../decisions/maps.md#d28) · [D37](../decisions/maps.md#d37) · [D44](../decisions/controls.md#d44) · [D45](../decisions/controls.md#d45) · [D52](../decisions/controls.md#d52) · [D54](../decisions/controls.md#d54) · [D61](../decisions/controls.md#d61) · [D65](../decisions/controls.md#d65) · [D90](../decisions/guidance.md#d90) · [D108](../decisions/guidance.md#d108)
- **Shared across platforms** — Save from two fixes. Limit names to 120 characters. Render smoothed elevation and exclude pauses. Recording and following share one notification.
- **Android's own mechanism** — A foreground location service runs the recorder. Only Record requests activity access for step counting.
- **Where the code is** — `recording/Recorder.kt` `recording/service/` `ui/map/`
- **How it was checked** — `RecorderTest` `RecorderLifecycleTest` `RecordingGraphTest` `MapScreenModelTest` `NumbersTest`. Test long screen-off sessions and battery use.

<details>
<summary>IDs and keys · behavior</summary>

Default to one fix every 5 s. Ignore an isolated pressure jump over 10 m. Use separate segments after pauses and
restarts. Only ask for activity access when the step counter is on.

A login that ends elsewhere stops neither the walk nor a followed route, also after a restart. Both go on for the
account they belong to, and the walk is sent after its next sign-in. The phone remembers whose login ended by itself
until somebody logs in or out. With nobody signed in, only that account's walk or route is found again. Log out ends
both before the token goes, also a walk that no recorder has taken up since a restart. So does another account that
signs in.

Discard pauses the walk at once and then waits for the upload, even when the app is swiped away meanwhile. It belongs
to that walk alone, and Continue or Save takes it back. A deleted trip is written down before any wait, also one that
only the account holds, and finished at the next round or start. “Stop” to “Still recording?” closes the question at
the press and waits in the same way.

With the phone's storage full, nothing pressed during a walk ends the app. Record says that it could not be saved and
starts nothing. Pause stops the recording also when the pause itself cannot be written. After any other press the walk
stays as it was, with `map-note-storage` or `map-finish-error`. Discard brings the finish dialog back with the reason, and
the walk is still there. Copies of routes, tracks and the heatmap that find no room are read from the server again.

The same holds when the storage is so full that the database cannot be opened. The map opens without what is on the
phone, and Record, Delete, Rename and the GPX files say that it could not be done. Log out stops the live sharing and the
recording even when the walk's end cannot be written. The end is written down outside the database, at the moment of the
press, and moved into the walk when there is room: at the next start of the app, in an upload round or before a walk is
taken up. A walk that the full storage kept from being taken up ends at Log out in the same way, where it stopped.
Until then nobody is offered to continue that walk. A phone with no room for that small
note either keeps it only while the app is running. If the app ends first, the walk is offered to its own account when
that signs in again ([D109](../decisions/guidance.md#d109)).

**Controls** — `map-record`, `map-numbers`, `map-status`, `map-time`, `map-distance`, `map-ascent`, `map-profile`,
`map-finish-height`, `map-controller`, `map-pause`, `map-finish`, `map-finish-dialog`, `map-finish-name`,
`map-finish-save`, `map-finish-gpx`, `map-finish-discard`, `map-finish-back`, `map-finish-note`, `map-finish-error`,
`map-discard-dialog`, `map-discard-confirm`, `map-discard-back`, `map-still`, `map-still-stop`,
`map-still-continue`, `map-resume`, `map-resume-continue`, `map-resume-stop`, `map-paused-reminder`,
`map-paused-continue`, `map-paused-finish`, `map-leave`, `map-leave-go`, `map-leave-stay`, `map-note-saved`,
`map-note-discarded`, `map-note-discard-waiting`, `map-note-no-position`, `map-note-account-changed`, `map-note-storage`

**Text** — `map.adopt.body`, `map.resume.body`, `map.zone.clean_done`

</details>

## Hidden zones

- **What a person sees and can do** — Place a 100–1,000 m circle on the map from Settings or the first recording. Optionally clean prior uploads.
- **Rules it obeys** — R19, R20, R21, R46. Keep originals on device. Clip before queuing and recheck before upload. Never log, sync or back up zones.
- **Decisions behind it** — [D16](../decisions/foundations.md#d16) · [D19](../decisions/foundations.md#d19) · [D20](../decisions/foundations.md#d20) · [D23](../decisions/foundations.md#d23) · [D27](../decisions/maps.md#d27) · [D31](../decisions/maps.md#d31) · [D33](../decisions/maps.md#d33) · [D97](../decisions/guidance.md#d97) · [D104](../decisions/guidance.md#d104)
- **Shared across platforms** — Offset each cut by a fixed random 0.3–0.6 of its radius. Start a new segment after the gap. Explain rounded map weather requests.
- **Android's own mechanism** — Room separates the originals, zones and upload queue. A damaged zone hides new points, stops live sharing and holds queued uploads until repaired. It cannot authorize cleanup of past trips.
- **Cleaning past trips** — Read a corrected trip with everything the server still stores of it, for Undo. Wait out the server's limit without holding uploads back, and repeat the request. Show how far it has come. If it stops early, say how far it came and why. Delete nothing more once the zone or the account has changed. It runs only while the app does, and a new press checks every trip again.
- **Where the code is** — `recording/Zones.kt` `recording/Library.kt` `ui/map/ZoneViews.kt`
- **How it was checked** — `ZonesTest` `PrivacyBoundaryTest` `LibraryTest` `scripts/e2e-record.sh`. Check GPS drift on a phone.

<details>
<summary>IDs and keys</summary>

**Controls** — `map-zones`, `map-zone-add`, `map-zone-{id}`, `map-zone-radius-{id}`, `map-zone-remove-{id}`,
`map-zone-clean-{id}`, `map-zone-clean-note-{id}`, `map-note-zone-clean-stopped`, `map-zone-placing`,
`map-zone-controls`, `map-zone-radius`, `map-zone-confirm`, `map-zone-cancel`, `map-zone-offer`, `map-zone-offer-add`,
`map-zone-offer-skip`

**Text** — `map.zone.*`

</details>

## Guest trips and upload

- **What a person sees and can do** — Warn before replacing the oldest of three guest trips. Offer export or sign-in. Ask each account before moving guest trips, and remember which it said no to.
- **Rules it obeys** — R9, R9a, R10a, R11, R16, R23, R24, R46. Upload for the active owner only, about every 15 s or 500 fixes. Retry by queue position and reconcile lost replies.
- **Decisions behind it** — [D17](../decisions/foundations.md#d17) · [D18](../decisions/foundations.md#d18) · [D19](../decisions/foundations.md#d19) · [D21](../decisions/foundations.md#d21) · [D37](../decisions/maps.md#d37) · [D53](../decisions/controls.md#d53) · [D75](../decisions/weather.md#d75) · [D102](../decisions/guidance.md#d102)
- **Shared across platforms** — Choose live, after finishing or never. Warn only after 10 minutes on an allowed network with a finished trip still pending.
- **Android's own mechanism** — The recording service sends live batches. The map sends what waits while it is seen. WorkManager retries the rest, 15 s later each time.
- **Where the code is** — `sync/Uploader.kt` `sync/UploadWorker.kt` `recording/Library.kt`
- **How it was checked** — `UploaderTest` `UploadWorkerTest` `NetworkGateTest` `LateUploadTest` `CutFollowerTest`. Check background retries on poor networks.

<details>
<summary>IDs and keys · API routes · behavior</summary>

If a zone changes after a lost reply, repeat the PUT with `fence_upload` before cutting the uncertain batch.
Wait for both `upload_epoch` and `next_seq`. If the zones changed while waiting, repeat the check.
An earlier unanswered batch must also be settled before a rejected point in it can be renumbered, or
before deleting a stretch taken back after “Still recording?”. Delete newly hidden points the server
accepted in that batch by their original numbers. Renumber only unsent points and include the epoch on later batches. End at the last
visible point. If no point remains, remove the empty server trip and keep the original on the phone.
An active walk deleted elsewhere becomes a new trip.

A guest who signs in during a walk goes on with it as the guest's, and nothing of it is sent. The question comes when the walk ends.
After a restart it is taken up again under the account, after a running walk of the account's own. The `adopt-asked` mark of
earlier versions counts as not asked.

The walk that is shared live goes up before the others and before the deletes that are owed. Between two requests of any other walk the
round gives way to who waits for the upload's lock: a renewal, Stop or a change to the walk. It then goes on until all is sent.
A walk being recorded sends what was queued when its turn began. Points that come meanwhile go in the next turn, so that a slow
connection never holds a renewal back.

After no answer at all, a new batch has half as many points as the one that was lost, rounded up and at least 50. It doubles with
each full batch that gets a `200`, up to 500: the few points of a walk under way say nothing of the signal. A `429` or a `5xx` changes nothing. A batch in doubt that is larger than that is settled with
`fence_upload` first. Always keep the epoch and go on from the number the server then names. Any other than the old one and the end
of the batch says that somebody else wrote to the walk: drop the live secret, so that sharing ends and the walker is told. When the
number is past the batch, check the points up to it against the hidden zones too.

A sent trip follows the server's name, ends and corrections. With a new `edit_version` or `updated_at`, read `fields=seq`, and
`corrections?original=1` when points were moved. Keep the result as an overlay. Never change the originals. A name given on the
phone after the server was asked is newer than the answer and stays. The time of the last whole list is kept as `lastList`. The
`lastSync` of earlier versions is not read, so that the whole list is read once after the update.

**Controls** — `map-guest-limit`, `map-guest-limit-export`, `map-guest-limit-signin`, `map-guest-limit-continue`,
`map-adopt`, `map-adopt-yes`, `map-adopt-no`, `map-note-upload-late`, `map-note-upload-failed`,
`map-note-trip-gone`, `map-note-kept-as-new`, `map-note-sign-in-again`, `map-note-rate-limited`,
`map-note-server-error`

**Text** — `map.error.*`, `map.note.*`, `map.note.upload_late`

**References** — `next_seq`

**API** — `PUT /api/trips/{uuid}`, `POST /api/trips/{uuid}/points`, `PATCH /api/trips/{uuid}`,
`DELETE /api/trips/{uuid}`, `GET /api/trips`, `GET /api/trips/{uuid}?fields=seq`,
`GET /api/trips/{uuid}/corrections?original=1`

</details>

## GPX export

- **What a person sees and can do** — Save from Finish, the guest limit, trip review or before deleting an account.
- **Rules it obeys** — R9a, R19, R22, R24, R28, R37. Personal exports may include hidden originals. Shared GPX requires permission and respects the owner’s cuts.
- **Decisions behind it** — [D26](../decisions/maps.md#d26) · [D34](../decisions/maps.md#d34)
- **Shared across platforms** — Write GPX 1.1 in UTF-8 with creator `TurLink https://turlink.no`. Canceling the picker leaves the trip intact.
- **Android's own mechanism** — CreateDocument handles the destination and survives rotation through the model.
- **Where the code is** — `recording/Gpx.kt` `ui/map/ExportHost.kt`
- **How it was checked** — `GpxTest` `MapScreenModelTest`. Check very long tracks and other GPX readers.

<details>
<summary>IDs and keys · API routes</summary>

**Controls** — `map-finish-gpx`, `map-guest-limit-export`, `map-trip-gpx-{uuid}`, `account-export-before-delete`,
`map-note-exported`, `map-note-export-none`, `map-error-export`, `shared-gpx`

**Text** — `map.export.*`, `map.finish.gpx`

**API** — `GET /api/trips/{uuid}/gpx`, `GET /api/shared/{code}/gpx`

</details>
