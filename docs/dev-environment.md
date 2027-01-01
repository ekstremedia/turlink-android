# Build and run

Install Git, GNU Make, Bash, unzip, JDK 17, Node.js 22+ and the Android SDK. Set `JAVA_HOME`
and `ANDROID_HOME`. In Android Studio's SDK Manager, install platform **37.1**,
Build Tools **36.0.0**, NDK **27.1.12297006**, Platform Tools and the emulator.
Use the checked-in Gradle wrapper. `make verify` runs without an emulator, server,
release credentials or Firebase. The wrapper checks the Gradle ZIP when downloading
it for the first time. For a wrapper upgrade, verify the JAR and update
`distributionSha256Sum` for the binary ZIP using [Gradle's published checksums](https://gradle.org/release-checksums/)
before running the new wrapper.

| Goal | Command |
| --- | --- |
| Compile a debug APK | `make build-debug` |
| Check scripts, translations, lint, unit tests, APK and DEX register limits | `make verify` |
| Check the toolchain, named emulator and local server | `make doctor` |
| See other commands | `make help` |

## Run locally

Create a Pixel 9 AVD named `TurLink_Pixel_9_API36` with the API 36 Google APIs image,
or set `AVD` to your device name. The default APK targets ARM64.
For an x86-64 emulator, run `export ORG_GRADLE_PROJECT_turlinkAbis=x86_64` first.

You can also use the Android SDK Command-line Tools. This example creates a separate
device on an ARM64 Mac. Use `x86_64` for the image on an x86-64 host.

```sh
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
export AVD=TurLink_Pixel_9_API36
image="system-images;android-36;google_apis;arm64-v8a"
sdkmanager "platforms;android-37.1" "build-tools;36.0.0" "ndk;27.1.12297006" platform-tools emulator "$image"
avdmanager create avd --name "$AVD" --device pixel_9 --package "$image"
make doctor
```

Use a disposable emulator for testing. `adb devices` should list only that emulator
or no devices before you start. The Maestro flows clear local app data.
`make dev` and `make emulator-stop` refuse to reuse or stop an emulator with
a different AVD name. Set `AVD` to the disposable device you intend to use.

Start the [TurLink server](https://github.com/ekstremedia/turlink) locally on port 8140 for
map tiles and online features. Check `http://127.0.0.1:8140/up` before running the flows.

- `make dev` builds and launches on the emulator using `http://10.0.2.2:8140/api`.
- `make phone` uses USB debugging and port forwarding to `http://localhost:8140/api`.
- For another local port, run `export API_PORT=18140`, then `make doctor` and
  `make dev`. Use your server's published port. Rebuild with `make dev` each time
  you switch ports. `make up` reuses an installed APK.
- To select another server, set `ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL` to an
  HTTPS API base URL. The address is embedded in the APK. Keep credentials out of it.

Debug and release use the same package ID with different signatures. Switching builds
can require uninstalling the previous app, which deletes its local walks.

## What your own build can do

A build of your own meets TurLink as any visitor does. The server decides what an account may read or change,
and the app contains no secret key and no administrator functions.

- Debug builds use your local server. Develop and test against that one, not against turlink.no.
- Only the maintainer has the key that signs the official app. Android refuses an update signed with another key.
  turlink.no trusts that key alone, so its passkeys and links that open the app by themselves need the official build.
- The name and logo are not under the MIT licence. Give an app that you publish its own name, icon and application ID.

## Releases for testers

When a maintainer asks to “build the app”, run `./MakeBuild.sh --notes "…"` with
short Norwegian notes. The request includes distribution to the configured Firebase
tester group. Verify that Firebase reports successful distribution before handing off.

Maintainers keep signing and distribution settings outside Git. Point
`TURLINK_KEYSTORE_PROPERTIES` at a file with `storeFile` (absolute path),
`storePassword`, `keyAlias` and `keyPassword`. The default is
`~/.turlink-keys/keystore.properties`. Run `./MakeBuild.sh --no-upload` for a local
signed build without changing the version.

For uploads, authenticate the Firebase CLI and set `FIREBASE_PROJECT` and
`FIREBASE_ANDROID_APP_ID`. Optional `FIREBASE_TESTER_GROUPS` defaults to `testers`.
Supply them in the environment or as plain, unquoted `NAME=value` lines in
`~/.turlink-keys/firebase-distribution.env`. Environment variables take precedence.

The interactive `make tester NOTES="…"` wrapper runs the same script. It raises the version above
the Firebase and Git values, commits and pushes the version, signs and checks the APK,
then distributes it. Production uploads also create a GitHub release with the build number.
Run it on a branch: `main` only takes pull requests, so the script stops there before it changes anything.
Tester instructions stay in Firebase. See the [public changelog](../CHANGELOG.md).
