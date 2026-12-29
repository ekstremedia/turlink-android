# TurLink for Android

Find a trail in Norway, check the forecast and follow it offline. Record your walk
with the screen locked, share it live with friends or replay it in 3D.
Track your progress in a [private walking calendar](docs/features/statistics.md).

**No account required to record.** The original stays on your phone. Hidden zones
cut private stretches out of the upload queue before a trip can sync.

<p align="center">
  <img src="docs/screenshots/map.png" height="330" alt="Contour lines around Galdhøpiggen with a simulated GPS fix">
  &nbsp;
  <img src="docs/screenshots/layers.png" height="330" alt="Map layers for paths, huts, peaks and weather">
  &nbsp;
  <img src="docs/screenshots/forecast.png" height="330" alt="Mountain forecast with hourly temperature, precipitation and wind">
</p>

*Map © OpenStreetMap contributors · © OpenMapTiles · Mapterhorn (© Kartverket, Norwegian Polar Institute, Copernicus DEM) · Weather from MET Norway*

## Try it

[Set up the Android SDK and emulator](docs/dev-environment.md), JDK 17 and Node.js 22+.
Set `JAVA_HOME` and `ANDROID_HOME`, then run from the repository root.

```sh
make doctor       # Check the installed tools and emulator
make verify       # Check translations, lint, run tests and build the debug APK
make dev          # Install and launch on an Android emulator
```

You can build and test without a server, account or signing credentials.
The debug map and online features use a [local TurLink server](https://github.com/ekstremedia/turlink)
on port 8140. If your server uses another port, run `make dev API_PORT=18140`
with that port. [Try a simulated hike](docs/agent-testing.md) without leaving your desk.

## Explore the code

[Get help or report a problem](SUPPORT.md) · [Code of conduct](CODE_OF_CONDUCT.md)

Kotlin, Jetpack Compose, MapLibre Native and Room. Android 9 or later.
Available in Bokmål, Nynorsk, English and Spanish.

- [How a GPS fix becomes a trip](docs/architecture.md) · [Changelog](CHANGELOG.md)
- [Building and contributing](CONTRIBUTING.md) · [Reporting security issues](SECURITY.md)

## Licence

The code is [MIT licensed](LICENSE). The TurLink name and logo are excluded.
[Third-party software, fonts and map data](THIRD_PARTY_NOTICES.md) have their own terms.
