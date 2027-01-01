# Measuring performance

Target a first frame in **under one second** and visible tap feedback in **under 100 ms**.
Measure a release-equivalent build. Debug overhead can hide a regression.

1. Build the baseline and change in separate worktrees. Give local benchmark variants
   distinct application IDs and debug signing so installed walks stay intact.
2. On an idle device, compile both with `adb shell cmd package compile -f -m speed-profile <id>`.
3. Alternate launches with `adb shell am start-activity -S -W -n <id>/no.turlink.app.MainActivity`.
   Discard the first pair. Record at least seven `TotalTime` readings per variant.
4. For frame times, run `adb shell dumpsys gfxinfo <id> reset`, repeat the same gestures
   and collect `adb shell dumpsys gfxinfo <id>`. Check memory with `adb shell dumpsys meminfo <id>`.
5. Report device, OS, build, median and range. Repeat battery and smoothness checks on
   a physical phone with the same route, screen state, network and recording duration.

## Reference measurements

On 27 December 2026 the API 36 Pixel 9 emulator reached the first frame in a median
**616 ms** (470–650 ms, seven profile-compiled starts). A cached map took another
2.2–2.5 seconds to appear. A repeat under host contention on 28 December varied from
610 ms to over 12 seconds. Those runs cannot establish a speed difference.

## Walking statistics · 29 December 2026

Median time to first frame on the profile-compiled API 36 Pixel 9 emulator,
with seven alternating pairs per run. Parentheses show the range in milliseconds.

| Host load | Before statistics | With statistics |
| --- | --- | --- |
| Busy | 5,303 (4,231–10,316) | 5,906 (3,984–12,180) |
| Lower, final code | 1,208 (981–1,565) | 1,019 (613–1,493) |

Four pairs needed repeating in the busy run because a launch lacked `TotalTime`.
The second run needed no retries. The ranges overlap and both medians missed
the one-second target. The app creates the statistics reader only on opening the page.

## Map routes · 1 January 2027

On the API 36 Pixel 9 emulator, alternate profile-compiled launches of main after #25
(`9659ecd`) and the routes branch. Each comparison includes two runs in opposite orders.
Discarding the first pair in each run left 14 starts per build per comparison. The second
comparison cleared both benchmark apps and warmed each once with the same local map.
Times are medians in milliseconds, with ranges in parentheses.

| Cache history | Stage | Main | Map routes |
| --- | --- | ---: | ---: |
| Existing caches | First frame | 300 (280–320) | 305 (286–329) |
| Existing caches | Additional time to map | 2,886 (2,389–3,208) | 3,083 (2,435–3,719) |
| Fresh caches | First frame | 312 (281–364) | 305 (280–321) |
| Fresh caches | Additional time to map | 2,656 (2,290–3,114) | 2,952 (2,357–3,254) |

The first frame met the one-second target. The map check sampled screenshots until the
centre showed terrain and roads. Capture time and the interval between samples limit
precision. Disabling routes in a separate five-pair check still left a 198 ms gap between
the two medians. These runs do not establish equal map load time on a phone.

After the reset, four identical pans gave these Android graphics readings. The emulator
used software rendering. Check smoothness and battery on hardware.

| Build | Frames | Median | 95th percentile | Total PSS |
| --- | ---: | ---: | ---: | ---: |
| Main | 39 | 32 ms | 40 ms | 99 MiB |
| Map routes | 40 | 34 ms | 48 ms | 100 MiB |
