# Contributing to TurLink for Android

Start with [local setup](docs/dev-environment.md). Use a disposable emulator for
[interactive tests](docs/agent-testing.md). Several flows erase the app's local data.

## Questions, bugs and ideas

Read the [code of conduct](CODE_OF_CONDUCT.md) and [search existing issues](https://github.com/ekstremedia/turlink-android/issues).
Use the [Android issue forms](https://github.com/ekstremedia/turlink-android/issues/new/choose)
for this app. If the change affects several platforms, open one
[shared issue](https://github.com/ekstremedia/turlink/issues/new/choose).

[Report security and privacy problems privately](SECURITY.md). Use made-up routes
and test accounts in reports. Keep real locations, share links and credentials
out of screenshots and logs.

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
  Keep the [server project's](https://github.com/ekstremedia/turlink) API, map and design
  documents in sync when a shared contract changes.

## Before opening a pull request

Dependabot groups routine updates monthly. Review OkHttp separately against the version MapLibre uses.
Security fixes can arrive between batches. Keep ALTCHA on the Android-compatible
version until a newer client can run the signup check on API 28. See [D105](docs/decisions/guidance.md#d105).

Run `make fmt` and `make verify`. For UI changes, run `make e2e` and inspect the affected
screens on a small phone, in landscape, with large text and in both themes.

Fill in the [template](.github/pull_request_template.md): what changed, how to reproduce it, which checks ran and any
gaps. Add a line under **Unreleased** in [CHANGELOG.md](CHANGELOG.md), or write `No changelog:` and the reason in the
description. To check both before pushing, run `node scripts/check-pr.mjs /tmp/pr.md origin/main`.

## Review and merge

The rules are those of the [server project](https://github.com/ekstremedia/turlink/blob/main/docs/development-workflow.md#review-and-merge).
The checks start by themselves. For your first pull request a maintainer starts them. Nothing reaches `main` without a
current branch, resolved conversations and these checks, which hold for the maintainer too:

- **All checks** runs the script and translation checks, Kotlin style, Android lint, the unit tests and the debug build.
  The Maestro flows need an emulator and a server, so run those yourself and say so.
- **Contribution** reads the description and the changelog. It also waits for the owner to approve the latest commit,
  except on the owner's own branches here. Dependabot needs the approval but neither the template nor a changelog line.
- **CodeQL** scans the workflows and scripts. It supports Kotlin up to 2.4, and a scan of the app's 2.5 that cannot pass
  would stop every merge. Add Kotlin when [it is supported](https://codeql.github.com/docs/codeql-overview/supported-languages-and-frameworks/).

Only administrators can merge. Auto-merge waits for the owner's word: never turn it on when you open a pull request or
because its checks are green. GitHub sets the `auto-merge` label itself.

### The full run and the short run

What a pull request changes goes through the full suites once. When a later push only brings the branch up to date with
`main`, the short run is enough. The first job, **Plan**, decides and gives the reason in the summary of the run.

| The push | Run |
| --- | --- |
| The first one of a pull request, and any before a run of it has passed | Full |
| Merges `main` and keeps the lines of both sides | Short |
| Changes only `CHANGELOG.md` or `docs/mobile-features.md` | Short |
| Anything else, also one line in one file | Full |
| A rebase or another force push that removes the commit that passed | Full |
| Any push to `main` | Full |

The short run leaves out the unit tests and the debug build. So update a branch by merging `main`, not by rebasing it.
To run everything all the same, add the label `full-ci`, then push or choose **Re-run all jobs**.
Two pull requests can pass one by one and still fail together. Look at the run on `main` after a merge, and while it is
red merge only the fix.
