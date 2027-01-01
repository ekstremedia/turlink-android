# TurLink Android

Read [Contributing](CONTRIBUTING.md), [Handoff](HANDOFF.md) and
[Decisions](docs/decisions.md). Use English for code, comments and commits.

## Start and finish

- Run `make context` and `make doctor`. Check issues, open PRs, worktrees and connected
  devices. Use a separate branch and worktree for each task. Leave unrelated work intact.
- Track cross-platform issues in the [server project](https://github.com/ekstremedia/turlink).
  Before any code, label the issue `in-progress` and comment with the branch. If it already
  has `in-progress` or `pr-ready`, stop and ask. Replace the label with `pr-ready` when the
  PR is ready. If you stop early, remove it and leave a progress note.
- After the merge, remove `needs:android` and `pr-ready`. Write `Closes ekstremedia/turlink#123`
  in the PR only when no other platform needs work. Otherwise write `Part of` and keep the
  issue open. The [server's workflow](https://github.com/ekstremedia/turlink/blob/main/docs/development-workflow.md#show-who-has-an-issue)
  has the commands.
- Read the server's `docs/app-api.md`, `docs/map-screen.md` and `docs/design.md` alongside
  the [mobile feature log](docs/mobile-features.md) before changing shared features.
  Update the contract first for a new test tag or API change. Pair PRs by branch name.
- Commit each finished step and open a PR with local results, using the
  [template](.github/pull_request_template.md). CI runs by itself, and the full suite must pass
  once before a merge ([how it works](CONTRIBUTING.md#review-and-merge)). Get permission before
  merging. Turn on auto-merge only when the owner says that this PR may merge. A maintainer request to
  “build app” or “build the app” authorizes the [Firebase tester release](#android-builds).

## Android builds

- For a maintainer's app build request, run `./MakeBuild.sh --notes "…"` with short
  Norwegian tester notes. The request includes pushing the version bump, signing the APK,
  distributing it to the configured Firebase tester group and recording the production
  build on GitHub. Build from a branch, since `main` only takes pull requests.
  Do not ask for a second confirmation. Verify distribution and report
  the version and build number. Never edit the version code manually.
- For an explicitly local signed APK, use `./MakeBuild.sh --no-upload`. For emulator
  or USB requests use [the specified target](docs/dev-environment.md). Publishing to
  Google Play requires a separate request.

## Release notes

Before merging, add the date, reference, change and reason to [CHANGELOG.md](CHANGELOG.md).
Summarize what people will notice in short bullets at handoff. Keep tester notes private.
Only after confirming public availability on Google Play, record the version and date
and submit the four translations in a paired [web PR](https://github.com/ekstremedia/turlink).
Follow the web project's `docs/changelog.md`. A tag, upload or beta invitation is insufficient.

## The bar for every change

- Keep recording independent of the map. Start heavy engines lazily, batch writes
  and uploads, and follow the [performance guide](docs/performance.md).
- Use small composables, one-way state flow and concise KDoc on files, classes and public
  declarations. Test behavior and reproduce defects with a failing test first.
- Use JDK 17 and Bash 3.2-compatible scripts. Check real command exit statuses.
  Run `make fmt` and `make verify` before committing.
- Follow the translation and test-tag rules in [Contributing](CONTRIBUTING.md).
  Check visible changes with [Maestro and the visual walk](docs/agent-testing.md).
  Include [docs/mobile-features.md](docs/mobile-features.md) in the same commit.
- Add architectural and UX decisions with the author, rationale and rejected alternatives.

## The feature log, for the iOS app

For each visible change, update the entry and add a dated line to
[docs/mobile-features.md](docs/mobile-features.md), newest first. Include shared wording,
IDs, rules, platform differences and test coverage. Replace “this PR” with the PR number
when available. Skip tooling and refactors that leave behavior unchanged.

## Privacy and devices

- Use synthetic routes only. Never log or commit positions, tokens, share codes or signing
  material. Keep raw tracks local and clip hidden zones before upload. Share links are
  bearer secrets. Keep codes in memory only and validate incoming links.
- Use TurLink services and bundled assets. No analytics, external fonts or third-party tiles.
  The sole imagery exception is Esri while Satellite is selected. Keep its cache off and
  attribution visible. Restrict the flyover WebView to the site and isolate it from files,
  cookies, native bridges and mixed content.
- Use `make dev` or `scripts/emu.sh` to launch the emulator silently (`-no-audio`).
  Restart a hung dedicated emulator only after two unanswered boot checks five minutes
  apart. Leave a slow but responsive device running.
