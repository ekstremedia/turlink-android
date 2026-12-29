# Build and run

Install Git, Make, Bash, JDK 17, Node.js 22+ and the Android SDK. Set `JAVA_HOME`
and `ANDROID_HOME`. In Android Studio's SDK Manager, install platform **37.1**,
Build Tools **36.0.0**, NDK **27.1.12297006**, Platform Tools and the emulator.
Use the checked-in Gradle wrapper.

| Goal | Command |
| --- | --- |
| Compile a debug APK | `make build-debug` |
| Check scripts, translations, lint, unit tests, APK and DEX register limits | `make verify` |
| Check the local toolchain, emulator and optional services | `make doctor` |
| See other commands | `make help` |

## Run locally

Create a Pixel 9 AVD named `TurLink_Pixel_9_API36` with the API 36 Google APIs image,
or set `AVD` to your device name. The default APK targets ARM64.
For an x86-64 emulator set `ORG_GRADLE_PROJECT_turlinkAbis=x86_64`.

Start the [TurLink server](https://github.com/ekstremedia/turlink) locally on port 8140 for
map tiles and online features. Check `http://127.0.0.1:8140/up` before running the flows.

- `make dev` builds and launches on the emulator using `http://10.0.2.2:8140/api`.
- `make phone` uses USB debugging and port forwarding to `http://localhost:8140/api`.
- To select another server, set `ORG_GRADLE_PROJECT_TURLINK_API_BASE_URL` to an
  HTTPS API base URL. The address is embedded in the APK. Keep credentials out of it.

Debug and release use the same package ID with different signatures. Switching builds
can require uninstalling the previous app, which deletes its local walks.

## Releases for testers

Maintainers keep signing and distribution settings outside Git. Point
`TURLINK_KEYSTORE_PROPERTIES` at a file with `storeFile` (absolute path),
`storePassword`, `keyAlias` and `keyPassword`. The default is
`~/.turlink-keys/keystore.properties`. Run `./MakeBuild.sh --no-upload` for a local
signed build without changing the version.

For uploads, authenticate the Firebase CLI and set `FIREBASE_PROJECT` and
`FIREBASE_ANDROID_APP_ID`. Optional `FIREBASE_TESTER_GROUPS` defaults to `testers`.
Supply them in the environment or as plain, unquoted `NAME=value` lines in
`~/.turlink-keys/firebase-distribution.env`. Environment variables take precedence.

**A confirmed `make tester NOTES="…"` publishes a build.** It raises the version above
the Firebase and Git values, commits and pushes the version, signs and checks the APK,
then distributes it. Production uploads also create a GitHub release with the build number.
Tester instructions stay in Firebase. See the [public changelog](../CHANGELOG.md).
