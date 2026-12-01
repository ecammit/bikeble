# Implementing `SyncStore`

The library downloads rides but never stores them. You give it a [`SyncStore`](../../bikeble/src/commonMain/kotlin/org/bikeble/store/SyncStore.kt).

| Method | When called | Must |
|---|---|---|
| `saveSummaries(deviceId, summaries)` | for each summary envelope received | Insert rides that are new. **Do not touch rides you already have**, in particular do not reset their "downloaded" state. Return `false` to refuse. |
| `undownloadedActivities(deviceId)` | after the summary phase | Return rides of that device not yet fully downloaded. Oldest first is friendliest. |
| `saveSamples(deviceId, stopTime, samples)` | for each sample envelope (up to 6 samples) | Insert **idempotently** (key on `(device, stopTime, sample.time)`); a re-download sends the same rows again. Return `false` to refuse. |
| `markDownloaded(deviceId, stopTime)` | when the device confirms the ride is complete and nothing was lost | Persist the flag. |
| `markDataUnavailable(deviceId, stopTime)` | when the device lists a ride but has purged its recorded data (see below) | Remember it, stop returning the ride from `undownloadedActivities`, and show it as "details removed by the bike", not as an error. |

### Purged rides

A bike computer has little memory. To make room it deletes the detailed recording of its **oldest** rides (GPS, speed, heart
rate) but keeps each ride's summary (start, stop, distance, time, climb). The device still lists such a ride, but has no
samples for it. The library recognises that (an explicit "not found" answer, or a clean completion that delivers no samples
although the summary promises some) and calls `markDataUnavailable`; timeouts and error codes such as "busy" are never read
as a purge, so a transient problem stays retryable. Show these rides honestly and explain why; users otherwise report
them as bugs. (This behaviour comes from the device's design, not from this library, and has not yet been captured on hardware.)

Why the rules matter:

* A refused or failed save is reported to the device as *not saved*, and a thrown exception aborts the sync
  without acknowledging anything. You will not silently lose a ride.
* The original app used SQLite `REPLACE` for summaries, which reset the downloaded flag and made every
  previous ride download again at each sync.
* Wrap writes of one envelope in a single transaction; sample inserts are the hot path.

## Time

`ActivitySummary.stopTime` and `DataSample.time` are zoneless `DeviceDateTime`s: the wall-clock time the
device recorded, which is the phone's local time at the moment the clock was last set. Store them as the
`toSortableLong()` key for identity, plus an epoch timestamp computed with the zone you believe applied:

```kotlin
val offset = ZoneId.systemDefault().rules.getOffset(LocalDateTime.of(t.year, t.month, t.day, t.hour, t.minute, t.second))
val epochMillis = t.toEpochMillis(offset.totalSeconds)
```

Never reconstruct the identity from the epoch value; the device looks rides up by the original digits.

## Units

Speeds, distances, altitudes and times are stored exactly as the device sent them and are **unverified**
([10](../protocol/10-open-questions.md#units)). Keep a conversion layer between storage and display, so that
once units are confirmed you only change one place.
