# 06 · Commands (characteristic `…28`)

Every command is one 20-byte frame ([02](02-framing-and-checksums.md)) written without response to
`0751CD28-…`. Replies, when there are any, arrive as notifications on `…24` ("command response") or, for
bulk data, `…26`.

| Opcode | Name | Payload | Reply | Confidence |
|---|---|---|---|---|
| 1 | Request device info | none | status 1 on `…24` ([05](05-device-info.md)) | Confirmed |
| 5 | Request activity summaries | time | envelopes on `…26`, then maybe status 8 | Confirmed |
| 6 | Request activity data | stop time | envelopes on `…26`, then status 8 | Confirmed |
| 11 | Sync acknowledgement | result, type, page | none | Confirmed |
| 12 | Client hello | ASCII text | none; OS bond follows | Confirmed |
| 13 | Alert request | none | status 9 on `…24` | Inferred |

Opcodes 2–4, 7–10 and 14+ are **Unknown**. Note that opcode numbering on this characteristic is independent
of the numbering on the property characteristic ([07](07-settings.md)); for instance opcode 12 means "client
hello" here and "set distance unit" there.

## 1 · Request device info

`01 01 00…00 [crc]`. See [05](05-device-info.md).

## 5 · Request activity summaries

| Offset | Value |
|---|---|
| 1 | `05` |
| 2–7 | BCD timestamp: the phone's **current local time** |

The original app always sends "now". Whether the device uses the time (for example as an upper bound, or a
"synced up to" marker) or ignores it is **Unknown**. Starts the *summary phase* of [08](08-activity-sync.md).

## 6 · Request activity data

| Offset | Value |
|---|---|
| 1 | `06` |
| 2–7 | BCD timestamp: the **stop time** of the ride wanted, exactly as received in its summary |

Starts the *samples phase* of [08](08-activity-sync.md). Rides are addressed by their stop time, so it
must be sent back **digit for digit**. Do not round-trip it through epoch milliseconds in a particular time zone;
a zone or daylight-saving change between receiving the summary and requesting the data would change the
digits and the device would not find the ride. If a ride is "not found" and its month is October–December, the
library retries once with the month in binary (see [02](02-framing-and-checksums.md#possible-binary-month-variant)).

The original app also had a path where a stop time of zero or less meant "send now"; that behaviour is not
reproduced.

## 11 · Sync acknowledgement

| Offset | Size | Field | Values |
|---|---|---|---|
| 1 | 1 | opcode | `0b` |
| 2 | 1 | result | `1` = saved, `2` = not saved |
| 3 | 1 | data type | `1` = summary ("preview"), `2` = samples, `3` = firmware (never used) |
| 4–5 | 2 | page | the envelope's `index` (little-endian) |

Sent once for every envelope received. See [08](08-activity-sync.md) for when to send *not saved*.
Example: acknowledge sample envelope 258 as saved: `01 0b 01 02 02 01 00 … [crc]`.

## 12 · Client hello

See [04](04-pairing-and-bonding.md#client-hello-opcode-12-on-28).

## 13 · Alert request

`01 0d 00…00 [crc]`. Announces that an alert will be written to the message characteristic ([09](09-alerts.md)).
The reply is expected to be a status-9 frame on `…24`, but the original app never handled it (and its queue
stalled waiting), so the expectation is **Inferred**.

## Responses on `…24`

| Status | Name | Payload decoded? | Meaning |
|---|---|---|---|
| 1 | device info | yes ([05](05-device-info.md)) | answer to opcode 1 |
| 2 | A-GPS info | yes | bytes 2-5 little-endian u32: epoch seconds when the device's A-GPS data was produced (the official app flagged it stale at 12 days). **Inferred** from the official app's native parser. See [14](14-ota-agps.md) |
| 4 | device info extended | yes | bytes 2-7 Bluetooth address, u32 at 8 warranty date ("guarantee time"), u16 at 12 total distance in km, u24 at 14 total time in **minutes** (a real unit: 5,229 for 2,446 km, i.e. 87 h at 28 km/h). **Inferred**; field widths unverified |
| 6 | OTA write response | yes | byte 2: `1` or `2` fine, `3` = the device timed out waiting for packets. **Inferred** |
| 7 | OTA request | yes | during a transfer to the device: byte 2 process type, byte 3 flag (`1` send packet, `2` all received, `3` checksum failed / resend, `4` type-specific cleanup), bytes 4-5 little-endian packet index. See [13](13-route-upload.md) |
| 8 | sync data | byte 3 = result, bytes 4–5 = envelope count | the device has finished a transfer; result 0 = success, 2 = nothing new, confirmed on hardware ([08](08-activity-sync.md)) |
| 9 | phone | yes | **Confirmed in the official app:** byte 2 = `1` is the device asking the phone to **hang up the current call** (the official app calls `hangUpPhone()`). It is *not* a reply to the alert request. |

Status 3 is parsed by the official app's native code (u8 at 2, u32 at 3 and 7) but nothing consumes it. Status 5 and any value above 9 were never seen. This library surfaces any valid frame with an
unrecognised status instead of discarding it, to help with discovery.

## Sensor notifications on `…22`

Same frame format; byte 1 is a *type*.

| Type | Payload | Confidence |
|---|---|---|
| 4 | byte 2 = battery percent (0–100); byte 3 = `1` if charging | Confirmed |
| other | not seen | **Unknown** |
