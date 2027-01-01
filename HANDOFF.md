# Maintainer handoff

- [Architecture](docs/architecture.md) traces a recording from the GPS feed to sync.
- [Mobile behavior](docs/mobile-features.md) covers shared rules and recent changes.
- [Decisions](docs/decisions.md) explain the numbered references in code.
- [Setup and distribution](docs/dev-environment.md) covers local and signed builds.

## The public repository

The source has been public since 1 January 2027. Everything in branches, issues, pull requests and CI logs can be read
and copied by anybody, also after it is deleted.

- The rules for `main` are rulesets on GitHub, the same as in the [server project](https://github.com/ekstremedia/turlink).
  [Review and merge](CONTRIBUTING.md#review-and-merge) explains them. Nobody can push to `main`, so build for testers from a branch.
- `scripts/ci-plan.mjs` and `scripts/check-pr.mjs` are copies of the server's. Change both projects together.
- Approve a first-time contributor's CI run only after reading the diff. Releases on GitHub record a build and hold no APK.

## Before a release

Run `make verify` and the [emulator flows](docs/agent-testing.md).
Check passkeys, App Links, screen-off recording, following, live sharing, recovery,
satellite attribution, radar playback and battery drain on a physical device.
Report the device, OS and gaps in the pull request. Keep private data out of reports.

For the signup rollout, release both updated apps before the server starts requiring ALTCHA.
Older builds can still sign in. To create an account, people on those builds must update or use
the website. [Try native signup](docs/agent-testing.md#check-native-signup) on a low-end supported
phone and confirm that each on-device check finishes within its 20-second limit.

When upgrading MapLibre, retest slow pinches, rotation, contour tiles and cache behavior.
When changing trip calculations, compare the Kotlin ports with the shared Rust fixtures.
