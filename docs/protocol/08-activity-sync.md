# 08 · Activity sync

This is the protocol's only bulk transfer: downloading the rides the device has recorded. It is a
**phone-driven, device-paced, acknowledged** transfer in two phases.

1. **Summary phase**: "what rides do you have?" The device sends one *summary* per ride.
2. **Samples phase**: for each ride the phone does not yet have, "send me ride X". The device sends the
   ride's recorded points, then says it is finished.

Data arrives on `…26` as 20-byte notifications forming 200-byte envelopes. Control flows over `…28`
(requests, acknowledgements) and `…24` (completion/status).

```mermaid
sequenceDiagram
    autonumber
    participant P as Phone
    participant D as Device
    P->>D: 0x28 RequestActivitySummaries (opcode 5)
    loop for each summary envelope
        D-->>P: 0x26 envelope type 1 (up to 6 summaries)
        P->>D: 0x28 Ack saved, summary, index
    end
    Note over D,P: no completion message after the last summary envelope
    Note over P: for each ride not yet downloaded
    P->>D: 0x28 RequestActivityData (opcode 6, stop time)
    loop for each sample envelope
        D-->>P: 0x26 envelope type 2 (up to 6 samples)
        P->>D: 0x28 Ack saved, samples, index
    end
    D-->>P: 0x24 status 8 (transfer finished)
```

## The summary phase

1. Phone sends **RequestActivitySummaries** ([06](06-commands.md#5--request-activity-summaries)).
2. If the device has no (new) rides, it answers with a **status 8** frame on `…24` and nothing else. On a real device this
   frame carried result `2`. **After a ride had been downloaded and acknowledged once, the device did not list it again**
   (a second sync returned result `2` immediately), so the phone's copy may be the only one. Back up the database.
3. Otherwise it sends `N` envelopes of type 1 (`index` 0 … `N-1`, `totalEnvelopes` = `N`), each holding up to
   six summary fragments. The phone **acknowledges each envelope** (result *saved*, data type *summary*, page =
   `index`).
4. **After the last envelope (`index == total-1`) the device sends no completion message.** The phone must
   recognise the end itself, by counting. (Original-app comment: "summary doesn't send a command response upon
   last page, but does if there are no activities.")

## The samples phase

1. For each ride that is not yet downloaded, the phone sends **RequestActivityData** with the ride's
   stop time ([06](06-commands.md#6--request-activity-data)).
2. The device sends `M` envelopes of type 2 (`index` 0 … `M-1`, `totalEnvelopes` = `M`), each with up to
   six sample fragments. The phone acknowledges every one (data type *samples*).
3. When it has sent everything, the device sends a **status 8** frame on `…24`. **This frame, not the last
   envelope, ends the ride.** The phone must wait for it before requesting the next ride; the original app
   marks the ride downloaded when it arrives.

Only one transfer can be in flight at a time. The device responds to a new request regardless of whether the
previous one was completed, so a late status-8 from an earlier ride can be mistaken for the answer to the next
one. The library therefore discards stale envelopes before each request and does not issue a request until
the previous ride has finished or failed.

## Envelope layout

200 bytes, assembled from ten chunks ([02](02-framing-and-checksums.md#the-200-byte-envelope)).

| Offset | Size | Field | Notes |
|---|---|---|---|
| 0 | 1 | version | `01` |
| 1 | 1 | type | `1` = summaries, `2` = samples; anything else is invalid |
| 2–3 | 2 | total envelopes | u16 LE, number of envelopes in this transfer |
| 4–195 | 192 | six fragments | 32 bytes each; unused slots are padding |
| 196–197 | 2 | index | u16 LE, zero-based position of this envelope |
| 198–199 | 2 | CRC-16 | over bytes 1–197 |

Unused fragment slots appear to be filled with `0xFF` ([10](10-open-questions.md#padding)). The parser treats
any fragment that is neither a summary nor a sample type 1–3 as empty.

### Telling fragments apart

Each fragment is 32 bytes. Its first two bytes are a u16:

* `04 00` → **summary fragment**
* `01 00`, `02 00` or `03 00` → **sample fragment**. The value is the position in the ride: **1 = first sample,
  2 = ordinary sample, 3 = last sample** (Confirmed on hardware: one 1, 289 twos and one 3 in a ride)
* `FF FF` (a whole fragment of `0xFF`) → padding (Confirmed)

### Summary fragment (32 bytes)

| Offset | Size | Field | Confidence |
|---|---|---|---|
| 0–1 | 2 | `04 00` | Confirmed |
| 2–7 | 6 | ride **stop time** (BCD) | Confirmed. This is the ride's identity. |
| 8–13 | 6 | ride **start time** (BCD) | Confirmed |
| 14–15 | 2 | sample rate (u16) | Confirmed: **10, seconds** (samples were 8.8–10 s apart) |
| 16–19 | 4 | total distance (u32) | Confirmed: **metres** (19438 for a 12.1 mile ride) |
| 20–23 | 4 | total time (u32) | Confirmed: **seconds of moving time** (2496 = 41:36; the ride's start-to-stop span was 46:02) |
| 24–25 | 2 | climb height (u16) | layout Confirmed; metres is consistent (55 on a gentle ride) |
| 26–27 | 2 | *unknown* (u16) | **Unknown** (0 in the real ride) |
| 28–29 | 2 | sample count (u16) | Confirmed: **the number of real sample fragments**, and the sample phase uses `ceil(count / 6)` envelopes (279 → 47, with 3 padding slots) |
| 30–31 | 2 | fragment CRC | CRC-16/XMODEM of bytes 0–29, little-endian. Confirmed on hardware (see below). |

The **summary envelope also carries preview samples**: the real device's single summary envelope held the summary
in fragment 0 followed by five sample fragments (types 1 and 2) whose times start at the beginning of the ride. They
are the "preview" the data type refers to (probably a route thumbnail). This library ignores them; the full samples
come in the samples phase. **Confirmed.**

### Sample fragment (32 bytes)

| Offset | Size | Field | Confidence |
|---|---|---|---|
| 0–1 | 2 | fragment type (`1`–`3`) | Confirmed range; meaning **Unknown** |
| 2–7 | 6 | timestamp (BCD) | Confirmed |
| 8–12 | 5 | latitude | see below; sign and range **Confirmed** |
| 13–17 | 5 | longitude | see below; ≥ 100° **Inferred** |
| 18–19 | 2 | altitude (u16) | layout Confirmed; units **Unknown**: the field was 0 throughout a real ride that reported 55 m of climb (this unit may have no altitude sensor) |
| 20 | 1 | average speed (u8) | Confirmed: **metres per second** (per-sample values averaged 7.7 over a ride whose total distance / time was 7.79) |
| 21 | 1 | max speed (u8) | as above |
| 22–25 | 4 | distance from start (u32) | Confirmed: **metres**; ends equal to the summary's total distance |
| 26 | 1 | average cadence | Confirmed |
| 27 | 1 | max cadence | Confirmed |
| 28 | 1 | average heart rate (bpm) | Confirmed |
| 29 | 1 | max heart rate (bpm) | Confirmed |
| 30–31 | 2 | fragment CRC | as for summary fragments |

**Fragment CRC (Confirmed on hardware).** Bytes 30–31 of every fragment are the CRC-16/XMODEM (polynomial `0x1021`,
initial value 0) of that fragment's bytes **0–29, including byte 0**, stored little-endian. All 291 sample fragments and the
summary fragment of a real ride matched. (The envelope CRC, by contrast, skips byte 0.) The library reports mismatches
but still returns the fragment, since the envelope CRC already protects the transfer and other hardware may not fill the field.

"Average" and "max" are over the interval since the previous sample; the sample period is the summary's
sample rate.

#### Coordinate format

Each coordinate is five bytes:

```
 byte 0  bit 7 = sign (1 = negative); low 7 bits = hundreds of degrees (0 or 1)   [hundreds: Inferred]
 byte 1  whole degrees, BCD     two digits
 byte 2  fraction digits 1–2, BCD
 byte 3  fraction digits 3–4, BCD
 byte 4  fraction digits 5–6, BCD
```

giving `±DD.dddddd` degrees (`±HDD.dddddd` with the hundreds digit). **Confirmed on a real device:** a latitude of
`00 42 85 02 19` is +42.850219 and a longitude of `80 78 70 40 34` is −78.704034 (western New York, where the ride was).
Synthetic example: `00 42 36 11 45` = +42.361145°; `80 71 05 70 83` = −71.057083° (Boston).

* **`99 99 99 99 99` means "no GPS fix"** (Confirmed): the first 30 or so samples of a real ride, taken before the unit
  had a fix, carried it in both fields. Decoded literally it would be 99.999999°, outside the valid range, so a range check
  catches it; the library also treats it explicitly as "no position".
* A longitude of 100° or more would need the hundreds digit; presumably it lives in the low bits of byte 0 (so
  `0x01` = +1xx°, `0x81` = −1xx°). That is **unverified**; the library accepts 0 or 1 there and rejects anything else.
* The original app tested "first byte non-zero = negative", which agrees with bit 7 for the real values but would misread
  a positive longitude of 100° or more.
* A position is accepted only if latitude is within ±90° and longitude within ±180°; otherwise *both* are treated as absent.
* A coordinate pair of exactly 0, 0 also means "no fix"; the library exposes `hasFix` accordingly.
* Invalid BCD in a coordinate crashed the original app; the library treats it as "no position".

The library keeps the ten raw position bytes beside the decoded values (`DataSample.rawPosition`).

## Acknowledgements

Sent for **every** envelope, on the command characteristic (opcode 11, [06](06-commands.md#11--sync-acknowledgement)):

| Condition | Result | Data type |
|---|---|---|
| Summary envelope stored | saved (1) | summary (1) |
| Summary envelope not stored, or no summary decodable | not saved (2) | summary (1) |
| Sample envelope stored | saved (1) | samples (2) |
| Sample envelope could not be stored | not saved (2) | samples (2) |

`page` is the envelope's own `index`. What the device does on *not saved* (retransmit? abort?) is
**Unknown**. The original app issued *not saved* on any failed database write and for a summary envelope it
found no summary in.

### Multiple summaries per envelope

An envelope can hold up to six summaries. The original app saved only the **first** summary fragment of each
envelope, acknowledged, and returned, silently dropping the rest. A device with more than one ride per
envelope would therefore lose rides. This library saves all of them.

## Completion and errors (status 8)

A frame on `…24` with status 8 means "I have finished this transfer, or have nothing to send". Layout (from two real captures):

| Byte | Field | Seen |
|---|---|---|
| 2 | kind | `01` both times; meaning unknown |
| 3 | **result** | `00` after a completed ride download; `02` when there was nothing new |
| 4–5 | envelope count (u16 LE) | `2f 00` = 47 after the download; 0 when nothing was sent |

The original app ignored these bytes; a comment in its source lists error values the vendor's own app handled, which would
be expected in the **result** byte:

| Result | Meaning | Confidence |
|---|---|---|
| 0 | **success** (transfer complete) | Confirmed on hardware |
| 2 | **nothing new**: the answer to a summary request when the device has no ride to report | Confirmed on hardware (second sync; no summaries followed) |
| 16 | device busy (e.g. a ride is being recorded) | Inferred (source comment only) |
| 17 | ride not found | Inferred |
| 21 | timeout | Inferred |

This library treats 16, 17 and 21 as errors (the ride is not marked downloaded and stays queued for the next sync), 0 and 2
as normal, and any other value as success with a warning. Error 17 on an October–December ride triggers one retry with a
binary month.

The consequence of ignoring the byte in the original was that a ride the device refused to send was
nonetheless marked as downloaded, silently losing it.

## Purged rides (not yet seen on hardware)

A bike computer has little memory. Per users of the original app, to make room the device deletes the *detailed recording*
(GPS, speed, heart rate, altitude) of its **oldest** rides while keeping each ride's summary. Such a ride is still listed in
the summary phase, with its original distance, time and sample count, but the samples phase has nothing to deliver.

Which of the following the device actually sends is **Unknown**, so the library recognises all of them as "the data is gone":

1. a status-8 frame with result `17` ("not found") in answer to the data request (after the binary-month retry for
   October–December);
2. a status-8 frame with result `0` and no envelopes at all, although the summary's sample count is above zero;
3. envelopes that contain only `FF` padding fragments, followed by the completion frame.

It does **not** treat results `16` (busy), `21` (timeout), unknown codes, dropped chunks or store refusals as a purge: those
stay retryable. When a purge is recognised the library calls `SyncStore.markDataUnavailable` and emits
`SyncProgress.ActivityDataUnavailable`, so applications can say what happened instead of retrying forever or presenting
it as a failure. A ride whose summary itself says zero samples is simply downloaded (there is nothing to purge).
Capturing what the device sends for a real purged ride is on the checklist in [10](10-open-questions.md).

## Duplicate envelopes

Seen on a real device: in a 47-envelope download, envelopes 14 and 45 each arrived **twice with identical contents**
(75 ms and 222 ms apart) even though the phone acknowledged each within 16 ms. So the device sometimes repeats an
envelope regardless of acknowledgement. A client must tolerate duplicates: acknowledge each copy, key stored samples by
their timestamp so storing twice is harmless, and count envelope *indices*, not arrivals. (The library does all three; the
sync still completed correctly.) Timing context: the device sent an envelope roughly every 340 ms (median), 47 envelopes
in about 25 s.

## Resynchronisation

There are no sequence numbers on chunks, so the receiver must defend itself against loss. The library's
`EnvelopeReassembler` applies these rules:

1. A notification that is not exactly 20 bytes is dropped and the partial buffer cleared.
2. The first chunk of an envelope must begin `01 01` or `01 02` (version 1, type 1 or 2). A chunk that does
   not is discarded without starting an envelope. (Middle chunks carry arbitrary fragment bytes, so a chunk
   that happens to look like a start is still caught by the CRC.)
3. A partially filled buffer that has been idle for more than two seconds is discarded.
4. When ten chunks have arrived the CRC-16 is checked; on mismatch the envelope is dropped. If the tenth chunk
   looks like an envelope start (the usual result of one lost chunk), it is kept as the start of the next envelope,
   so a single lost chunk costs one envelope, not two.
5. A status-8 frame is a transfer boundary: any partial envelope is thrown away.
6. In the samples phase, if anything was dropped, the application's store refused an envelope, a fragment could
   not be decoded, or the device said "finished" before every envelope `0…total-1` was seen, the ride is **not** marked downloaded and is reported as failed. The next
   sync re-requests it from the start. Storage must therefore be idempotent.

A missing *whole* envelope with no other sign of trouble (for example the only envelope of a short ride)
cannot be detected, since neither the summary's sample count nor the envelope total is a reliable check; see
[10](10-open-questions.md#completeness).

## Timeouts

Neither side has a timeout in the original app. The library fails a phase if the device is silent for
`syncIdleTimeoutMillis` (default 15 s). A ride that times out stays queued.

## State machine (phone side)

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> AwaitSummaries: send opcode 5
    AwaitSummaries --> AwaitSummaries: envelope type 1 / ack
    AwaitSummaries --> PlanSamples: last envelope acked, or status 8
    PlanSamples --> Idle: nothing to download
    PlanSamples --> AwaitSamples: send opcode 6
    AwaitSamples --> AwaitSamples: envelope type 2 / ack
    AwaitSamples --> PlanSamples: status 8 OK, mark downloaded
    AwaitSamples --> PlanSamples: status 8 error or lost data, ride stays queued
    AwaitSamples --> Idle: link lost or timeout, abort
```

## Differences from the original app's behaviour

| Original app | This library |
|---|---|
| Saved only the first summary of an envelope | Saves all |
| `REPLACE` of a summary reset its downloaded flag, so rides were downloaded repeatedly | Store contract forbids resetting |
| Ignored the status-8 result byte | Parses it; known errors fail the ride |
| Marked a ride downloaded whenever status 8 came | Also requires no dropped data, no store refusal, no undecodable fragment, and all envelopes seen |
| Status 8 outside a sync (resume at start-up) hung the command queue | Start-up never resumes a download; run a sync |
| A thrown exception in storage was swallowed, leaving the queue stuck | Aborts the sync; nothing is acknowledged that was not stored |
| Used all undownloaded rides of *all* devices | Per-device store contract |
| Interpreted BCD in the phone's *current* zone | Zoneless timestamps |
