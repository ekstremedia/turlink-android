# Test a walk

Use a disposable ARM64 emulator and a local [development server](dev-environment.md).
The Maestro flows reset app data and create test accounts. Keep test output in
`.emu/` and use only the [synthetic route](../scripts/routes/walk-jotunheimen-synthetic.txt).

## Check native signup

Run the account flow on a disposable emulator against the paired local site.
With terms published, open both legal notices, return to the form and confirm
that signup stays disabled until the checkbox is ticked. With no terms version
the form omits the checkbox. With suggestions enabled, leave the name field
and check that a username appears. Try a taken name and check that four digits
are added. Enter a different username, then edit the name and verify your choice
remains. The optional lookup and registration use separate security checks.
Try an offline submit and retry on reconnect. Confirm that registration still
opens the passkey offer. Never capture passwords, challenge responses or tokens.

Recording, trimming, sharing, statistics and following flows seed their disposable
accounts with the same signup client in the JVM test source set. The
`:app:registerLocalFixture` task accepts only the expected test usernames on a
loopback development server. It reads input over stdin and writes the bearer
header into the flow’s private temporary file. It does not run the test suite.

## Check the sample map

The [server setup guide](https://github.com/ekstremedia/turlink/blob/main/docs/getting-started.md#the-map)
explains how to enable the small test map. Its link ends in `#zoom/latitude/longitude`.
After `make dev`, grant precise location and pass the last two numbers to
`make location LAT=… LON=…`. Tap **Show my position**. If the screen is mostly water,
zoom out until you see the shaded mountains and the Besseggen label.

The simulated hike below is outside this small map. You can still record and review
its line on a plain background.

## Record a simulated hike

1. Run `make dev`. Allow precise location, then run `make location LAT=61.6215 LON=8.2810`.
2. Tap **Record a trip**. Run `make route-walk SPEED=5 EVERY=2` to send a fix every
   two seconds at 5 km/h. Increase `SPEED` for a quicker check.
3. Pause, resume and finish. Save the trip and inspect its line and elevation profile.
   Confirm there is a break where you paused.

## Check the interface

```sh
make anim-off
make ui                                  # Compose tags and coordinates
scripts/emu.sh tap --id map-menu
make shot                                # Save a PNG in .emu/
python3 -I scripts/walk.py --size phone,letters --part map
make anim-on
```

Inspect the images under `.emu/walk/` for overlap, clipping, alignment and small targets.
Run the walk without arguments for all sizes. Check forms, sharing, hidden zones,
warnings and trimming separately. Use `scripts/emu.sh help` for device controls.

### Map routes

Use the dedicated emulator and a local catalogue. `scripts/walk.py --part finder --size phone,small,letters,side,tablet,wide,dark`
visits the tabs and panel sizes without starting a walk. The small preset is 320 dp. Letters uses 200%.
Add `-dark` to any preset other than phone for the same layout in dark mode. The walk restores the
emulator’s display settings and fails on a missed screen.

Run `--part card` with a route centred and location tracking off. For `--part heat`, sign in with
a made-up account with an overlapping walk and enable Heat first. Run `--part satellite` only on
a test installation with that style enabled. Check the imagery credit at first use and on reopening.
Centre the relevant line for each Maestro flow. Use a single public route for `route-card` and an
ordered section with guidance for `route-part`. Check that Follow is next to the section distance.
Hold another segment of the strip, cancel, then tap it. Check the section, length and map fit before
choosing the whole route.
Use a synthetic walk over two public routes for `route-personal`, then enable Heat and use
`route-card-crossing`. Use a completed, same-day walk. Check the info circle, date and clock times.
Pan away, then turn the page. The whole selected section should fit above or beside the card.
If it already fits, the camera should stay still. With eight choices, tap a personal heatmap walk.
Check that review opens directly and the count returns to the same list with that row marked.
Hold a row in each tab and the chooser. Start scrolling to cancel the preview.
The other lines should return at the same zoom without opening a new route.

Drag the handle on the selected route down to the title. Tap to restore the summary and drag up to
expand. Check that the background stays still under the finger. Repeat while following, recording and
reviewing. Open About the trip during guidance and check that the followed section appears on its own.
Close the details and confirm guidance continues.

While the app is idle, pan and zoom. Check the local server's request counts without retaining location
data. Public tiles can load. A route-area search may start only after the Routes tab opens. Try a list
failure, a successful retry, the same line twice, Escape and a cancelled edge swipe. Close the panel
and verify that the selection, pins and counts disappear. Repeat a saved walk and a public route after
rotation. Check large text in all four languages and screen reader focus when returning to a row.

## Run the flows

Install Maestro and run `make e2e` for smoke, account, erase, recording, following,
sharing, trimming and marked routes. The route flows need a populated catalogue.
For a quick check after `make dev`, run `maestro test .maestro/smoke.yaml`.
For a second local site, use `make e2e API_PORT=18140` with its published port.
This builds the app for localhost so the offline checks can disconnect it by
removing the adb port forward. Run `make dev` again to restore the normal emulator build.

On a signed phone build, check saved password suggestions only appear at sign-in,
register a passkey and sign back in with it. Verify App Links separately with
`adb shell pm get-app-links no.turlink.app`. Avoid real accounts and recordings.

## Saved walks and public suggestions

Install a debug APK pointed at the paired local site with submissions enabled. On a disposable
emulator, run `WALK_EDITOR_ONLY=1 WALK_EDITOR_PHOTOS=1 scripts/e2e-trim.sh`. If the server uses
another port, set `API` to its loopback URL. This checks the original walk, the private album,
the copy sent for review and withdrawal. Omit `WALK_EDITOR_PHOTOS` on a site without image storage.

For the editor, use a saved synthetic walk and two test images from the system picker.
Check System, Light and Dark, including a confirmation dialog and the clock.

1. Drag in each direction, pinch and double tap before placing a marker. **Save** must stay disabled.
   Tap once, move the marker, change its type and repeat the gestures. Only a placement may move
   the marker. Try to save immediately after tapping a second position. **Save** must wait for
   the confirmed tap. Check that only **Show the whole walk** restores the full view.
2. With TalkBack, focus and activate **Use the middle of the map**, then choose a type in the sheet.
   Near an end, enable the exception and move the marker. Check that the switch resets.
3. On a small screen at 200% text size, type a name and note with the keyboard open. Check the map,
   field edges and **Save** in portrait and landscape.
4. Skip the first picture. Check the second picture’s orientation, camera notice and **Upload photo**.
   Tap the map, adjust the slider and clear the pin. Drag inside and outside the map to check
   which surface moves. Repeat on a saved picture and verify that a place photo stays attached.

For the public preview, open the seeded community route in the app with a VIEW intent for
`/kart?r=<route id>`. Use a route with elevation, two approved photos and a picture on the
first place. Run `maestro test .maestro/route-showcase.yaml`. Inspect the gallery, elevation
readout, map marker and detail sheet in both themes and with large text.

For the group and report flow, use a signed-in test account and a route with a group of ordinary
photos in view and a published report with a photo. Open it again on a phone, then run
`maestro test .maestro/route-photos-and-reports.yaml`. This flow leaves without submitting.
Also tap the report pin and expand its picture. Check the collapsed name with the forecast open and closed,
in landscape, and with large text. Test submissions only against a disposable local service.

## Live sharing

On the disposable emulator, run `maestro test .maestro/live-sharing.yaml` after the signed-in
`record-start.yaml` step in the recording flow. Check that a blank password disables creation,
then create a link, return to the map and stop sharing. Recording must continue. Run the flow
before sending the first visible fix to test the waiting state. Do not capture the system share
sheet, the clipboard or any password. Repeat with the network offline for Stop and check that
the warning stays until a reply or expiry. Use a local site with the matching live API.

## Private walking statistics

Run `make e2e-stats` with the local statistics API. It creates twelve synthetic walking
dates, checks a peak, a record and missing steps, then excludes a walk and expects
eleven dates. Cleanup deletes the test account and clears the emulator app.

For screenshots, the first command below sets synthetic measurements and runs
`scripts/walk.py --part stats` before cleanup. The second uses a different server port.

```sh
STATS_WALK_SIZES=phone,small,dark,letters,side make e2e-stats
make e2e-stats API_PORT=8152
```
