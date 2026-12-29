# Contributing to TurLink for Android

Start with [local setup](docs/dev-environment.md). Use a disposable emulator for
[interactive tests](docs/agent-testing.md). Several flows erase the app's local data.

## Make a change

- Check existing issues and pull requests. Use a branch for each change.
- Start bug fixes with a failing test. Use only synthetic tracks and test accounts.
  Keep local configuration, signing keys, share links and private screenshots out of Git.
- Keep GPS, database and network work off the UI thread. Explain the reason for
  unusual constraints in KDoc. [Measure performance](docs/performance.md) on affected paths.
- Ship every visible string in Bokmål (default and `nb`), Nynorsk, English and Spanish.
  Give interactive controls stable Compose test tags that match the web client.
- Record design choices in [decisions](docs/decisions.md). Update the
  [mobile feature log](docs/mobile-features.md) when a change affects users.
  Keep the [server project's](https://github.com/ekstremedia/turlink) API, map and feature
  parity documents in sync when a shared contract changes.

## Before opening a pull request

Run `make fmt` and `make verify`. For UI changes, run `make e2e` and inspect the affected
screens on a small phone, in landscape, with large text and in both themes.

Explain what changed, how to reproduce it and which checks ran. Call out gaps.
A maintainer can opt into CI with the `ci` label.
[Report security or privacy issues privately](SECURITY.md).
