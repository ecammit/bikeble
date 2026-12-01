# 10 · Open questions and validation checklist

## Resolved on hardware

A first test against a real "Leopard Pro" (hardware V1, firmware 1.0.15), using this library on Android 16, settled these:

| Question | Answer |
|---|---|
| Does the advertised-service-data scan and six-byte id work? | Yes: `CD11`, id `081a1d71fbd4`, advertised name `SpeedX-25677`. |
| Are CRC-8, the device-info layout and the brand / hardware codes right? | Yes (frame accepted, brand 3 = Leopard Pro, hardware 1 = V1). |
| Is the battery sensor frame right? | Yes (`01 04 pp cc …`; repeats about every 6.7 s). |
| Does the summary phase really end without a completion message? | Yes. |
| Where is the status-8 result, and what is success? | Byte 3; **0** after a completed download (byte 2 was `1`; bytes 4–5 held the envelope count, 47). |
| Units of distance, time, sample rate and speed | **metres, seconds, seconds, metres per second** (19438 / 2496 = 7.79 m/s vs. per-sample speed mean 7.7). |
| Sample count vs. envelope count | `sampleCount` is the number of real fragments; envelopes = `ceil(count / 6)`; unused slots are `FF`-filled. |
| What is the fragment trailer? | CRC-16/XMODEM over bytes 0–29 of the fragment, little-endian (291 of 291 matched). |
| Fragment types 1, 2, 3 | First, ordinary, last sample of the ride. |
| Coordinate sign and "no fix" | Bit 7 of byte 0 is the sign; `99 99 99 99 99` is no fix. |
| Do the setting writes work, and does the device confirm them? | Yes for set-time (zone byte `0x14` for UTC−4), vibrate-to-wake, tail-light, distance unit and language; the next device-info response reflects each change. Wheel size and device name untested. |
| Does the device repeat envelopes? | Occasionally (2 of 47), identically, regardless of how fast they are acknowledged. |
| Does a phone that is already bonded need the hello? | No. |
| What does the device say when it has nothing new? | A status-8 frame with result byte **2**. It did not list the already-downloaded ride again. Whether it deleted it is unknown. |

Still open: everything not listed above, notably longitudes of 100° or more, the status-8 *error* codes, the bond trigger, altitude,
heart rate (the sensor was absent), the firmware version byte order, alerts, the realtime characteristic, and the other
hardware generations.

## Purged rides

What exactly does the device send when asked for the data of a ride whose detail it has purged: result `17`, an empty
completion, or padding-only envelopes? Does it purge from the oldest ride onward, and does it keep the summary's
`sampleCount`? Capture the data request for the oldest ride on a nearly full device ([08](08-activity-sync.md#purged-rides-not-yet-seen-on-hardware)).

## Remaining questions

Everything below is something the original code *used* but never *verified*; items above that are now settled are
marked. Each item says what is
believed, why it might be wrong, and how to settle it with a device and a BLE sniffer or the library's
capture mode.

## How to capture

Enable raw capture and log every frame in both directions:

```kotlin
val bike = BikeComputer(id, transport, store, BikeConfig(captureRawFrames = true))
bike.events.collect { if (it is BikeEvent.RawFrame) println("${it.direction} ${it.characteristic.substring(4,8)} ${it.bytes.toHex()}") }
```

See [../guides/capturing-traffic.md](../guides/capturing-traffic.md) for external sniffers (nRF Connect,
nRF Sniffer, Apple PacketLogger).

## Units (distance, time, rate and speed now confirmed; altitude open)

| Field | Believed | Check |
|---|---|---|
| Sample `averageSpeed`, `maxSpeed` (u8) | km/h ×1? The original wrote it as m/s to a FIT file, which gives implausible speeds. | Record a ride at a known constant speed; compare. |
| Sample `altitude` (u16) | metres | Compare with a known elevation; test a ride below sea level (u16 cannot go negative). |
| Sample `distanceFromStart` (u32) | metres, or hundreds of metres | Ride a measured distance. |
| Summary `totalDistance`, `totalTime`, `climbHeight`, `sampleRate` | metres, seconds, metres, seconds | As above; also compare `totalTime`/`sampleRate` with `sampleCount`. |
| Effect of the distance-unit setting (km/mi) | none on stored data | Download the same ride before and after switching the unit. |

## Coordinates (sign and no-fix confirmed; 100° and above open)

* Believed: sign byte + four BCD bytes = `±DD.dddddd`.
* Doubt: it cannot encode longitudes ≥ 100°. **Answered by the official app (v3.0.0, native parser and encoder):** byte 0
  holds the hundreds digit in its low nibble, with the sign in bit 7. This library's decoder and the route encoder both
  follow that. Still worth confirming with a ride at longitude ≥ 100°.
* Check: record rides at known positions with longitude ≥ 100° (or ≤ −100°) and with latitude/longitude
  near the equator and prime meridian; read `DataSample.rawPosition`.

## Bond trigger

What makes the OS bond? Candidates: the device sends an SMP security request after connection; the first
write to a protected characteristic fails with *insufficient authentication* and the OS pairs; the hello
frame triggers it. Capture with a sniffer on first pairing. On Android also test `createBondExplicitly`.

## Firmware version

Bytes 2–4 of the device info. **Answered by the official app:** each byte is BCD, so `01 00 15` is **1.0.15** (this
library showed 1.0.21 before). Compare with the version on the device's own settings screen to be certain.

## Status-8 result byte (success = 1 confirmed; errors open)

Byte 3 (not byte 2, as first assumed; 0 and 2 are confirmed). Confirm the error values by provoking each condition: request a non-existent stop time (expect 17);
request while recording a ride (expect 16); disconnect/stall mid-transfer (expect 21?). Also confirm that
"success" is 0 rather than some other value.

## Binary month

Does any firmware require, or report, the month as a binary value? Request an October–December ride with
the BCD month and read the status-8 result.

## Completeness (sample count and envelope count relation confirmed)

How can a receiver know it has every sample? The library requires every envelope index `0…total-1` that it
saw to be present and no chunk loss. Is `totalEnvelopes` always `ceil(sampleCount / 6)`? Compare the two on
several rides, and see whether the device retransmits after a *not saved* acknowledgement.

## Padding (confirmed `FF`)

Unused fragment slots: all `0xFF`? all `0x00`? Check a short ride's last envelope.

## Fragment trailer (confirmed: CRC-16/XMODEM of bytes 0-29, little-endian)

Bytes 30–31 of every fragment are ignored. A comment in the original shows a final pair `5d 17` that looks
like a checksum. An external check suggests (but does not establish) CRC-16/XMODEM over the first 30 bytes,
little-endian, for one of three sample fragments in the original's example data; the envelope CRC in that
example fails, so the example bytes look hand-edited. If the trailer is a per-fragment CRC it would give
finer-grained error detection.

## Fragment types 1, 2, 3 and the summary's unknown field

Does the type mark the first/middle/last fragment of a ride, a pause, a lap? What is the u16 at summary
offset 26?

## Frequency, backlight, mute, favourite cadence (device info)

What do they encode, and can they be set (opcodes 4, 5, 13 on the property characteristic are unclaimed)?

## Alerts

**Answered by the official app (not on hardware):** the request is sent but never answered, status 9 is the device's
"hang up" request, type 2 means "call ended", and the app sleeps 15 ms between chunks. Whether the device *needs* the
request or the delay is still open. See [09](09-alerts.md#unknowns).

## Realtime preview (`…20`)

Subscribed, never decoded. Capture while riding / with the wheel spinning: it probably carries live speed,
cadence, heart rate.

## Zone byte semantics

Does the device use the zone byte in `SetTime`? Does it change the time shown, and are rides stamped in the
zone or in UTC? Set the clock with different zone bytes and read back a ride.

## Other hardware generations

V0–V3 share one profile; V4 uses the `605ACDxx` profile, which this library deliberately does not implement; see
[12](12-v4-profile-notes.md). The route button is hidden by the official app for hardware type 2 only.

## Checklist

- [ ] Capture a first-time pairing; note who initiates bonding (§ Bond trigger).
- [ ] Capture a full sync with ≥ 2 rides; compare `sampleCount` with received samples and
      `totalEnvelopes`.
- [ ] Verify units with one ride of known distance, speed and elevation gain.
- [ ] Verify coordinates, including a longitude beyond ±100°.
- [ ] Provoke status-8 errors 16/17/21 and confirm the result byte.
- [ ] Read the firmware version on-screen and compare.
- [ ] Try an alert; record the exact reply to opcode 13.
- [ ] Record the realtime-preview characteristic while riding.
- [ ] Update this document and the confidence tags in 05–09 with what you learn, and add a test vector.
