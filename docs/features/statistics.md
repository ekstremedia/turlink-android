# Walking statistics

[All mobile features](../mobile-features.md) · [Decisions](../decisions.md)

## Statistics for my walks

- **What a person sees and can do** — Open Statistics from the signed-in menu or profile. Start at the last active month. Select a measure, tap or drag to a peak and open the period below it. Open a walk from a day or record to see its summary and choose whether it counts.
- **Rules it obeys** — R19, R23–24, R41, R43 and R45. Only the owner sees these figures, including in the sharing dialog. A short or excluded walk still gets a summary. A missing measurement differs from zero.
- **Decisions behind it** — [D100](../decisions/guidance.md#d100) keeps private totals separate from the recorded track and shared routes.
- **Shared across platforms** — Day, month, year and all-time views group by hour, day, week and month respectively. Day arrows skip empty dates. Optional weight enables calorie estimates for past walks. Height and weight can each be cleared.
- **Android's own mechanism** — One adjustable chart supports touch, keyboard and accessibility actions. Back retraces periods. The review stays closed while recording. A saved walk shows local distance and time until the server returns walking totals.
- **Where the code is** — `Screen.Stats` · `stats/` · `ui/stats/` · `ui/account/Measurements.kt` · `ui/map/WalkSummary.kt` · `trips/TripsModel.kt`
- **How it was checked** — `CalendarTest`, `StatsReaderTest`, `WalkStatsTest`, `MeasurementsTest` and the [synthetic calendar flow](../agent-testing.md#private-walking-statistics). Check step accuracy and TalkBack on a phone.

<details>
<summary>Controls, API and offline behavior</summary>

**Controls** — `map-menu-stats`, `profile-stats`, `stats-page`, `stats-ridge`, `stats-peak-open`,
`trip-stats`, `trip-walk-summary`, `share-walk-summary`, `map-saved-*`, `profile-weight` and `profile-height`.

**Text** — `nav.stats`, `stats.*`, `trip.page.*` and `account.settings.*`.

**Data** — The server calculates walking totals. Profile updates send only the changed field.
The app caches the overview and opened months per account outside Android backups.
A network failure can show a labelled copy. An authentication refusal cannot.
Changing a month invalidates its detail. Sign-out and erasure stop pending writes before deletion.

</details>
